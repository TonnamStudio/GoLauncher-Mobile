#include <jni.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <dirent.h>
#include <dlfcn.h>
#include <malloc.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "GoLauncherBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define GL_EXPORT extern "C" __attribute__((visibility("default"), used))

namespace {

// ============================================================================
// 1. Global Dual-VM State (Android ART + Embedded ARM64 OpenJDK) & Input Queue
// ============================================================================
constexpr int EVENT_TYPE_CHAR = 1000;
constexpr int EVENT_TYPE_CHAR_MODS = 1001;
constexpr int EVENT_TYPE_CURSOR_ENTER = 1002;
constexpr int EVENT_TYPE_KEY = 1005;
constexpr int EVENT_TYPE_MOUSE_BUTTON = 1006;
constexpr int EVENT_TYPE_SCROLL = 1007;

constexpr size_t kEventRingSize = 8192;

struct GlfwQueuedEvent {
    int type;
    int i1;
    int i2;
    int i3;
    int i4;
};

struct GlfwGamepadState {
    unsigned char buttons[15];
    float axes[6];
};

using GLFW_invoke_Char_func = void (*)(void* window, unsigned int codepoint);
using GLFW_invoke_CharMods_func = void (*)(void* window, unsigned int codepoint, int mods);
using GLFW_invoke_CursorEnter_func = void (*)(void* window, int entered);
using GLFW_invoke_CursorPos_func = void (*)(void* window, double xpos, double ypos);
using GLFW_invoke_Key_func = void (*)(void* window, int key, int scancode, int action, int mods);
using GLFW_invoke_MouseButton_func = void (*)(void* window, int button, int action, int mods);
using GLFW_invoke_Scroll_func = void (*)(void* window, double xoffset, double yoffset);

JavaVM* g_dalvik_vm = nullptr;
JavaVM* g_runtime_vm = nullptr;
JNIEnv* g_glfw_vm_env = nullptr;
jclass g_vm_glfw_class = nullptr;
jmethodID g_method_set_window_attrib = nullptr;
jmethodID g_method_internal_window_size_changed = nullptr;
jmethodID g_method_internal_change_monitor_size = nullptr;
jbyte* g_key_down_buffer = nullptr;
jbyte* g_mouse_down_buffer = nullptr;

std::string g_native_lib_dir;
std::string g_lwjgl_natives_dir;
std::string g_jre_lib_dir;
std::string g_runtime_log_path;
std::mutex g_log_mutex;
FILE* g_log_fp = nullptr;
char g_log_buf[16384];
uint64_t g_log_lines_since_flush = 0;

std::mutex g_window_mutex;
ANativeWindow* g_active_window = nullptr;
std::atomic<uint64_t> g_surface_generation{1};
std::atomic<int32_t> g_saved_width{1280};
std::atomic<int32_t> g_saved_height{720};
std::atomic<float> g_android_dpi{420.0f};

std::atomic<bool> g_input_ready{false};
std::atomic<bool> g_cursor_grabbed{false};
std::atomic<bool> g_cursor_entered{false};
std::atomic<bool> g_should_update_monitor_size{false};
bool g_monitor_size_consumed = false;
bool g_should_update_mouse = false;

std::atomic<double> g_cursor_x{640.0};
std::atomic<double> g_cursor_y{360.0};
double g_last_cursor_x = 640.0;
double g_last_cursor_y = 360.0;
jlong g_showing_window = 0;

GlfwQueuedEvent g_events[kEventRingSize];
std::mutex g_event_write_mutex;
size_t g_in_event_index = 0;
size_t g_out_event_index = 0;
size_t g_out_target_index = 0;
size_t g_in_event_count = 0;
std::atomic<size_t> g_event_counter{0};
GlfwGamepadState g_gamepad_state{};

GLFW_invoke_Char_func g_cb_Char = nullptr;
GLFW_invoke_CharMods_func g_cb_CharMods = nullptr;
GLFW_invoke_CursorEnter_func g_cb_CursorEnter = nullptr;
GLFW_invoke_CursorPos_func g_cb_CursorPos = nullptr;
GLFW_invoke_Key_func g_cb_Key = nullptr;
GLFW_invoke_MouseButton_func g_cb_MouseButton = nullptr;
GLFW_invoke_Scroll_func g_cb_Scroll = nullptr;

void append_runtime_log(const std::string& line) {
    // Only forward GoLauncherEngine / errors / warnings to logcat to avoid logd IPC stalls during gameplay!
    if (line.find("[GoLauncher") != std::string::npos ||
        line.find("ERROR") != std::string::npos ||
        line.find("Exception") != std::string::npos ||
        line.find("Fatal") != std::string::npos) {
        LOGI("%s", line.c_str());
    }
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (!g_log_fp && !g_runtime_log_path.empty()) {
        g_log_fp = std::fopen(g_runtime_log_path.c_str(), "a");
        if (g_log_fp) {
            std::setvbuf(g_log_fp, g_log_buf, _IOFBF, sizeof(g_log_buf));
        }
    }
    if (g_log_fp) {
        std::fwrite(line.data(), 1, line.size(), g_log_fp);
        std::fputc('\n', g_log_fp);
        g_log_lines_since_flush++;
        if (g_log_lines_since_flush >= 32 ||
            line.find("ERROR") != std::string::npos ||
            line.find("Exception") != std::string::npos ||
            line.find("[GoLauncher") != std::string::npos) {
            std::fflush(g_log_fp);
            g_log_lines_since_flush = 0;
        }
    }
}

void enqueue_glfw_event(int type, int i1, int i2, int i3, int i4) {
    std::lock_guard<std::mutex> lock(g_event_write_mutex);
    GlfwQueuedEvent& ev = g_events[g_in_event_index];
    ev.type = type;
    ev.i1 = i1;
    ev.i2 = i2;
    ev.i3 = i3;
    ev.i4 = i4;
    g_in_event_index = (g_in_event_index + 1) % kEventRingSize;
    g_event_counter.fetch_add(1, std::memory_order_release);
}

JNIEnv* attach_vm_env(JavaVM* vm) {
    if (!vm) return nullptr;
    JNIEnv* env = nullptr;
    jint res = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (res == JNI_EDETACHED) {
        if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            return nullptr;
        }
    }
    return env;
}

// ============================================================================
// 2. LWJGL DynamicLinkLoader.ndlopen Hook (Bypasses Android Namespace Isolation)
// ============================================================================
void* g_vulkan_handle = nullptr;

void* load_system_vulkan() {
    if (g_vulkan_handle) return g_vulkan_handle;
    g_vulkan_handle = dlopen("/system/lib64/libvulkan.so", RTLD_LAZY | RTLD_LOCAL);
    if (!g_vulkan_handle) {
        g_vulkan_handle = dlopen("libvulkan.so", RTLD_LAZY | RTLD_LOCAL);
    }
    return g_vulkan_handle;
}

jlong JNICALL ndlopen_bugfix(JNIEnv* /*env*/, jclass /*cls*/, jlong filename_ptr, jint jmode) {
    const char* filename = reinterpret_cast<const char*>(static_cast<uintptr_t>(filename_ptr));
    if (!filename) return 0;

    if (std::strstr(filename, "libvulkan.so") == filename) {
        return reinterpret_cast<jlong>(load_system_vulkan());
    }

    int mode = static_cast<int>(jmode);
    void* handle = dlopen(filename, mode);
    if (!handle && std::strchr(filename, '/') == nullptr) {
        if (!g_lwjgl_natives_dir.empty()) {
            std::string candidate = g_lwjgl_natives_dir + "/" + filename;
            handle = dlopen(candidate.c_str(), mode);
        }
        if (!handle && !g_native_lib_dir.empty()) {
            std::string candidate = g_native_lib_dir + "/" + filename;
            handle = dlopen(candidate.c_str(), mode);
        }
        if (!handle && !g_jre_lib_dir.empty()) {
            std::string candidate = g_jre_lib_dir + "/" + filename;
            handle = dlopen(candidate.c_str(), mode);
        }
    }
    if (!handle) {
        const char* err = dlerror();
        append_runtime_log(std::string("[GoLauncherLWJGL] ndlopen('") + filename + "') failed: " +
                           (err ? err : "unknown"));
    }
    return reinterpret_cast<jlong>(handle);
}

