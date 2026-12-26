#include <jni.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <dlfcn.h>
#include <pthread.h>
#include <sched.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "GoLauncherBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// ============================================================================
// 1. Lock-Free Low-Latency (<2ms) Input Ring Buffer for LWJGL3 / GLFW Bridge
// ============================================================================
struct NativeInputEvent {
    int32_t type;   // 1 = pointer_move, 2 = mouse_btn, 3 = key, 4 = scroll, 5 = char
    float x;
    float y;
    int32_t code;
    int32_t action; // 1 = press, 0 = release
    int32_t mods;
};

constexpr uint32_t kInputRingSize = 256;
NativeInputEvent g_input_ring[kInputRingSize];
std::atomic<uint32_t> g_write_idx{0};
std::atomic<uint32_t> g_read_idx{0};
std::atomic<bool> g_cursor_grabbed{false};
std::atomic<ANativeWindow*> g_active_window{nullptr};
std::atomic<int32_t> g_scaled_width{1280};
std::atomic<int32_t> g_scaled_height{720};

void push_input(const NativeInputEvent& ev) {
    const uint32_t w = g_write_idx.load(std::memory_order_relaxed);
    const uint32_t next = (w + 1) & (kInputRingSize - 1);
    if (next != g_read_idx.load(std::memory_order_acquire)) {
        g_input_ring[w] = ev;
        g_write_idx.store(next, std::memory_order_release);
    }
}

// Exported C symbols so LWJGL3 / Pojav-compatible libglfw.so can poll directly without JNI hops!
extern "C" __attribute__((visibility("default"))) ANativeWindow* golauncher_get_native_window() {
    return g_active_window.load(std::memory_order_acquire);
}

extern "C" __attribute__((visibility("default"))) int golauncher_poll_input_event(NativeInputEvent* out_ev) {
    const uint32_t r = g_read_idx.load(std::memory_order_relaxed);
    if (r == g_write_idx.load(std::memory_order_acquire)) {
        return 0;
    }
    *out_ev = g_input_ring[r];
    g_read_idx.store((r + 1) & (kInputRingSize - 1), std::memory_order_release);
    return 1;
}

// ============================================================================
// 2. ARM64 Big.LITTLE Performance / Prime Core Affinity Scheduler
// ============================================================================
int pin_current_thread_to_performance_cores() {
    const int num_cpus = sysconf(_SC_NPROCESSORS_CONF);
    if (num_cpus <= 2) {
        return 0;
    }

    struct CpuFreqInfo {
        int cpu_id;
        long max_khz;
    };

    std::vector<CpuFreqInfo> cpus;
    long peak_khz = 0;

    for (int i = 0; i < num_cpus; ++i) {
        char path[128];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        std::ifstream f(path);
        long khz = 0;
        if (f.is_open()) {
            f >> khz;
        }
        cpus.push_back({i, khz});
        if (khz > peak_khz) {
            peak_khz = khz;
        }
    }

    cpu_set_t mask;
    CPU_ZERO(&mask);
    int pinned_count = 0;

    if (peak_khz > 0) {
        // Select all ARM64 Performance & Prime cores (>= 72% of peak clock, skipping slow LITTLE cores)
        const long threshold = static_cast<long>(peak_khz * 0.72);
        for (const auto& c : cpus) {
            if (c.max_khz >= threshold) {
                CPU_SET(c.cpu_id, &mask);
                ++pinned_count;
            }
        }
    }

    // Fallback: upper half of cores on heterogeneous ARMv8/v9 clusters
    if (pinned_count == 0) {
        for (int i = num_cpus / 2; i < num_cpus; ++i) {
            CPU_SET(i, &mask);
            ++pinned_count;
        }
    }

    if (sched_setaffinity(0, sizeof(cpu_set_t), &mask) == 0) {
        LOGI("Pinned critical game thread to %d ARM64 Performance/Prime cores (peak=%ld kHz)", pinned_count, peak_khz);
        return pinned_count;
    }
    return 0;
}

