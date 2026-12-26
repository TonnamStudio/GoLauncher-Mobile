package com.tonnamstudio.golauncher.engine

import android.view.Surface
import java.io.File

object NativeGameBridge {
    init {
        System.loadLibrary("golauncher_game_bridge")
    }

    @JvmStatic
    external fun nativeProbeGpuRenderer(): String

    @JvmStatic
    external fun nativePinPerformanceCores(): Int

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
    external fun nativePushScroll(dx: Float, dy: Float)

    @JvmStatic
    external fun nativeIsCursorGrabbed(): Boolean

    @JvmStatic
    external fun nativeSetEnvironment(key: String, value: String): Int

    @JvmStatic
    external fun nativeLaunchEmbeddedOpenJdk(
        javaHome: String,
        rendererSoPath: String,
        mainClass: String,
        jvmOptions: Array<String>,
        gameArgs: Array<String>,
        logFile: String
    ): Int
}

data class MobileRuntimeStatus(
    val major: Int,
    val label: String,
    val subtitle: String,
    val installed: Boolean,
    val installDir: String
)

object MobileRuntimeManager {
    private val RUNTIME_DESCRIPTIONS = listOf(
        Triple(8, "ARM64 OpenJDK 8", "Minecraft 1.7.10 – 1.16.5 (HolyGL4ES Fast-Path)"),
        Triple(17, "ARM64 OpenJDK 17", "Minecraft 1.17 – 1.20.4 (MobileGlues / G1GC)"),
        Triple(21, "ARM64 OpenJDK 21", "Minecraft 1.20.5 – 1.21.11 (Generational ZGC)"),
        Triple(25, "ARM64 OpenJDK 25", "Minecraft 26.x+ Latest (Generational ZGC)")
    )

    fun listStatuses(baseDataDir: String): List<MobileRuntimeStatus> {
        val rtRoot = File(baseDataDir, "runtimes/arm64-v8a")
        return RUNTIME_DESCRIPTIONS.map { (major, label, sub) ->
            val dir = File(rtRoot, "jre-$major")
            val hasJvm = File(dir, "lib/server/libjvm.so").exists() ||
                File(dir, "jre/lib/aarch64/server/libjvm.so").exists()
            MobileRuntimeStatus(
                major = major,
                label = label,
                subtitle = sub,
                installed = hasJvm,
                installDir = dir.absolutePath
            )
        }
    }

    fun resolveRendererLibraryPath(baseDataDir: String, nativeLibDir: String, backend: String): String {
        val extRenderers = File(baseDataDir, "renderers/arm64-v8a")
        val soName = when (backend) {
            "turnip_zink" -> "libOSMesa_zink.so"
            "ltw" -> "libltw.so"
            "holy_gl4es" -> "libgl4es_114.so"
            else -> "libmobileglues.so"
        }
        val customPlugin = File(extRenderers, soName)
        if (customPlugin.exists()) return customPlugin.absolutePath
        val bundled = File(nativeLibDir, soName)
        return if (bundled.exists()) bundled.absolutePath else ""
    }
}
