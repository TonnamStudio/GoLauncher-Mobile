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
        lwjglNativesDir: String,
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
     * Extracts bundled Android ARM64 LWJGL 3.3.3 & 3.4.1 JARs and isolated ARM64 `.so` natives
     * into executable internal storage (`filesDir/components/...`) and prepares `resolv.conf`.
     */
    fun unpackBundledComponents(context: Context, execDataDir: String) {
        runCatching {
            val mgDir = File(execDataDir, "MobileGlues").apply { mkdirs() }
            val mgCfg = File(mgDir, "config.json")
            val shouldWriteCfg = !mgCfg.exists() ||
                !runCatching { mgCfg.readText().contains("\"mgConfigVersion\": 2") }.getOrDefault(false)
            if (shouldWriteCfg) {
                mgCfg.writeText(
                    """
                    {
                      "mgConfigVersion": 2,
                      "enableANGLE": 0,
                      "ignoreError": 2,
                      "enableNoError": 1,
                      "enableExtComputeShader": 0,
                      "enableExtTimerQuery": 0,
                      "enableExtDirectStateAccess": 1,
                      "maxGlslCacheSize": 128,
                      "angleDepthClearFixMode": 0,
                      "bufferCoherentAsFlush": 1,
                      "customGLVersion": 46,
                      "fsr1Setting": 0,
                      "hideMGEnvLevel": 0
                    }
                    """.trimIndent()
                )
                mgCfg.setReadable(true, false)
            }
            val resolvFile = File(execDataDir, "resolv.conf")
            if (!resolvFile.exists()) {
                resolvFile.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
            }

            val subFolders = listOf(
                "components/lwjgl3",
                "components/lwjgl3-natives",
                "components/lwjgl34",
                "components/lwjgl34-natives"
            )
            for (folder in subFolders) {
                val outDir = File(execDataDir, folder).apply { mkdirs() }
                val assetList = context.assets.list(folder) ?: emptyArray()
                for (name in assetList) {
                    if (!name.endsWith(".jar") && !name.endsWith(".so")) continue
                    val dest = File(outDir, name)
                    context.assets.open("$folder/$name").use { input ->
                        val bytes = input.readBytes()
                        if (!dest.exists() || dest.length() != bytes.size.toLong()) {
                            dest.writeBytes(bytes)
                        }
                    }
                    if (name.endsWith(".so")) {
                        dest.setReadable(true, false)
                        dest.setExecutable(true, false)
                    }
                }
            }
        }
    }

    fun resolveLwjglNativesDir(execDataDir: String, lwjglVersion: String): String {
        val folder = if (lwjglVersion.startsWith("3.4")) {
            "components/lwjgl34-natives"
        } else {
            "components/lwjgl3-natives"
        }
        return File(execDataDir, folder).apply { mkdirs() }.absolutePath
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