// ============================================================================
// 3. Hardware GPU Renderer String Probe (EGL Pbuffer)
// ============================================================================
std::string probe_egl_gpu_renderer() {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY) return "Android GPU";
    if (!eglInitialize(display, nullptr, nullptr)) return "Android GPU";

    const EGLint config_attribs[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_NONE
    };
    EGLConfig config;
    EGLint num_configs = 0;
    if (!eglChooseConfig(display, config_attribs, &config, 1, &num_configs) || num_configs == 0) {
        eglTerminate(display);
        return "Android GLES GPU";
    }

    const EGLint pbuf_attribs[] = { EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE };
    EGLSurface surface = eglCreatePbufferSurface(display, config, pbuf_attribs);
    const EGLint ctx_attribs[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    EGLContext ctx = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx_attribs);

    std::string result = "Android GLES3 GPU";
    if (ctx != EGL_NO_CONTEXT && surface != EGL_NO_SURFACE) {
        if (eglMakeCurrent(display, surface, surface, ctx)) {
            const char* vendor = reinterpret_cast<const char*>(glGetString(GL_VENDOR));
            const char* renderer = reinterpret_cast<const char*>(glGetString(GL_RENDERER));
            if (renderer) {
                result = vendor ? (std::string(vendor) + " " + renderer) : std::string(renderer);
            }
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }
    }
    if (ctx != EGL_NO_CONTEXT) eglDestroyContext(display, ctx);
    if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
    eglTerminate(display);
    return result;
}

// ============================================================================
// 4. Dynamic ARM64 OpenJDK `JNI_CreateJavaVM` Loader
// ============================================================================
using CreateJavaVM_t = jint (*)(JavaVM**, void**, void*);

struct DesktopJavaVMInitArgs {
    jint version;
    jint nOptions;
    JavaVMOption* options;
    jboolean ignoreUnrecognized;
};

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeProbeGpuRenderer(
    JNIEnv* env,
    jclass /*clazz*/
) {
    const std::string gpu = probe_egl_gpu_renderer();
    return env->NewStringUTF(gpu.c_str());
}

JNIEXPORT jint JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePinPerformanceCores(
    JNIEnv* /*env*/,
    jclass /*clazz*/
) {
    return static_cast<jint>(pin_current_thread_to_performance_cores());
}

JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeAttachSurface(
    JNIEnv* env,
    jclass /*clazz*/,
    jobject surface,
    jint physical_w,
    jint physical_h,
    jint resolution_scale_pct
) {
    ANativeWindow* prev = g_active_window.exchange(nullptr, std::memory_order_acq_rel);
    if (prev) {
        ANativeWindow_release(prev);
    }
    if (!surface) {
        return;
    }

    ANativeWindow* win = ANativeWindow_fromSurface(env, surface);
    if (!win) {
        return;
    }

    const int clamped_pct = std::max(50, std::min(100, static_cast<int>(resolution_scale_pct)));
    const int target_w = std::max(320, (static_cast<int>(physical_w) * clamped_pct) / 100);
    const int target_h = std::max(240, (static_cast<int>(physical_h) * clamped_pct) / 100);

    // Hardware Composer zero-cost resolution scaling!
    ANativeWindow_setBuffersGeometry(win, target_w, target_h, WINDOW_FORMAT_RGBA_8888);
    g_scaled_width.store(target_w, std::memory_order_release);
    g_scaled_height.store(target_h, std::memory_order_release);
    g_active_window.store(win, std::memory_order_release);

    LOGI("Attached game ANativeWindow: physical=%dx%d -> scaled=%dx%d (%d%%)",
         physical_w, physical_h, target_w, target_h, clamped_pct);
}

JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushPointer(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jfloat x,
    jfloat y
) {
    push_input({1, x, y, 0, 0, 0});
}

JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushMouseButton(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jint button,
    jboolean pressed
) {
    push_input({2, 0.0f, 0.0f, button, pressed ? 1 : 0, 0});
}

JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushKey(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jint glfw_keycode,
    jboolean pressed,
    jint mods
) {
    push_input({3, 0.0f, 0.0f, glfw_keycode, pressed ? 1 : 0, mods});
}

JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushScroll(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jfloat dx,
    jfloat dy
) {
    push_input({4, dx, dy, 0, 0, 0});
}