void install_lwjgl_dlopen_hook(JNIEnv* vm_env) {
    if (!vm_env) return;
    jclass loader_cls = vm_env->FindClass("org/lwjgl/system/linux/DynamicLinkLoader");
    if (!loader_cls) {
        vm_env->ExceptionClear();
        return;
    }
    JNINativeMethod method_def = {
        const_cast<char*>("ndlopen"),
        const_cast<char*>("(JI)J"),
        reinterpret_cast<void*>(&ndlopen_bugfix)
    };
    if (vm_env->RegisterNatives(loader_cls, &method_def, 1) != 0) {
        vm_env->ExceptionClear();
    } else {
        LOGI("Installed LWJGL DynamicLinkLoader.ndlopen namespace hook");
    }
}

// ============================================================================
// 3. Dynamic EGL + MobileGlues / GL4ES Context & Window Surface Bridge
// ============================================================================
struct GlWindowBundle {
    EGLConfig config = nullptr;
    EGLint format = WINDOW_FORMAT_RGBA_8888;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    ANativeWindow* bound_window = nullptr;
    uint64_t surface_generation = 0;
    bool is_pbuffer = false;
};

EGLDisplay g_egl_display = EGL_NO_DISPLAY;
thread_local GlWindowBundle* g_current_bundle = nullptr;
bool g_force_vsync = false;

// ============================================================================
// Android ADPF (PerformanceHintManager NDK API — Android 12+ / API 31+)
// Tells Snapdragon/Samsung/Dimensity schedulers to keep CPU & GPU clocks high!
// ============================================================================
struct APerformanceHintManager;
struct APerformanceHintSession;
using APerformanceHint_getManager_t = APerformanceHintManager* (*)();
using APerformanceHint_createSession_t = APerformanceHintSession* (*)(
    APerformanceHintManager*, const int32_t*, size_t, int64_t);
using APerformanceHint_reportActualWorkDuration_t = int (*)(APerformanceHintSession*, int64_t);
using APerformanceHint_closeSession_t = void (*)(APerformanceHintSession*);

APerformanceHint_reportActualWorkDuration_t g_adpf_report = nullptr;
APerformanceHint_closeSession_t g_adpf_close = nullptr;
APerformanceHintSession* g_adpf_session = nullptr;
int64_t g_last_frame_ns = 0;

static inline int64_t monotonic_now_ns() {
    struct timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
}

void init_adpf_render_session() {
    if (g_adpf_session) return;
    void* android_h = dlopen("libandroid.so", RTLD_LAZY | RTLD_LOCAL);
    if (!android_h) return;

    auto get_mgr = reinterpret_cast<APerformanceHint_getManager_t>(
        dlsym(android_h, "APerformanceHint_getManager"));
    auto create_sess = reinterpret_cast<APerformanceHint_createSession_t>(
        dlsym(android_h, "APerformanceHint_createSession"));
    g_adpf_report = reinterpret_cast<APerformanceHint_reportActualWorkDuration_t>(
        dlsym(android_h, "APerformanceHint_reportActualWorkDuration"));
    g_adpf_close = reinterpret_cast<APerformanceHint_closeSession_t>(
        dlsym(android_h, "APerformanceHint_closeSession"));

    if (!get_mgr || !create_sess || !g_adpf_report) return;
    APerformanceHintManager* mgr = get_mgr();
    if (!mgr) return;

    int32_t tid = static_cast<int32_t>(syscall(SYS_gettid));
    // Target 8.33 ms (120 FPS) so Android scheduler & GPU DVFS boost Prime/Big cores + GPU clocks!
    constexpr int64_t kTarget120FpsNs = 8333333LL;
    g_adpf_session = create_sess(mgr, &tid, 1, kTarget120FpsNs);
    if (g_adpf_session) {
        g_last_frame_ns = monotonic_now_ns();
        append_runtime_log("[GoLauncherPerf] Android ADPF 120Hz PerformanceHint session active for Render Thread (tid=" +
                           std::to_string(tid) + ")");
    }
}

EGLBoolean (*eglMakeCurrent_p)(EGLDisplay, EGLSurface, EGLSurface, EGLContext) = nullptr;
EGLBoolean (*eglDestroyContext_p)(EGLDisplay, EGLContext) = nullptr;
EGLBoolean (*eglDestroySurface_p)(EGLDisplay, EGLSurface) = nullptr;
EGLBoolean (*eglTerminate_p)(EGLDisplay) = nullptr;
EGLBoolean (*eglReleaseThread_p)(void) = nullptr;
EGLContext (*eglGetCurrentContext_p)(void) = nullptr;
EGLDisplay (*eglGetDisplay_p)(EGLNativeDisplayType) = nullptr;
EGLBoolean (*eglInitialize_p)(EGLDisplay, EGLint*, EGLint*) = nullptr;
EGLBoolean (*eglChooseConfig_p)(EGLDisplay, const EGLint*, EGLConfig*, EGLint, EGLint*) = nullptr;
EGLBoolean (*eglGetConfigAttrib_p)(EGLDisplay, EGLConfig, EGLint, EGLint*) = nullptr;
EGLBoolean (*eglBindAPI_p)(EGLenum) = nullptr;
EGLSurface (*eglCreatePbufferSurface_p)(EGLDisplay, EGLConfig, const EGLint*) = nullptr;
EGLSurface (*eglCreateWindowSurface_p)(EGLDisplay, EGLConfig, EGLNativeWindowType, const EGLint*) = nullptr;
EGLBoolean (*eglSwapBuffers_p)(EGLDisplay, EGLSurface) = nullptr;
EGLint (*eglGetError_p)(void) = nullptr;
EGLContext (*eglCreateContext_p)(EGLDisplay, EGLConfig, EGLContext, const EGLint*) = nullptr;
EGLBoolean (*eglSwapInterval_p)(EGLDisplay, EGLint) = nullptr;
EGLBoolean (*eglQuerySurface_p)(EGLDisplay, EGLSurface, EGLint, EGLint*) = nullptr;
__eglMustCastToProperFunctionPointerType (*eglGetProcAddress_p)(const char*) = nullptr;

bool load_egl_dispatch() {
    if (eglGetDisplay_p != nullptr) return true;

    const char* custom_egl = std::getenv("POJAVEXEC_EGL");
    void* handle = nullptr;
    if (custom_egl && custom_egl[0] != '\0') {
        if (!g_native_lib_dir.empty() && std::strchr(custom_egl, '/') == nullptr) {
            std::string full = g_native_lib_dir + "/" + custom_egl;
            handle = dlopen(full.c_str(), RTLD_NOW | RTLD_GLOBAL);
        }
        if (!handle) {
            handle = dlopen(custom_egl, RTLD_NOW | RTLD_GLOBAL);
        }
        if (handle && dlsym(handle, "eglGetDisplay") != nullptr) {
            append_runtime_log(std::string("[GoLauncherEGL] Bound custom EGL provider: ") + custom_egl);
        } else {
            if (handle) {
                append_runtime_log(std::string("[GoLauncherEGL] ") + custom_egl +
                                   " does not export eglGetDisplay; binding system libEGL.so");
                handle = nullptr;
            } else {
                const char* err = dlerror();
                append_runtime_log(std::string("[GoLauncherEGL] Custom EGL fallback to system libEGL.so: ") +
                                   (err ? err : "unknown"));
            }
        }
    }
    if (!handle) {
        handle = dlopen("libEGL.so", RTLD_LAZY | RTLD_LOCAL);
    }
    if (!handle) {
        append_runtime_log("[GoLauncherEGL] ERROR: Unable to dlopen libEGL.so");
        return false;
    }

    eglGetProcAddress_p = reinterpret_cast<decltype(eglGetProcAddress_p)>(
        dlsym(handle, "eglGetProcAddress"));

    auto resolve_sym = [&](const char* name) -> void* {
        void* sym = nullptr;
        if (eglGetProcAddress_p) {
            sym = reinterpret_cast<void*>(eglGetProcAddress_p(name));
        }
        if (!sym) {
            sym = dlsym(handle, name);
        }
        return sym;
    };

    eglBindAPI_p = reinterpret_cast<decltype(eglBindAPI_p)>(resolve_sym("eglBindAPI"));
    eglChooseConfig_p = reinterpret_cast<decltype(eglChooseConfig_p)>(resolve_sym("eglChooseConfig"));
    eglCreateContext_p = reinterpret_cast<decltype(eglCreateContext_p)>(resolve_sym("eglCreateContext"));
    eglCreatePbufferSurface_p = reinterpret_cast<decltype(eglCreatePbufferSurface_p)>(resolve_sym("eglCreatePbufferSurface"));
    eglCreateWindowSurface_p = reinterpret_cast<decltype(eglCreateWindowSurface_p)>(resolve_sym("eglCreateWindowSurface"));
    eglDestroyContext_p = reinterpret_cast<decltype(eglDestroyContext_p)>(resolve_sym("eglDestroyContext"));
    eglDestroySurface_p = reinterpret_cast<decltype(eglDestroySurface_p)>(resolve_sym("eglDestroySurface"));
    eglGetConfigAttrib_p = reinterpret_cast<decltype(eglGetConfigAttrib_p)>(resolve_sym("eglGetConfigAttrib"));
    eglGetCurrentContext_p = reinterpret_cast<decltype(eglGetCurrentContext_p)>(resolve_sym("eglGetCurrentContext"));
    eglGetDisplay_p = reinterpret_cast<decltype(eglGetDisplay_p)>(resolve_sym("eglGetDisplay"));
    eglGetError_p = reinterpret_cast<decltype(eglGetError_p)>(resolve_sym("eglGetError"));
    eglInitialize_p = reinterpret_cast<decltype(eglInitialize_p)>(resolve_sym("eglInitialize"));
    eglMakeCurrent_p = reinterpret_cast<decltype(eglMakeCurrent_p)>(resolve_sym("eglMakeCurrent"));
    eglSwapBuffers_p = reinterpret_cast<decltype(eglSwapBuffers_p)>(resolve_sym("eglSwapBuffers"));
    eglReleaseThread_p = reinterpret_cast<decltype(eglReleaseThread_p)>(resolve_sym("eglReleaseThread"));
    eglSwapInterval_p = reinterpret_cast<decltype(eglSwapInterval_p)>(resolve_sym("eglSwapInterval"));
    eglTerminate_p = reinterpret_cast<decltype(eglTerminate_p)>(resolve_sym("eglTerminate"));
    eglQuerySurface_p = reinterpret_cast<decltype(eglQuerySurface_p)>(resolve_sym("eglQuerySurface"));

    return eglGetDisplay_p && eglInitialize_p && eglChooseConfig_p && eglCreateContext_p &&
           eglMakeCurrent_p && eglSwapBuffers_p;
}

