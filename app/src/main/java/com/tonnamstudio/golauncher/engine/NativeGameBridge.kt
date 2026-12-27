package com.tonnamstudio.golauncher.engine

import android.content.Context
import android.view.Surface
import java.io.File

object NativeGameBridge {
    init {
        System.loadLibrary("pojavexec")
    }

    @JvmStatic
    external fun nativeProbeGpuRenderer(): String

    @JvmStatic
    external fun nativePinPerformanceCores(): Int

    @JvmStatic
    external fun nativeSetAndroidDpi(dpi: Float)

    @JvmStatic
    external fun nativeAttachSurface(
        surface: Surface?,
        physicalWidth: Int,
        physicalHeight: Int,
        resolutionScalePct: Int
    )

    @JvmStatic
    external fun nativePushPointer(x: Float, y: Float)

    @JvmStatic
    external fun nativePushMouseButton(button: Int, pressed: Boolean)

    @JvmStatic
    external fun nativePushKey(glfwKeycode: Int, pressed: Boolean, mods: Int = 0)

    @JvmStatic
    external fun nativePushChar(codepoint: Int)

    @JvmStatic
    external fun nativePushScroll(dx: Float, dy: Float)

    @JvmStatic
    external fun nativeIsCursorGrabbed(): Boolean

    @JvmStatic
    external fun nativeSetEnvironment(key: String, value: String): Int

    @JvmStatic
    external fun nativeLaunchEmbeddedOpenJdk(
        javaHome: String,
        nativeLibDir: String,
        rendererSoPath: String,
        gameDir: String,
        mainClass: String,
        jvmOptions: Array<String>,
        gameArgs: Array<String>,
        logFile: String
    ): Int
}

object MobileRuntimeManager {
    /**
     * Extracts bundled Android ARM64 LWJGL 3.3.3 + GLFW EGL Bridge JARs from APK assets
     * into executable internal storage (`filesDir/components/lwjgl3`) so OpenJDK can load them.
     */
    fun unpackBundledComponents(context: Context, execDataDir: String) {
        runCatching {
            val outDir = File(execDataDir, "components/lwjgl3").apply { mkdirs() }
            File(execDataDir, "MobileGlues").mkdirs()
            val assetList = context.assets.list("components/lwjgl3") ?: emptyArray()
            for (name in assetList) {
                if (!name.endsWith(".jar")) continue
                val dest = File(outDir, name)
                context.assets.open("components/lwjgl3/$name").use { input ->
                    val bytes = input.readBytes()
                    if (!dest.exists() || dest.length() != bytes.size.toLong()) {
                        dest.writeBytes(bytes)
                    }
                }
            }
        }
    }

    fun resolveRendererLibraryPath(execDataDir: String, nativeLibDir: String, backend: String): String {
        val extRenderers = File(execDataDir, "renderers/arm64-v8a")
        val soName = when (backend) {
            "turnip_zink" -> "libOSMesa_zink.so"
            "ltw" -> "libltw.so"
            "holy_gl4es" -> "libgl4es_114.so"
            else -> "libmobileglues.so"
        }
        val customPlugin = File(extRenderers, soName)
        if (customPlugin.isFile) return customPlugin.absolutePath
        val bundled = File(nativeLibDir, soName)
        if (bundled.isFile) return bundled.absolutePath
        val fallbackMg = File(nativeLibDir, "libmobileglues.so")
        return if (fallbackMg.isFile) fallbackMg.absolutePath else ""
    }
}