JNIEXPORT jboolean JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeIsCursorGrabbed(
    JNIEnv* /*env*/,
    jclass /*clazz*/
) {
    return g_cursor_grabbed.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeSetEnvironment(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring key_j,
    jstring val_j
) {
    const char* k = env->GetStringUTFChars(key_j, nullptr);
    const char* v = env->GetStringUTFChars(val_j, nullptr);
    const int rc = setenv(k, v, 1);
    env->ReleaseStringUTFChars(key_j, k);
    env->ReleaseStringUTFChars(val_j, v);
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeLaunchEmbeddedOpenJdk(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring java_home_j,
    jstring renderer_so_path_j,
    jstring main_class_j,
    jobjectArray jvm_opts_arr,
    jobjectArray game_args_arr,
    jstring log_file_j
) {
    const char* java_home_c = env->GetStringUTFChars(java_home_j, nullptr);
    const char* renderer_so_c = env->GetStringUTFChars(renderer_so_path_j, nullptr);
    const char* main_class_c = env->GetStringUTFChars(main_class_j, nullptr);
    const char* log_file_c = env->GetStringUTFChars(log_file_j, nullptr);

    std::string java_home(java_home_c);
    std::string renderer_so(renderer_so_c);
    std::string main_class_dots(main_class_c);
    std::string log_path(log_file_c);

    env->ReleaseStringUTFChars(java_home_j, java_home_c);
    env->ReleaseStringUTFChars(renderer_so_path_j, renderer_so_c);
    env->ReleaseStringUTFChars(main_class_j, main_class_c);
    env->ReleaseStringUTFChars(log_file_j, log_file_c);

    std::ofstream log_out(log_path, std::ios::app);
    auto write_log = [&](const std::string& line) {
        LOGI("%s", line.c_str());
        if (log_out.is_open()) {
            log_out << line << "\n";
            log_out.flush();
        }
    };

    // Preload selected graphics translation renderer (MobileGlues / LTW / Turnip+Zink / HolyGL4ES)
    if (!renderer_so.empty()) {
        void* gl_handle = dlopen(renderer_so.c_str(), RTLD_NOW | RTLD_GLOBAL);
        if (gl_handle) {
            write_log("[GoLauncherEngine] Loaded graphics renderer: " + renderer_so);
        } else {
            write_log(std::string("[GoLauncherEngine] Renderer note: ") + dlerror());
        }
    }

    // Locate libjli.so and libjvm.so inside the ARM64 OpenJDK runtime directory
    const std::vector<std::string> jli_candidates = {
        java_home + "/lib/libjli.so",
        java_home + "/lib/jli/libjli.so",
        java_home + "/jre/lib/aarch64/jli/libjli.so",
        java_home + "/jre/lib/aarch64/libjli.so"
    };
    for (const auto& cand : jli_candidates) {
        if (access(cand.c_str(), R_OK) == 0) {
            void* jli_h = dlopen(cand.c_str(), RTLD_NOW | RTLD_GLOBAL);
            if (jli_h) {
                write_log("[GoLauncherEngine] Loaded ARM64 OpenJDK libjli.so: " + cand);
                break;
            }
        }
    }

    const std::vector<std::string> jvm_candidates = {
        java_home + "/lib/server/libjvm.so",
        java_home + "/jre/lib/aarch64/server/libjvm.so",
        java_home + "/lib/aarch64/server/libjvm.so"
    };
    void* jvm_handle = nullptr;
    std::string last_dl_err;
    for (const auto& cand : jvm_candidates) {
        if (access(cand.c_str(), R_OK) == 0) {
            jvm_handle = dlopen(cand.c_str(), RTLD_NOW | RTLD_GLOBAL);
            if (jvm_handle) {
                write_log("[GoLauncherEngine] Loaded ARM64 OpenJDK libjvm.so: " + cand);
                break;
            } else {
                const char* err = dlerror();
                if (err) last_dl_err = err;
            }
        }
    }

    if (!jvm_handle) {
        write_log("[GoLauncherEngine] ERROR: Failed to load ARM64 OpenJDK runtime at " + java_home +
                  (last_dl_err.empty() ? "" : (" (" + last_dl_err + ")")) +
                  ". Install or reinstall the required Java runtime in Options -> ARM64 Java Runtimes.");
        return -2;
    }

    auto create_vm = reinterpret_cast<CreateJavaVM_t>(dlsym(jvm_handle, "JNI_CreateJavaVM"));
    if (!create_vm) {
        write_log("[GoLauncherEngine] ERROR: JNI_CreateJavaVM symbol missing in libjvm.so");
        return -3;
    }

    const jsize opt_count = env->GetArrayLength(jvm_opts_arr);
    std::vector<std::string> opt_storage;
    opt_storage.reserve(opt_count);
    std::vector<JavaVMOption> vm_options;
    vm_options.reserve(opt_count);

    for (jsize i = 0; i < opt_count; ++i) {
        auto jstr = static_cast<jstring>(env->GetObjectArrayElement(jvm_opts_arr, i));
        const char* raw = env->GetStringUTFChars(jstr, nullptr);
        opt_storage.emplace_back(raw);
        env->ReleaseStringUTFChars(jstr, raw);
        env->DeleteLocalRef(jstr);
    }
    for (auto& s : opt_storage) {
        JavaVMOption opt{};
        opt.optionString = const_cast<char*>(s.c_str());
        vm_options.push_back(opt);
    }

    DesktopJavaVMInitArgs vm_args{};
    vm_args.version = JNI_VERSION_1_6;
    vm_args.nOptions = static_cast<jint>(vm_options.size());
    vm_options.empty() ? (vm_args.options = nullptr) : (vm_args.options = vm_options.data());
    vm_args.ignoreUnrecognized = JNI_TRUE;

    JavaVM* desktop_vm = nullptr;
    JNIEnv* desktop_env = nullptr;
    write_log("[GoLauncherEngine] Booting OpenJDK VM for " + main_class_dots + "...");
    const jint rc = create_vm(&desktop_vm, reinterpret_cast<void**>(&desktop_env), &vm_args);
    if (rc != JNI_OK || !desktop_env) {
        write_log("[GoLauncherEngine] ERROR: JNI_CreateJavaVM failed with code " + std::to_string(rc));
        return rc;
    }

    std::string slash_class = main_class_dots;
    std::replace(slash_class.begin(), slash_class.end(), '.', '/');
    jclass main_cls = desktop_env->FindClass(slash_class.c_str());
    if (!main_cls) {
        desktop_env->ExceptionDescribe();
        write_log("[GoLauncherEngine] ERROR: Main class not found: " + slash_class);
        return -4;
    }

    jmethodID main_mid = desktop_env->GetStaticMethodID(main_cls, "main", "([Ljava/lang/String;)V");
    if (!main_mid) {
        desktop_env->ExceptionDescribe();
        write_log("[GoLauncherEngine] ERROR: public static void main(String[]) not found");
        return -5;
    }

    // Copy String[] game arguments from Android ART env into OpenJDK env
    const jsize game_argc = env->GetArrayLength(game_args_arr);
    std::vector<std::string> game_args_vec;
    game_args_vec.reserve(game_argc);
    for (jsize i = 0; i < game_argc; ++i) {
        auto jstr = static_cast<jstring>(env->GetObjectArrayElement(game_args_arr, i));
        const char* raw = env->GetStringUTFChars(jstr, nullptr);
        game_args_vec.emplace_back(raw);
        env->ReleaseStringUTFChars(jstr, raw);
        env->DeleteLocalRef(jstr);
    }

    jclass str_cls = desktop_env->FindClass("java/lang/String");
    jobjectArray jdk_args = desktop_env->NewObjectArray(game_argc, str_cls, nullptr);
    for (jsize i = 0; i < game_argc; ++i) {
        jstring s = desktop_env->NewStringUTF(game_args_vec[i].c_str());
        desktop_env->SetObjectArrayElement(jdk_args, i, s);
        desktop_env->DeleteLocalRef(s);
    }

    desktop_env->CallStaticVoidMethod(main_cls, main_mid, jdk_args);
    if (desktop_env->ExceptionCheck()) {
        desktop_env->ExceptionDescribe();
        write_log("[GoLauncherEngine] Game threw an uncaught exception.");
        return 1;
    }
    return 0;
}

} // extern "C"