void gl4es_get_display_dimensions(int* width, int* height) {
    if (g_current_bundle && g_current_bundle->surface != EGL_NO_SURFACE && eglQuerySurface_p) {
        if (eglQuerySurface_p(g_egl_display, g_current_bundle->surface, EGL_WIDTH, width) &&
            eglQuerySurface_p(g_egl_display, g_current_bundle->surface, EGL_HEIGHT, height)) {
            return;
        }
    }
    *width = g_saved_width.load(std::memory_order_acquire);
    *height = g_saved_height.load(std::memory_order_acquire);
}

void rebuild_bundle_surface(GlWindowBundle* bundle) {
    if (!bundle) return;

    if (bundle->surface != EGL_NO_SURFACE) {
        eglDestroySurface_p(g_egl_display, bundle->surface);
        bundle->surface = EGL_NO_SURFACE;
    }
    if (bundle->bound_window) {
        ANativeWindow_release(bundle->bound_window);
        bundle->bound_window = nullptr;
    }

    ANativeWindow* win = nullptr;
    uint64_t gen = 0;
    {
        std::lock_guard<std::mutex> lock(g_window_mutex);
        win = g_active_window;
        gen = g_surface_generation.load(std::memory_order_acquire);
        if (win && ANativeWindow_getWidth(win) > 0 && ANativeWindow_getHeight(win) > 0) {
            ANativeWindow_acquire(win);
        } else {
            win = nullptr;
        }
    }

    if (win) {
        int32_t w = g_saved_width.load(std::memory_order_acquire);
        int32_t h = g_saved_height.load(std::memory_order_acquire);
        ANativeWindow_setBuffersGeometry(win, w, h, bundle->format ? bundle->format : WINDOW_FORMAT_RGBA_8888);
        bundle->surface = eglCreateWindowSurface_p(g_egl_display, bundle->config, win, nullptr);
        if (bundle->surface != EGL_NO_SURFACE) {
            bundle->bound_window = win;
            bundle->surface_generation = gen;
            bundle->is_pbuffer = false;
            return;
        }
        ANativeWindow_release(win);
    }

    const EGLint pbuf_attrs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    bundle->surface = eglCreatePbufferSurface_p(g_egl_display, bundle->config, pbuf_attrs);
    bundle->surface_generation = gen;
    bundle->is_pbuffer = true;
}

void notify_glfw_monitor_size(int width, int height) {
    if (g_glfw_vm_env && g_vm_glfw_class && g_method_internal_change_monitor_size) {
        g_glfw_vm_env->CallStaticVoidMethod(
            g_vm_glfw_class, g_method_internal_change_monitor_size, width, height);
    }
}

void notify_glfw_window_size(void* window) {
    if (g_glfw_vm_env && g_vm_glfw_class && g_method_internal_window_size_changed) {
        g_glfw_vm_env->CallStaticVoidMethod(
            g_vm_glfw_class, g_method_internal_window_size_changed, reinterpret_cast<jlong>(window));
    }
}

// ============================================================================
// 4. ARM64 Big.LITTLE Performance / Prime Core Affinity & GPU Probe
// ============================================================================
int pin_current_thread_to_performance_cores() {
    const int num_cpus = sysconf(_SC_NPROCESSORS_CONF);
    if (num_cpus <= 2) return 0;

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
        if (f.is_open()) f >> khz;
        cpus.push_back({i, khz});
        if (khz > peak_khz) peak_khz = khz;
    }

    cpu_set_t mask;
    CPU_ZERO(&mask);
    int pinned_count = 0;

    if (peak_khz > 0) {
        // Include ALL Prime + Big performance cores (>= 65% of peak) so the render thread
        // never gets trapped on a single saturated core, while avoiding slow little cores!
        const long threshold = static_cast<long>(peak_khz * 0.65);
        for (const auto& c : cpus) {
            if (c.max_khz >= threshold) {
                CPU_SET(c.cpu_id, &mask);
                ++pinned_count;
            }
        }
    }
    if (pinned_count < 2) {
        CPU_ZERO(&mask);
        pinned_count = 0;
        for (int i = num_cpus / 2; i < num_cpus; ++i) {
            CPU_SET(i, &mask);
            ++pinned_count;
        }
    }
    if (sched_setaffinity(0, sizeof(cpu_set_t), &mask) == 0) {
        return pinned_count;
    }
    return 0;
}

std::string probe_egl_gpu_renderer() {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY) return "Android GPU";
    if (!eglInitialize(display, nullptr, nullptr)) return "Android GPU";

    const EGLint config_attribs[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
        EGL_NONE
    };
    EGLConfig cfg;
    EGLint num_configs = 0;
    if (!eglChooseConfig(display, config_attribs, &cfg, 1, &num_configs) || num_configs == 0) {
        eglTerminate(display);
        return "Android GLES GPU";
    }
    const EGLint pbuf_attribs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    EGLSurface surface = eglCreatePbufferSurface(display, cfg, pbuf_attribs);
    const EGLint ctx_attribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLContext ctx = eglCreateContext(display, cfg, EGL_NO_CONTEXT, ctx_attribs);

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
// 5. Stdout/Stderr Pipe Redirector & Recursive Android Bionic JRE Preloader
// ============================================================================
int g_stdio_pipe[2] = {-1, -1};
std::atomic<bool> g_stdio_redirected{false};

void* stdio_logger_thread(void* /*arg*/) {
    char buf[1024];
    std::string line_acc;
    ssize_t n = 0;
    while ((n = read(g_stdio_pipe[0], buf, sizeof(buf) - 1)) > 0) {
        buf[n] = '\0';
        line_acc.append(buf, static_cast<size_t>(n));
        size_t pos = 0;
        while ((pos = line_acc.find('\n')) != std::string::npos) {
            std::string line = line_acc.substr(0, pos);
            if (!line.empty() && line.back() == '\r') line.pop_back();
            append_runtime_log(line);
            line_acc.erase(0, pos + 1);
        }
        if (line_acc.size() > 2048) {
            append_runtime_log(line_acc);
            line_acc.clear();
        }
    }
    if (!line_acc.empty()) {
        append_runtime_log(line_acc);
    }
    return nullptr;
}

void flush_logs_on_process_exit() {
    std::fflush(stdout);
    std::fflush(stderr);
    // Give the background pipe reader thread 180ms to write any final Java stack trace to disk
    usleep(180000);
    append_runtime_log("[GoLauncherEngine] Native ':game' process exiting (atexit flush complete).");
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_fp) {
        std::fflush(g_log_fp);
        std::fclose(g_log_fp);
        g_log_fp = nullptr;
    }
}

void start_stdio_logger() {
    if (g_stdio_redirected.exchange(true)) return;
    setvbuf(stdout, nullptr, _IONBF, 0);
    setvbuf(stderr, nullptr, _IONBF, 0);
    if (pipe(g_stdio_pipe) == 0) {
        dup2(g_stdio_pipe[1], STDOUT_FILENO);
        dup2(g_stdio_pipe[1], STDERR_FILENO);
        pthread_t tid;
        pthread_create(&tid, nullptr, stdio_logger_thread, nullptr);
        pthread_detach(tid);
    }
    std::atexit(&flush_logs_on_process_exit);
}

void collect_so_files_recursive(const std::string& dir_path, std::vector<std::string>& out) {
    DIR* dir = opendir(dir_path.c_str());
    if (!dir) return;
    struct dirent* ent = nullptr;
    while ((ent = readdir(dir)) != nullptr) {
        if (std::strcmp(ent->d_name, ".") == 0 || std::strcmp(ent->d_name, "..") == 0) {
            continue;
        }
        std::string full = dir_path + "/" + ent->d_name;
        struct stat st{};
        if (stat(full.c_str(), &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) {
            collect_so_files_recursive(full, out);
        } else if (S_ISREG(st.st_mode)) {
            std::string fname(ent->d_name);
            if (fname.size() > 3 && fname.substr(fname.size() - 3) == ".so") {
                out.push_back(full);
            }
        }
    }
    closedir(dir);
}

using JLI_Launch_t = jint (*)(
    int argc, char** argv,
    int jargc, const char** jargv,
    int appclassc, const char** appclassv,
    const char* fullversion,
    const char* dotversion,
    const char* pname,
    const char* lname,
    jboolean javaargs,
    jboolean cpwildcard,
    jboolean javaw,
    jint ergo
);

} // namespace

// Disable Android Bionic ARM64 TBI heap pointer tagging so OpenJDK HotSpot compressed/masked pointers never abort free()
__attribute__((constructor))
void disable_bionic_heap_pointer_tagging() {
#if defined(__BIONIC__)
    constexpr int kBionicSetHeapTaggingLevel = -204;
    mallopt(kBionicSetHeapTaggingLevel, 0);
#endif
}

// ============================================================================
// JNI_OnLoad: Dual-VM Hook (First load = Android ART, Second load = OpenJDK!)
// ============================================================================
GL_EXPORT JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    if (g_dalvik_vm == nullptr) {
        g_dalvik_vm = vm;
        LOGI("libpojavexec loaded in Android ART VM (%p)", vm);
    } else if (vm != g_dalvik_vm) {
        g_runtime_vm = vm;
        LOGI("libpojavexec attached to ARM64 OpenJDK VM (%p)", vm);
        JNIEnv* vm_env = attach_vm_env(vm);
        install_lwjgl_dlopen_hook(vm_env);
    }
    return JNI_VERSION_1_6;
}

// ============================================================================
// Exported C Functions Called Directly by LWJGL3 `org.lwjgl.glfw.GLFW`
// ============================================================================
GL_EXPORT void* getProcAddress(const char* procname) {
    if (!eglGetProcAddress_p) load_egl_dispatch();
    return eglGetProcAddress_p ? reinterpret_cast<void*>(eglGetProcAddress_p(procname)) : nullptr;
}

GL_EXPORT int pojavInit() {
    g_glfw_vm_env = attach_vm_env(g_runtime_vm);
    if (!g_glfw_vm_env) {
        append_runtime_log("[GoLauncherGLFW] ERROR: Failed to attach OpenJDK JNIEnv on GLFW thread");
        return 0;
    }

    // Wait up to 5 seconds if Android SurfaceView is still completing layout
    for (int i = 0; i < 100; ++i) {
        {
            std::lock_guard<std::mutex> lock(g_window_mutex);
            if (g_active_window != nullptr) break;
        }
        usleep(50000);
    }

    int w = g_saved_width.load(std::memory_order_acquire);
    int h = g_saved_height.load(std::memory_order_acquire);
    notify_glfw_monitor_size(w, h);

    // Boost ONLY the Minecraft Render Thread priority & Big/Prime affinity (leaving all GC/JIT/Chunk threads free on ALL cores!)
    setpriority(PRIO_PROCESS, 0, -10);
    init_adpf_render_session();
    const char* pin_env = std::getenv("GOLAUNCHER_PIN_RENDER_THREAD");
    if (!pin_env || std::strcmp(pin_env, "0") != 0) {
        int pinned = pin_current_thread_to_performance_cores();
        if (pinned > 0) {
            append_runtime_log("[GoLauncherPerf] Boosted Render Thread priority (nice -10) & pinned to " +
                               std::to_string(pinned) + " Prime/Big cores (background threads unpinned on all cores)");
        }
    }

    const char* vsync_env = std::getenv("FORCE_VSYNC");
    g_force_vsync = (vsync_env && std::strcmp(vsync_env, "true") == 0);

    if (!load_egl_dispatch()) {
        return 0;
    }
    g_egl_display = eglGetDisplay_p(EGL_DEFAULT_DISPLAY);
    if (g_egl_display == EGL_NO_DISPLAY) {
        append_runtime_log("[GoLauncherEGL] ERROR: eglGetDisplay returned EGL_NO_DISPLAY");
        return 0;
    }
    if (eglInitialize_p(g_egl_display, nullptr, nullptr) != EGL_TRUE) {
        append_runtime_log("[GoLauncherEGL] ERROR: eglInitialize failed");
        return 0;
    }
    append_runtime_log("[GoLauncherEGL] Initialized EGL display (" + std::to_string(w) + "x" + std::to_string(h) + ")");
    return 1;
}

GL_EXPORT void pojavSetWindowHint(int /*hint*/, int /*value*/) {
    // Handled dynamically via renderer environment
}

GL_EXPORT void* pojavCreateContext(void* context_src) {
    if (g_egl_display == EGL_NO_DISPLAY && !pojavInit()) {
        return nullptr;
    }

    auto* bundle = new GlWindowBundle();
    const EGLint cfg_attrs_es3[] = {
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_NONE
    };
    const EGLint cfg_attrs_es2[] = {
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
        EGL_NONE
    };
    EGLint num_configs = 0;
    if ((!eglChooseConfig_p(g_egl_display, cfg_attrs_es3, &bundle->config, 1, &num_configs) || num_configs == 0) &&
        (!eglChooseConfig_p(g_egl_display, cfg_attrs_es2, &bundle->config, 1, &num_configs) || num_configs == 0)) {
        append_runtime_log("[GoLauncherEGL] ERROR: eglChooseConfig found 0 matching configs");
        delete bundle;
        return nullptr;
    }
    if (eglGetConfigAttrib_p) {
        eglGetConfigAttrib_p(g_egl_display, bundle->config, EGL_NATIVE_VISUAL_ID, &bundle->format);
    }
    if (eglBindAPI_p) {
        eglBindAPI_p(EGL_OPENGL_ES_API);
    }

    int es_ver = 3;
    if (const char* es_env = std::getenv("LIBGL_ES")) {
        int parsed = static_cast<int>(std::strtol(es_env, nullptr, 10));
        if (parsed >= 2 && parsed <= 3) es_ver = parsed;
    }

    auto* share_bundle = static_cast<GlWindowBundle*>(context_src);
    EGLContext share_ctx = share_bundle ? share_bundle->context : EGL_NO_CONTEXT;

    // Try EGL_CONTEXT_OPENGL_NO_ERROR_KHR (0x31B3) first so Adreno/Mali GPU driver skips internal GL error validation!
    constexpr EGLint kEglContextOpenGlNoErrorKhr = 0x31B3;
    const EGLint ctx_attrs_noerr[] = {
        EGL_CONTEXT_CLIENT_VERSION, es_ver,
        kEglContextOpenGlNoErrorKhr, EGL_TRUE,
        EGL_NONE
    };
    const EGLint ctx_attrs_primary[] = {EGL_CONTEXT_CLIENT_VERSION, es_ver, EGL_NONE};
    bundle->context = eglCreateContext_p(g_egl_display, bundle->config, share_ctx, ctx_attrs_noerr);
    if (bundle->context != EGL_NO_CONTEXT) {
        append_runtime_log("[GoLauncherEGL] Created ARM64 OpenGL/GLES3 NO_ERROR context successfully");
    } else {
        bundle->context = eglCreateContext_p(g_egl_display, bundle->config, share_ctx, ctx_attrs_primary);
        if (bundle->context == EGL_NO_CONTEXT && es_ver == 3) {
            const EGLint ctx_attrs_fallback[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
            bundle->context = eglCreateContext_p(g_egl_display, bundle->config, share_ctx, ctx_attrs_fallback);
        }
        if (bundle->context != EGL_NO_CONTEXT) {
            append_runtime_log("[GoLauncherEGL] Created ARM64 OpenGL/GLES context successfully");
        }
    }

    if (bundle->context == EGL_NO_CONTEXT) {
        append_runtime_log("[GoLauncherEGL] ERROR: eglCreateContext failed");
        delete bundle;
        return nullptr;
    }
    return bundle;
}

GL_EXPORT void* pojavGetCurrentContext() {
    return g_current_bundle;
}

GL_EXPORT void pojavMakeCurrent(void* window) {
    auto* bundle = static_cast<GlWindowBundle*>(window);
    if (!bundle) {
        if (g_egl_display != EGL_NO_DISPLAY && eglMakeCurrent_p) {
            eglMakeCurrent_p(g_egl_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }
        g_current_bundle = nullptr;
        return;
    }
    if (bundle->surface == EGL_NO_SURFACE) {
        rebuild_bundle_surface(bundle);
    }
    if (eglMakeCurrent_p(g_egl_display, bundle->surface, bundle->surface, bundle->context) == EGL_TRUE) {
        g_current_bundle = bundle;
        if (eglSwapInterval_p && !g_force_vsync) {
            eglSwapInterval_p(g_egl_display, 0);
        }
    } else {
        append_runtime_log("[GoLauncherEGL] WARNING: eglMakeCurrent failed, rebuilding surface");
        rebuild_bundle_surface(bundle);
        if (eglMakeCurrent_p(g_egl_display, bundle->surface, bundle->surface, bundle->context) == EGL_TRUE) {
            g_current_bundle = bundle;
            if (eglSwapInterval_p && !g_force_vsync) {
                eglSwapInterval_p(g_egl_display, 0);
            }
        }
    }
}

GL_EXPORT void pojavSwapBuffers() {
    if (!g_current_bundle || g_egl_display == EGL_NO_DISPLAY) return;

    const uint64_t latest_gen = g_surface_generation.load(std::memory_order_relaxed);
    if (__builtin_expect(
            g_current_bundle->surface_generation != latest_gen ||
                (g_current_bundle->is_pbuffer && g_active_window != nullptr),
            0)) {
        eglMakeCurrent_p(g_egl_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        rebuild_bundle_surface(g_current_bundle);
        eglMakeCurrent_p(g_egl_display, g_current_bundle->surface, g_current_bundle->surface, g_current_bundle->context);
        if (eglSwapInterval_p && !g_force_vsync) {
            eglSwapInterval_p(g_egl_display, 0);
        }
    }

    if (g_current_bundle->surface != EGL_NO_SURFACE) {
        if (eglSwapBuffers_p(g_egl_display, g_current_bundle->surface) != EGL_TRUE) {
            if (eglGetError_p && eglGetError_p() == EGL_BAD_SURFACE) {
                eglMakeCurrent_p(g_egl_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
                rebuild_bundle_surface(g_current_bundle);
                eglMakeCurrent_p(g_egl_display, g_current_bundle->surface, g_current_bundle->surface, g_current_bundle->context);
            }
        }
        // Report actual frame time to Android ADPF so Snapdragon/Mali DVFS stays boosted!
        if (g_adpf_session && g_adpf_report) {
            int64_t now = monotonic_now_ns();
            int64_t dur = now - g_last_frame_ns;
            g_last_frame_ns = now;
            if (dur > 500000LL && dur < 200000000LL) {
                g_adpf_report(g_adpf_session, dur);
            }
        }
    }
}

GL_EXPORT void pojavSwapInterval(int interval) {
    if (g_egl_display != EGL_NO_DISPLAY && eglSwapInterval_p) {
        eglSwapInterval_p(g_egl_display, g_force_vsync ? 1 : interval);
    }
}

GL_EXPORT void pojavTerminate() {
    if (g_adpf_session && g_adpf_close) {
        g_adpf_close(g_adpf_session);
        g_adpf_session = nullptr;
    }
    if (g_egl_display != EGL_NO_DISPLAY && eglMakeCurrent_p) {
        eglMakeCurrent_p(g_egl_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    }
    g_current_bundle = nullptr;
}

GL_EXPORT void pojavStartPumping() {
    size_t counter = g_event_counter.load(std::memory_order_acquire);
    size_t index = g_out_event_index;
    size_t target = (index + counter) % kEventRingSize;

    g_in_event_count = counter;
    g_out_target_index = target;

    const double cx = g_cursor_x.load(std::memory_order_relaxed);
    const double cy = g_cursor_y.load(std::memory_order_relaxed);
    if ((cx != g_last_cursor_x || cy != g_last_cursor_y) && g_cb_CursorPos) {
        g_last_cursor_x = cx;
        g_last_cursor_y = cy;
        g_should_update_mouse = true;
    }
    if (g_should_update_monitor_size.load(std::memory_order_acquire)) {
        notify_glfw_monitor_size(
            g_saved_width.load(std::memory_order_acquire),
            g_saved_height.load(std::memory_order_acquire)
        );
        g_monitor_size_consumed = true;
    }
}

GL_EXPORT void pojavPumpEvents(void* window) {
    if (g_should_update_mouse && g_cb_CursorPos) {
        g_cb_CursorPos(window, std::floor(g_last_cursor_x), std::floor(g_last_cursor_y));
    }
    if (g_should_update_monitor_size.load(std::memory_order_acquire)) {
        notify_glfw_window_size(window);
    }

    size_t index = g_out_event_index;
    const size_t target = g_out_target_index;
    while (index != target) {
        const GlfwQueuedEvent& ev = g_events[index];
        switch (ev.type) {
            case EVENT_TYPE_CHAR:
                if (g_cb_Char) g_cb_Char(window, static_cast<unsigned int>(ev.i1));
                break;
            case EVENT_TYPE_CHAR_MODS:
                if (g_cb_CharMods) g_cb_CharMods(window, static_cast<unsigned int>(ev.i1), ev.i2);
                break;
            case EVENT_TYPE_KEY:
                if (g_cb_Key) g_cb_Key(window, ev.i1, ev.i2, ev.i3, ev.i4);
                break;
            case EVENT_TYPE_MOUSE_BUTTON:
                if (g_cb_MouseButton) g_cb_MouseButton(window, ev.i1, ev.i2, ev.i3);
                break;
            case EVENT_TYPE_CURSOR_ENTER:
                if (g_cb_CursorEnter) g_cb_CursorEnter(window, ev.i1);
                break;
            case EVENT_TYPE_SCROLL:
                if (g_cb_Scroll) g_cb_Scroll(window, static_cast<double>(ev.i1), static_cast<double>(ev.i2));
                break;
        }
        index = (index + 1) % kEventRingSize;
    }
}

GL_EXPORT void pojavStopPumping() {
    g_out_event_index = g_out_target_index;
    g_event_counter.fetch_sub(g_in_event_count, std::memory_order_acq_rel);
    g_should_update_mouse = false;
    if (g_should_update_monitor_size.load(std::memory_order_acquire) && g_monitor_size_consumed) {
        g_should_update_monitor_size.store(false, std::memory_order_release);
        g_monitor_size_consumed = false;
    }
}

// ============================================================================
// Exported JNI Functions for `org.lwjgl.glfw.GLFW`, `CallbackBridge`, & `PojavRendererInit`
// ============================================================================
GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_opengl_PojavRendererInit_nativeInitGl4esInternals(
    JNIEnv* env, jclass /*clazz*/, jobject function_provider
) {
    if (!function_provider) return;
    jclass cls = env->GetObjectClass(function_provider);
    jmethodID mid = env->GetMethodID(cls, "getFunctionAddress", "(Ljava/lang/CharSequence;)J");
    if (!mid) {
        env->ExceptionClear();
        return;
    }
    jstring sym_name = env->NewStringUTF("set_getmainfbsize");
    jlong addr = env->CallLongMethod(function_provider, mid, sym_name);
    env->DeleteLocalRef(sym_name);
    if (addr != 0) {
        auto fn = reinterpret_cast<void (*)(void (*)(int*, int*))>(static_cast<uintptr_t>(addr));
        fn(&gl4es_get_display_dimensions);
    }
}

GL_EXPORT JNIEXPORT jlong JNICALL
Java_org_lwjgl_vulkan_VK_getVulkanDriverHandle(JNIEnv* /*env*/, jclass /*thiz*/) {
    return reinterpret_cast<jlong>(load_system_vulkan());
}

GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nativeInitializeGLFWNativeBridge(JNIEnv* env, jclass /*clazz*/) {
    if (!g_runtime_vm) {
        env->GetJavaVM(&g_runtime_vm);
    }
    jclass local_cls = env->FindClass("org/lwjgl/glfw/GLFW");
    if (!local_cls) return;
    g_vm_glfw_class = static_cast<jclass>(env->NewGlobalRef(local_cls));
    g_method_set_window_attrib = env->GetStaticMethodID(g_vm_glfw_class, "glfwSetWindowAttrib", "(JII)V");
    g_method_internal_window_size_changed = env->GetStaticMethodID(g_vm_glfw_class, "internalWindowSizeChanged", "(J)V");
    g_method_internal_change_monitor_size = env->GetStaticMethodID(g_vm_glfw_class, "internalChangeMonitorSize", "(II)V");

    jfieldID key_fid = env->GetStaticFieldID(g_vm_glfw_class, "keyDownBuffer", "Ljava/nio/ByteBuffer;");
    if (key_fid) {
        jobject buf = env->GetStaticObjectField(g_vm_glfw_class, key_fid);
        if (buf) g_key_down_buffer = static_cast<jbyte*>(env->GetDirectBufferAddress(buf));
    }
    jfieldID mouse_fid = env->GetStaticFieldID(g_vm_glfw_class, "mouseDownBuffer", "Ljava/nio/ByteBuffer;");
    if (mouse_fid) {
        jobject buf = env->GetStaticObjectField(g_vm_glfw_class, mouse_fid);
        if (buf) g_mouse_down_buffer = static_cast<jbyte*>(env->GetDirectBufferAddress(buf));
    }
    // Ensure touch/mouse/keyboard input is live as soon as GLFW initializes the native bridge
    g_input_ready.store(true, std::memory_order_release);
}

#define DEFINE_GLFW_CALLBACK_SETTER(NAME) \
GL_EXPORT JNIEXPORT jlong JNICALL Java_org_lwjgl_glfw_GLFW_nglfwSet##NAME##Callback( \
    JNIEnv* /*env*/, jclass /*cls*/, jlong /*window*/, jlong callbackptr \
) { \
    jlong prev = static_cast<jlong>(reinterpret_cast<uintptr_t>(g_cb_##NAME)); \
    g_cb_##NAME = reinterpret_cast<GLFW_invoke_##NAME##_func>(static_cast<uintptr_t>(callbackptr)); \
    if (callbackptr != 0) g_input_ready.store(true, std::memory_order_release); \
    return prev; \
}

DEFINE_GLFW_CALLBACK_SETTER(Char)
DEFINE_GLFW_CALLBACK_SETTER(CharMods)
DEFINE_GLFW_CALLBACK_SETTER(CursorEnter)
DEFINE_GLFW_CALLBACK_SETTER(CursorPos)
DEFINE_GLFW_CALLBACK_SETTER(Key)
DEFINE_GLFW_CALLBACK_SETTER(MouseButton)
DEFINE_GLFW_CALLBACK_SETTER(Scroll)
#undef DEFINE_GLFW_CALLBACK_SETTER

GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwSetShowingWindow(JNIEnv* /*env*/, jclass /*clazz*/, jlong window) {
    g_showing_window = window;
}

GL_EXPORT JNIEXPORT jlong JNICALL
Java_org_lwjgl_glfw_GLFW_internalGetGamepadDataPointer(JNIEnv* /*env*/, jclass /*clazz*/) {
    return reinterpret_cast<jlong>(&g_gamepad_state);
}

GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPos(
    JNIEnv* env, jclass /*clazz*/, jlong /*window*/, jobject xpos, jobject ypos
) {
    if (xpos) {
        auto* px = static_cast<double*>(env->GetDirectBufferAddress(xpos));
        if (px) *px = g_cursor_x.load(std::memory_order_relaxed);
    }
    if (ypos) {
        auto* py = static_cast<double*>(env->GetDirectBufferAddress(ypos));
        if (py) *py = g_cursor_y.load(std::memory_order_relaxed);
    }
}

GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPosA(
    JNIEnv* env, jclass /*clazz*/, jlong /*window*/, jdoubleArray xpos, jdoubleArray ypos
) {
    const double cx = g_cursor_x.load(std::memory_order_relaxed);
    const double cy = g_cursor_y.load(std::memory_order_relaxed);
    if (xpos) env->SetDoubleArrayRegion(xpos, 0, 1, &cx);
    if (ypos) env->SetDoubleArrayRegion(ypos, 0, 1, &cy);
}

GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_glfwSetCursorPos(
    JNIEnv* /*env*/, jclass /*clazz*/, jlong /*window*/, jdouble xpos, jdouble ypos
) {
    g_last_cursor_x = xpos;
    g_last_cursor_y = ypos;
    g_cursor_x.store(xpos, std::memory_order_relaxed);
    g_cursor_y.store(ypos, std::memory_order_relaxed);
}

GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeSendData(
    JNIEnv* /*env*/, jclass /*clazz*/, jboolean /*isAndroid*/, jint /*type*/, jstring /*data*/
) {}

GL_EXPORT JNIEXPORT jboolean JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady(
    JNIEnv* /*env*/, jclass /*clazz*/, jboolean inputReady
) {
    if (inputReady == JNI_TRUE) {
        g_input_ready.store(true, std::memory_order_release);
    }
    // Return JNI_TRUE so GLFW pumps input safely on the render thread via pojavPumpEvents!
    return JNI_TRUE;
}

GL_EXPORT JNIEXPORT jstring JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeClipboard(
    JNIEnv* env, jclass /*clazz*/, jint /*action*/, jbyteArray /*copySrc*/
) {
    return env->NewStringUTF("");
}

GL_EXPORT JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeSetGrabbing(
    JNIEnv* /*env*/, jclass /*clazz*/, jboolean grabbing
) {
    g_cursor_grabbed.store(grabbing == JNI_TRUE, std::memory_order_release);
}

GL_EXPORT JNIEXPORT jobject JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeCreateGamepadButtonBuffer(JNIEnv* env, jclass /*clazz*/) {
    return env->NewDirectByteBuffer(g_gamepad_state.buttons, sizeof(g_gamepad_state.buttons));
}

GL_EXPORT JNIEXPORT jobject JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeCreateGamepadAxisBuffer(JNIEnv* env, jclass /*clazz*/) {
    return env->NewDirectByteBuffer(g_gamepad_state.axes, sizeof(g_gamepad_state.axes));
}

GL_EXPORT JNIEXPORT jboolean JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeEnableGamepadDirectInput(JNIEnv* /*env*/, jclass /*clazz*/) {
    return JNI_TRUE;
}

GL_EXPORT JNIEXPORT jfloat JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeGetAndroidDPI(JNIEnv* /*env*/, jclass /*clazz*/) {
    return g_android_dpi.load(std::memory_order_relaxed);
}

GL_EXPORT JNIEXPORT jboolean JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeNotifyLauncher(
    JNIEnv* /*env*/, jclass /*clazz*/, jint /*type*/, jintArray /*action*/
) {
    return JNI_FALSE;
}

// ============================================================================
// GoLauncher Kotlin `NativeGameBridge` Bindings
// ============================================================================
GL_EXPORT JNIEXPORT jstring JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeProbeGpuRenderer(
    JNIEnv* env, jclass /*clazz*/
) {
    const std::string gpu = probe_egl_gpu_renderer();
    return env->NewStringUTF(gpu.c_str());
}

GL_EXPORT JNIEXPORT jint JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePinPerformanceCores(
    JNIEnv* /*env*/, jclass /*clazz*/
) {
    return static_cast<jint>(pin_current_thread_to_performance_cores());
}

GL_EXPORT JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeSetAndroidDpi(
    JNIEnv* /*env*/, jclass /*clazz*/, jfloat dpi
) {
    if (dpi > 60.0f) {
        g_android_dpi.store(dpi, std::memory_order_relaxed);
    }
}

GL_EXPORT JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeAttachSurface(
    JNIEnv* env,
    jclass /*clazz*/,
    jobject surface,
    jint physical_w,
    jint physical_h,
    jint resolution_scale_pct
) {
    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (g_active_window) {
        ANativeWindow_release(g_active_window);
        g_active_window = nullptr;
    }
    if (!surface) {
        g_surface_generation.fetch_add(1, std::memory_order_acq_rel);
        return;
    }

    ANativeWindow* win = ANativeWindow_fromSurface(env, surface);
    if (!win) return;

    const int clamped_pct = std::max(50, std::min(100, static_cast<int>(resolution_scale_pct)));
    const int target_w = std::max(320, (static_cast<int>(physical_w) * clamped_pct) / 100);
    const int target_h = std::max(240, (static_cast<int>(physical_h) * clamped_pct) / 100);

    ANativeWindow_setBuffersGeometry(win, target_w, target_h, WINDOW_FORMAT_RGBA_8888);
    g_saved_width.store(target_w, std::memory_order_release);
    g_saved_height.store(target_h, std::memory_order_release);
    g_active_window = win;
    g_surface_generation.fetch_add(1, std::memory_order_acq_rel);
    g_monitor_size_consumed = false;
    g_should_update_monitor_size.store(true, std::memory_order_release);

    LOGI("Attached ANativeWindow: physical=%dx%d -> scaled=%dx%d (%d%%)",
         physical_w, physical_h, target_w, target_h, clamped_pct);
}

static inline bool is_glfw_input_available() {
    return g_input_ready.load(std::memory_order_acquire) ||
           g_cb_CursorPos != nullptr ||
           g_cb_MouseButton != nullptr ||
           g_cb_Key != nullptr;
}

GL_EXPORT JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushPointer(
    JNIEnv* /*env*/, jclass /*clazz*/, jfloat x, jfloat y
) {
    if (!is_glfw_input_available()) return;
    if (!g_cursor_entered.exchange(true)) {
        enqueue_glfw_event(EVENT_TYPE_CURSOR_ENTER, 1, 0, 0, 0);
    }
    g_cursor_x.store(static_cast<double>(x), std::memory_order_relaxed);
    g_cursor_y.store(static_cast<double>(y), std::memory_order_relaxed);
}

GL_EXPORT JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushMouseButton(
    JNIEnv* /*env*/, jclass /*clazz*/, jint button, jboolean pressed
) {
    if (!is_glfw_input_available()) return;
    const int action = pressed ? 1 : 0;
    if (g_mouse_down_buffer && button >= 0 && button < 8) {
        g_mouse_down_buffer[button] = static_cast<jbyte>(action);
    }
    enqueue_glfw_event(EVENT_TYPE_MOUSE_BUTTON, button, action, 0, 0);
}

GL_EXPORT JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushKey(
    JNIEnv* /*env*/, jclass /*clazz*/, jint glfw_keycode, jboolean pressed, jint mods
) {
    if (!is_glfw_input_available()) return;
    const int action = pressed ? 1 : 0;
    if (g_key_down_buffer && glfw_keycode >= 32 && (glfw_keycode - 31) < 317) {
        g_key_down_buffer[glfw_keycode - 31] = static_cast<jbyte>(action);
    }
    enqueue_glfw_event(EVENT_TYPE_KEY, glfw_keycode, 0, action, mods);
}

GL_EXPORT JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushChar(
    JNIEnv* /*env*/, jclass /*clazz*/, jint codepoint
) {
    if (!is_glfw_input_available()) return;
    enqueue_glfw_event(EVENT_TYPE_CHAR, codepoint, 0, 0, 0);
}

GL_EXPORT JNIEXPORT void JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativePushScroll(
    JNIEnv* /*env*/, jclass /*clazz*/, jfloat dx, jfloat dy
) {
    if (!is_glfw_input_available()) return;
    enqueue_glfw_event(EVENT_TYPE_SCROLL, static_cast<int>(dx), static_cast<int>(dy), 0, 0);
}

GL_EXPORT JNIEXPORT jboolean JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeIsCursorGrabbed(
    JNIEnv* /*env*/, jclass /*clazz*/
) {
    return g_cursor_grabbed.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

GL_EXPORT JNIEXPORT jint JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeSetEnvironment(
    JNIEnv* env, jclass /*clazz*/, jstring key_j, jstring val_j
) {
    const char* k = env->GetStringUTFChars(key_j, nullptr);
    const char* v = env->GetStringUTFChars(val_j, nullptr);
    const int rc = setenv(k, v, 1);
    env->ReleaseStringUTFChars(key_j, k);
    env->ReleaseStringUTFChars(val_j, v);
    return rc;
}

// ============================================================================
// ARM64 OpenJDK `JLI_Launch` Bootstrapper (Full Bionic Preload + Signal Clean)
// ============================================================================
GL_EXPORT JNIEXPORT jint JNICALL
Java_com_tonnamstudio_golauncher_engine_NativeGameBridge_nativeLaunchEmbeddedOpenJdk(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring java_home_j,
    jstring native_lib_dir_j,
    jstring lwjgl_natives_dir_j,
    jstring renderer_so_path_j,
    jstring game_dir_j,
    jstring main_class_j,
    jobjectArray jvm_opts_arr,
    jobjectArray game_args_arr,
    jstring log_file_j
) {
    auto get_jstr = [&](jstring js) -> std::string {
        if (!js) return {};
        const char* c = env->GetStringUTFChars(js, nullptr);
        std::string out(c ? c : "");
        if (c) env->ReleaseStringUTFChars(js, c);
        return out;
    };

    const std::string java_home = get_jstr(java_home_j);
    const std::string native_lib_dir = get_jstr(native_lib_dir_j);
    const std::string lwjgl_natives_dir = get_jstr(lwjgl_natives_dir_j);
    const std::string renderer_so = get_jstr(renderer_so_path_j);
    const std::string game_dir = get_jstr(game_dir_j);
    const std::string main_class = get_jstr(main_class_j);
    const std::string log_path = get_jstr(log_file_j);

    g_native_lib_dir = native_lib_dir;
    g_lwjgl_natives_dir = lwjgl_natives_dir;
    {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        g_runtime_log_path = log_path;
    }
    start_stdio_logger();

    // Detect JRE lib root (`lib` for OpenJDK 17/21/25, `jre/lib/aarch64` or `lib/aarch64` for OpenJDK 8)
    std::string jre_lib = java_home + "/lib";
    if (access((java_home + "/jre/lib/aarch64/server/libjvm.so").c_str(), R_OK) == 0) {
        jre_lib = java_home + "/jre/lib/aarch64";
    } else if (access((java_home + "/lib/aarch64/server/libjvm.so").c_str(), R_OK) == 0) {
        jre_lib = java_home + "/lib/aarch64";
    }
    g_jre_lib_dir = jre_lib;

    // CRITICAL:
    // 1. `getenv("LD_LIBRARY_PATH")` MUST NOT include `/server`, otherwise OpenJDK's `libjli.so`
    //    (`RequiresSetenv`) attempts `execve("/proc/self/exe")` which SELinux blocks -> `exit(1)`!
    // 2. Bionic's internal `__loader_android_update_LD_LIBRARY_PATH` MUST include `/server` first
    //    so `libverify.so` / `libjava.so` / `libjimage.so` resolve `DT_NEEDED: libjvm.so` on Android 10–15!
    const std::string env_ld_path = jre_lib + "/jli:" + jre_lib + ":" +
                                    lwjgl_natives_dir + ":" + native_lib_dir +
                                    ":/system/lib64:/vendor/lib64:/vendor/lib64/hw";
    const std::string bionic_ld_path = jre_lib + "/server:" + env_ld_path;

    setenv("LD_LIBRARY_PATH", env_ld_path.c_str(), 1);
    setenv("POJAV_NATIVEDIR", native_lib_dir.c_str(), 1);

    using update_ld_t = void (*)(const char*);
    void* libdl_h = dlopen("libdl.so", RTLD_LAZY);
    void* update_sym = libdl_h ? dlsym(libdl_h, "android_update_LD_LIBRARY_PATH") : nullptr;
    if (!update_sym && libdl_h) {
        update_sym = dlsym(libdl_h, "__loader_android_update_LD_LIBRARY_PATH");
    }
    if (!update_sym) {
        update_sym = dlsym(RTLD_DEFAULT, "__loader_android_update_LD_LIBRARY_PATH");
    }
    if (update_sym) {
        reinterpret_cast<update_ld_t>(update_sym)(bionic_ld_path.c_str());
        append_runtime_log("[GoLauncherEngine] Updated Android Bionic linker LD_LIBRARY_PATH.");
    } else {
        append_runtime_log("[GoLauncherEngine] Note: Bionic LD_LIBRARY_PATH symbol unavailable; relying on ordered RTLD_GLOBAL preload.");
    }

    // 1. Pre-register libpojavexec.so globally so OpenJDK & Android ART share this single instance
    dlopen((native_lib_dir + "/libpojavexec.so").c_str(), RTLD_NOW | RTLD_GLOBAL);

    // 2. Preload ARM64 OpenJDK core shared libraries FIRST (before LWJGL so JRE's libfreetype.so SONAME binds cleanly!)
    void* jli_handle = nullptr;
    for (const auto& cand : {jre_lib + "/libjli.so", jre_lib + "/jli/libjli.so"}) {
        if (access(cand.c_str(), R_OK) == 0) {
            jli_handle = dlopen(cand.c_str(), RTLD_NOW | RTLD_GLOBAL);
            if (jli_handle) {
                append_runtime_log("[GoLauncherEngine] Loaded libjli.so: " + cand);
                break;
            }
        }
    }

    const std::string jvm_path = jre_lib + "/server/libjvm.so";
    void* jvm_handle = dlopen(jvm_path.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!jvm_handle) {
        const char* err = dlerror();
        append_runtime_log(std::string("[GoLauncherEngine] ERROR: Failed to load libjvm.so at ") +
                           jvm_path + " (" + (err ? err : "missing") + ")");
        return -2;
    }
    append_runtime_log("[GoLauncherEngine] Loaded libjvm.so: " + jvm_path);

    const std::vector<const char*> ordered_jre_libs = {
        "libverify.so",
        "libjava.so",
        "libzip.so",
        "libjimage.so",
        "libnet.so",
        "libnio.so",
        "libawt.so",
        "libawt_headless.so",
        "libfreetype.so",
        "libfontmanager.so",
        "libmanagement.so",
        "libmanagement_ext.so",
        "libprefs.so",
        "libextnet.so",
        "libj2gss.so"
    };
    for (const char* name : ordered_jre_libs) {
        std::string p = jre_lib + "/" + name;
        if (access(p.c_str(), R_OK) == 0) {
            if (!dlopen(p.c_str(), RTLD_LAZY | RTLD_GLOBAL)) {
                const char* err = dlerror();
                append_runtime_log(std::string("[GoLauncherEngine] Warn dlopen ") + name + ": " +
                                   (err ? err : "unknown"));
            }
        }
    }

    // Load any remaining JRE .so files except desktop X11 or signal-hijacking libjsig
    std::vector<std::string> all_jre_sos;
    collect_so_files_recursive(jre_lib, all_jre_sos);
    for (const auto& so_path : all_jre_sos) {
        if (so_path.find("libjvm.so") != std::string::npos ||
            so_path.find("libjsig.so") != std::string::npos ||
            so_path.find("libawt_xawt.so") != std::string::npos ||
            so_path.find("libsplashscreen.so") != std::string::npos ||
            so_path.find("libjawt.so") != std::string::npos) {
            continue;
        }
        dlopen(so_path.c_str(), RTLD_LAZY | RTLD_GLOBAL);
    }

    // 3. Preload selected graphics renderer (MobileGlues or HolyGL4ES) & OpenAL-Soft / JNA
    if (!renderer_so.empty()) {
        void* gl_h = dlopen(renderer_so.c_str(), RTLD_NOW | RTLD_GLOBAL);
        if (gl_h) {
            append_runtime_log("[GoLauncherEngine] Loaded graphics renderer: " + renderer_so);
        } else {
            const char* err = dlerror();
            append_runtime_log(std::string("[GoLauncherEngine] Renderer dlopen note: ") +
                               (err ? err : "unknown"));
        }
    }
    for (const char* so_name : {"libopenal.so", "libjnidispatch.so"}) {
        std::string full = native_lib_dir + "/" + so_name;
        if (access(full.c_str(), R_OK) == 0) {
            dlopen(full.c_str(), RTLD_LAZY | RTLD_GLOBAL);
        }
    }
    // Preload LWJGL core .so libraries EXCEPT libfreetype.so (which LWJGL loads locally via -Dorg.lwjgl.freetype.libname)
    for (const char* lw_so : {"liblwjgl.so", "liblwjgl_opengl.so", "liblwjgl_stb.so",
                              "liblwjgl_tinyfd.so", "liblwjgl_nanovg.so", "liblwjgl_spng.so", "liblwjgl_vma.so"}) {
        std::string full = lwjgl_natives_dir + "/" + lw_so;
        if (access(full.c_str(), R_OK) == 0) {
            dlopen(full.c_str(), RTLD_LAZY | RTLD_GLOBAL);
        }
    }

    if (!jli_handle) {
        jli_handle = dlopen("libjli.so", RTLD_LAZY | RTLD_GLOBAL);
    }
    auto jli_launch = jli_handle
        ? reinterpret_cast<JLI_Launch_t>(dlsym(jli_handle, "JLI_Launch"))
        : nullptr;
    if (!jli_launch) {
        append_runtime_log("[GoLauncherEngine] ERROR: JLI_Launch symbol not found in libjli.so");
        return -3;
    }

    if (!game_dir.empty()) {
        chdir(game_dir.c_str());
    }

    // Build standard `java <jvm_opts...> <main_class> <game_args...>` argv for JLI_Launch
    std::vector<std::string> arg_strings;
    arg_strings.emplace_back("java");

    const jsize opt_count = env->GetArrayLength(jvm_opts_arr);
    for (jsize i = 0; i < opt_count; ++i) {
        auto jstr = static_cast<jstring>(env->GetObjectArrayElement(jvm_opts_arr, i));
        arg_strings.push_back(get_jstr(jstr));
        env->DeleteLocalRef(jstr);
    }

    arg_strings.push_back(main_class);

    const jsize game_argc = env->GetArrayLength(game_args_arr);
    for (jsize i = 0; i < game_argc; ++i) {
        auto jstr = static_cast<jstring>(env->GetObjectArrayElement(game_args_arr, i));
        arg_strings.push_back(get_jstr(jstr));
        env->DeleteLocalRef(jstr);
    }

    std::vector<char*> argv;
    argv.reserve(arg_strings.size() + 1);
    for (auto& s : arg_strings) {
        argv.push_back(const_cast<char*>(s.c_str()));
    }
    argv.push_back(nullptr);

    // Safe 64-bit Android Bionic signal preparation: NEVER touch reserved RT signals >= 32!
    struct sigaction ign_sa{};
    std::memset(&ign_sa, 0, sizeof(ign_sa));
    ign_sa.sa_handler = SIG_IGN;
    sigaction(SIGPIPE, &ign_sa, nullptr);
    sigaction(SIGSEGV, &ign_sa, nullptr);

    append_runtime_log("[GoLauncherEngine] Invoking JLI_Launch for " + main_class +
                       " (argc=" + std::to_string(arg_strings.size()) + ")...");

    const jint exit_code = jli_launch(
        static_cast<int>(arg_strings.size()),
        argv.data(),
        0, nullptr,
        0, nullptr,
        "1.8.0-internal",
        "1.8",
        "java",
        "openjdk",
        JNI_FALSE,
        JNI_TRUE,
        JNI_FALSE,
        0
    );

    append_runtime_log("[GoLauncherEngine] JLI_Launch exited with code " + std::to_string(exit_code));
    return exit_code;
}
