package com.tonnamstudio.golauncher.game

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.tonnamstudio.golauncher.core.MobileLaunchSpec
import com.tonnamstudio.golauncher.engine.MobileRuntimeManager
import com.tonnamstudio.golauncher.engine.NativeGameBridge
import com.tonnamstudio.golauncher.ui.GoLauncherTheme
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs

// Standard GLFW Keycodes forwarded directly into libpojavexec's render-thread pump
object GlfwKeys {
    const val KEY_SPACE = 32
    const val KEY_1 = 49
    const val KEY_E = 69
    const val KEY_Q = 81
    const val KEY_S = 83
    const val KEY_T = 84
    const val KEY_W = 87
    const val KEY_A = 65
    const val KEY_D = 68
    const val KEY_ESCAPE = 256
    const val KEY_ENTER = 257
    const val KEY_TAB = 258
    const val KEY_BACKSPACE = 259
    const val KEY_F3 = 292
    const val KEY_F5 = 294
    const val KEY_LEFT_SHIFT = 340
    const val KEY_LEFT_CONTROL = 341
    const val MOUSE_LEFT = 0
    const val MOUSE_RIGHT = 1
}

private val gameSpecJsonParser = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

class MinecraftGameActivity : ComponentActivity(), SensorEventListener {

    private var sensorManager: SensorManager? = null
    private var gyroEnabled: Boolean = false
    private var cursorX: Float = 640f
    private var cursorY: Float = 360f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }

        // Immersive fullscreen + keep screen awake + eliminate window background overdraw + unlock 120Hz/144Hz refresh rate
        window.setBackgroundDrawable(null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        var maxRefreshRate = 120f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val bestMode = display?.supportedModes?.maxByOrNull { it.refreshRate }
                if (bestMode != null) {
                    maxRefreshRate = bestMode.refreshRate
                    window.attributes = window.attributes.apply {
                        preferredDisplayModeId = bestMode.modeId
                        preferredRefreshRate = bestMode.refreshRate
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).let { ctrl ->
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
            ctrl.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val specPath = intent.getStringExtra("LAUNCH_SPEC_PATH")
        val specRaw = when {
            !specPath.isNullOrBlank() && File(specPath).isFile -> File(specPath).readText()
            else -> intent.getStringExtra("LAUNCH_SPEC_JSON")
        }
        if (specRaw.isNullOrBlank()) {
            finish()
            return
        }

        val hudOpacity = intent.getIntExtra("HUD_OPACITY", 78).coerceIn(20, 100) / 100f
        val hudScale = intent.getIntExtra("HUD_SCALE", 100).coerceIn(70, 150) / 100f
        gyroEnabled = intent.getBooleanExtra("GYRO_ENABLED", false)
        val execDataDir = intent.getStringExtra("EXEC_DATA_DIR") ?: filesDir.absolutePath

        // Ensure bundled Android LWJGL3 + GLFW JARs exist on disk
        MobileRuntimeManager.unpackBundledComponents(this, execDataDir)
        NativeGameBridge.nativeSetAndroidDpi(resources.displayMetrics.densityDpi.toFloat())

        val spec = runCatching {
            gameSpecJsonParser.decodeFromString(MobileLaunchSpec.serializer(), specRaw)
        }.getOrElse {
            finish()
            return
        }

        if (gyroEnabled) {
            sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { gyro ->
                sensorManager?.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
            }
        }

        val logFile = File(spec.gameDir, "logs/golauncher_runtime.log").apply {
            parentFile?.mkdirs()
            writeText("[GoLauncherMobile] Preparing isolated ':game' process for ${spec.profileName} (MC ${spec.gameVersion}, Java ${spec.requiredJavaMajor}, LWJGL ${spec.lwjglVersion})...\n")
        }
        val sessionMarkerFile = File(execDataDir, "active_game_session.json")
        val dm = resources.displayMetrics
        val physW = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1280)
        val physH = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(720)
        val resFactor = spec.resolutionScale.coerceIn(50, 100) / 100f

        val jvmStartedFlag = AtomicBoolean(false)
        val jvmExitCodeState = mutableStateOf<Int?>(null)
        val showLogOverlayState = mutableStateOf(false)

        fun startJvmOnce() {
            if (!jvmStartedFlag.compareAndSet(false, true)) return
            thread(name = "GoLauncher-ARM64-JVM", isDaemon = false) {
                // NOTE: Do NOT restrict affinity before JLI_Launch (would trap all GC/JIT/ChunkBuilder threads!).
                // libpojavexec's pojavInit() activates Android ADPF + boosts ONLY Minecraft's Render Thread.
                for (pair in spec.rendererEnv) {
                    if (pair.size >= 2) {
                        NativeGameBridge.nativeSetEnvironment(pair[0], pair[1])
                    }
                }

                val lwjglNativesDir = MobileRuntimeManager.resolveLwjglNativesDir(
                    execDataDir = execDataDir,
                    lwjglVersion = spec.lwjglVersion
                )
                val resolvPath = File(execDataDir, "resolv.conf").absolutePath
                val scaledW = ((physW * spec.resolutionScale.coerceIn(50, 100)) / 100).coerceAtLeast(640)
                val scaledH = ((physH * spec.resolutionScale.coerceIn(50, 100)) / 100).coerceAtLeast(360)
                val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)

                val jreLibPaths = listOf(
                    "${spec.javaHomeDir}/lib/jli",
                    "${spec.javaHomeDir}/lib",
                    "${spec.javaHomeDir}/jre/lib/aarch64/jli",
                    "${spec.javaHomeDir}/jre/lib/aarch64",
                    lwjglNativesDir,
                    applicationInfo.nativeLibraryDir
                ).joinToString(":")

                NativeGameBridge.nativeSetEnvironment("JAVA_HOME", spec.javaHomeDir)
                NativeGameBridge.nativeSetEnvironment("HOME", spec.gameDir)
                NativeGameBridge.nativeSetEnvironment("TMPDIR", cacheDir.absolutePath)

                val rendererSo = MobileRuntimeManager.resolveRendererLibraryPath(
                    execDataDir = execDataDir,
                    nativeLibDir = applicationInfo.nativeLibraryDir,
                    backend = spec.rendererBackend
                )

                val fullJvmOpts = buildList {
                    addAll(spec.jvmArgs)
                    add("-XX:ActiveProcessorCount=$cpuCores")
                    add("-Djava.home=${spec.javaHomeDir}")
                    add("-Djava.io.tmpdir=${cacheDir.absolutePath}")
                    add("-Dio.netty.native.workdir=${cacheDir.absolutePath}")
                    add("-Dorg.lwjgl.system.SharedLibraryExtractPath=${cacheDir.absolutePath}")
                    add("-Dorg.lwjgl.librarypath=$lwjglNativesDir")
                    add("-Djna.tmpdir=${cacheDir.absolutePath}")
                    add("-Djna.boot.library.path=${applicationInfo.nativeLibraryDir}")
                    add("-Dorg.lwjgl.freetype.libname=$lwjglNativesDir/libfreetype.so")
                    add("-Dorg.lwjgl.spvc.libname=${applicationInfo.nativeLibraryDir}/libspirv-cross-c-shared.so")
                    add("-Dorg.lwjgl.shaderc.libname=${applicationInfo.nativeLibraryDir}/libshaderc.so")
                    add("-Dglfwstub.windowWidth=$scaledW")
                    add("-Dglfwstub.windowHeight=$scaledH")
                    add("-Dglfwstub.initEgl=false")
                    add("-Dext.net.resolvPath=$resolvPath")
                    add("-Duser.home=${spec.gameDir}")
                    add("-Duser.dir=${spec.gameDir}")
                    add("-Djava.library.path=$jreLibPaths")
                    add("-cp")
                    add(spec.classpath)
                }.toTypedArray()

                val rc = NativeGameBridge.nativeLaunchEmbeddedOpenJdk(
                    javaHome = spec.javaHomeDir,
                    nativeLibDir = applicationInfo.nativeLibraryDir,
                    lwjglNativesDir = lwjglNativesDir,
                    rendererSoPath = rendererSo,
                    gameDir = spec.gameDir,
                    mainClass = spec.mainClass,
                    jvmOptions = fullJvmOpts,
                    gameArgs = spec.gameArgs.toTypedArray(),
                    logFile = logFile.absolutePath
                )
                runOnUiThread {
                    jvmExitCodeState.value = rc
                    if (rc == 0) {
                        runCatching { sessionMarkerFile.delete() }
                    } else {
                        showLogOverlayState.value = true
                    }
                }
            }
        }

        // Zero-Skia-Overdraw Native Android FrameLayout -> Native SurfaceView (bottom) + Transparent Compose HUD (top)!
        val rootFrame = FrameLayout(this)

        val keyboardView = GameKeyboardInputView(this)
        rootFrame.addView(keyboardView, FrameLayout.LayoutParams(1, 1))

        val gameSurfaceView = SurfaceView(this).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                private fun applyHighRefreshRate(surface: Surface) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        runCatching {
                            surface.setFrameRate(
                                maxRefreshRate,
                                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                                Surface.CHANGE_FRAME_RATE_ALWAYS
                            )
                        }
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        runCatching {
                            surface.setFrameRate(
                                maxRefreshRate,
                                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                            )
                        }
                    }
                }

                override fun surfaceCreated(h: SurfaceHolder) {
                    applyHighRefreshRate(h.surface)
                    NativeGameBridge.nativeAttachSurface(
                        h.surface,
                        width.coerceAtLeast(1280),
                        height.coerceAtLeast(720),
                        spec.resolutionScale
                    )
                    startJvmOnce()
                }

                override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
                    applyHighRefreshRate(h.surface)
                    NativeGameBridge.nativeAttachSurface(
                        h.surface,
                        w.coerceAtLeast(320),
                        hgt.coerceAtLeast(240),
                        spec.resolutionScale
                    )
                    startJvmOnce()
                }

                override fun surfaceDestroyed(h: SurfaceHolder) {
                    NativeGameBridge.nativeAttachSurface(null, 0, 0, 100)
                }
            })

            // Pure Native Zero-Allocation Touch Listener (ZERO Compose pointerInput overhead on 120Hz/240Hz touch!)
            var activePointerId = MotionEvent.INVALID_POINTER_ID
            var lastX = 0f
            var lastY = 0f
            var totalMove = 0f
            var startedGrabbed = false

            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activePointerId = ev.getPointerId(0)
                        lastX = ev.x
                        lastY = ev.y
                        totalMove = 0f
                        startedGrabbed = NativeGameBridge.nativeIsCursorGrabbed()
                        if (!startedGrabbed) {
                            cursorX = ev.x * resFactor
                            cursorY = ev.y * resFactor
                            NativeGameBridge.nativePushPointer(cursorX, cursorY)
                            NativeGameBridge.nativePushMouseButton(GlfwKeys.MOUSE_LEFT, true)
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val idx = ev.findPointerIndex(activePointerId)
                        if (idx >= 0) {
                            val x = ev.getX(idx)
                            val y = ev.getY(idx)
                            val dx = x - lastX
                            val dy = y - lastY
                            lastX = x
                            lastY = y
                            totalMove += abs(dx) + abs(dy)
                            if (startedGrabbed) {
                                if (dx != 0f || dy != 0f) {
                                    cursorX += dx * 1.35f
                                    cursorY += dy * 1.35f
                                    NativeGameBridge.nativePushPointer(cursorX, cursorY)
                                }
                            } else {
                                cursorX = x * resFactor
                                cursorY = y * resFactor
                                NativeGameBridge.nativePushPointer(cursorX, cursorY)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (!startedGrabbed) {
                            NativeGameBridge.nativePushMouseButton(GlfwKeys.MOUSE_LEFT, false)
                        } else if (ev.actionMasked == MotionEvent.ACTION_UP && totalMove < 12f) {
                            NativeGameBridge.nativePushMouseButton(GlfwKeys.MOUSE_RIGHT, true)
                            NativeGameBridge.nativePushMouseButton(GlfwKeys.MOUSE_RIGHT, false)
                        }
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        true
                    }
                    else -> false
                }
            }
        }
        rootFrame.addView(
            gameSurfaceView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val hudOverlayView = ComposeView(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setContent {
                GoLauncherTheme {
                    GameHudOverlay(
                        spec = spec,
                        logFile = logFile,
                        hudOpacity = hudOpacity,
                        hudScale = hudScale,
                        jvmExitCode = jvmExitCodeState.value,
                        showLogOverlay = showLogOverlayState.value,
                        onSetShowLogOverlay = { showLogOverlayState.value = it },
                        onToggleKeyboard = {
                            keyboardView.post {
                                keyboardView.requestFocus()
                                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                imm?.showSoftInput(keyboardView, InputMethodManager.SHOW_IMPLICIT)
                            }
                        },
                        onPointerDelta = { dx, dy ->
                            cursorX += dx
                            cursorY += dy
                            NativeGameBridge.nativePushPointer(cursorX, cursorY)
                        },
                        onExitGame = {
                            runCatching { sessionMarkerFile.delete() }
                            finish()
                            Process.killProcess(Process.myPid())
                        }
                    )
                }
            }
        }
        rootFrame.addView(
            hudOverlayView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootFrame)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!gyroEnabled || event?.sensor?.type != Sensor.TYPE_GYROSCOPE) return
        val pitch = -event.values[0] * 14f
        val yaw = -event.values[1] * 14f
        if (abs(pitch) > 0.04f || abs(yaw) > 0.04f) {
            cursorX += yaw
            cursorY += pitch
            NativeGameBridge.nativePushPointer(cursorX, cursorY)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        mapAndroidKeyToGlfw(keyCode)?.let {
            NativeGameBridge.nativePushKey(it, true)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        mapAndroidKeyToGlfw(keyCode)?.let {
            NativeGameBridge.nativePushKey(it, false)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent?): Boolean {
        if (event != null && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                    NativeGameBridge.nativePushPointer(event.x, event.y)
                    return true
                }
                MotionEvent.ACTION_SCROLL -> {
                    val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    NativeGameBridge.nativePushScroll(0f, vScroll)
                    return true
                }
            }
        }
        return super.onGenericMotionEvent(event)
    }

    private fun mapAndroidKeyToGlfw(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_DPAD_UP -> GlfwKeys.KEY_W
        KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_DPAD_DOWN -> GlfwKeys.KEY_S
        KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_DPAD_LEFT -> GlfwKeys.KEY_A
        KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_DPAD_RIGHT -> GlfwKeys.KEY_D
        KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A -> GlfwKeys.KEY_SPACE
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> GlfwKeys.KEY_ENTER
        KeyEvent.KEYCODE_DEL -> GlfwKeys.KEY_BACKSPACE
        KeyEvent.KEYCODE_TAB -> GlfwKeys.KEY_TAB
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_BUTTON_B -> GlfwKeys.KEY_LEFT_SHIFT
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_BUTTON_THUMBL -> GlfwKeys.KEY_LEFT_CONTROL
        KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_BUTTON_Y -> GlfwKeys.KEY_E
        KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_BUTTON_X -> GlfwKeys.KEY_Q
        KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_START -> GlfwKeys.KEY_ESCAPE
        else -> null
    }

    override fun onDestroy() {
        sensorManager?.unregisterListener(this)
        NativeGameBridge.nativeAttachSurface(null, 0, 0, 100)
        super.onDestroy()
    }
}

@Composable
private fun GameHudOverlay(
    spec: MobileLaunchSpec,
    logFile: File,
    hudOpacity: Float,
    hudScale: Float,
    jvmExitCode: Int?,
    showLogOverlay: Boolean,
    onSetShowLogOverlay: (Boolean) -> Unit,
    onToggleKeyboard: () -> Unit,
    onPointerDelta: (Float, Float) -> Unit,
    onExitGame: () -> Unit
) {
    var hudVisible by remember { mutableStateOf(true) }
    var sneakLocked by remember { mutableStateOf(false) }
    var sprintLocked by remember { mutableStateOf(false) }
    var activeHotbarSlot by remember { mutableIntStateOf(0) }
    var logLines by remember { mutableStateOf(listOf<String>()) }

    // Only read log file when diagnostic overlay is actually open (zero background I/O during gameplay!)
    LaunchedEffect(showLogOverlay, jvmExitCode) {
        while (showLogOverlay || jvmExitCode != null) {
            if (logFile.exists()) {
                logLines = runCatching { logFile.readLines().takeLast(120) }.getOrDefault(emptyList())
            }
            if (jvmExitCode != null && !showLogOverlay) break
            delay(600)
        }
    }

    // Transparent Box — ZERO opaque background quad drawn on Skia RenderThread!
    Box(modifier = Modifier.fillMaxSize()) {
        // Top Performance Telemetry Pill Bar
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0xCC0A0D14))
                .border(1.dp, Color(0x5510B981), RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "${spec.profileName} • ${spec.rendererBackend.uppercase()} (${spec.resolutionScale}%)",
                color = Color(0xFF6EE7B7),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            TextButton(
                onClick = onToggleKeyboard,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.height(22.dp)
            ) {
                Text("KB", fontSize = 10.sp, color = Color(0xFF38BDF8), fontWeight = FontWeight.ExtraBold)
            }
            TextButton(
                onClick = { hudVisible = !hudVisible },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.height(22.dp)
            ) {
                Text(if (hudVisible) "Hide HUD" else "Show HUD", fontSize = 10.sp, color = Color.White)
            }
            TextButton(
                onClick = { onSetShowLogOverlay(!showLogOverlay) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.height(22.dp)
            ) {
                Text("Logs", fontSize = 10.sp, color = Color(0xFFFBBF24))
            }
            TextButton(
                onClick = onExitGame,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.height(22.dp)
            ) {
                Text("Exit", fontSize = 10.sp, color = Color(0xFFFB7185))
            }
        }

        // Low-Latency Customizable Touch Controls Overlay
        if (hudVisible) {
            Box(modifier = Modifier.fillMaxSize().alpha(hudOpacity)) {
                // Top-Left Quick Function Keys (ESC, F3, F5, Chat, Tab, Drop)
                Row(
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HudTapKey("ESC", hudScale) { tapKey(GlfwKeys.KEY_ESCAPE) }
                    HudTapKey("KB", hudScale) { onToggleKeyboard() }
                    HudTapKey("F3", hudScale) { tapKey(GlfwKeys.KEY_F3) }
                    HudTapKey("F5", hudScale) { tapKey(GlfwKeys.KEY_F5) }
                    HudTapKey("CHAT", hudScale) {
                        tapKey(GlfwKeys.KEY_T)
                        onToggleKeyboard()
                    }
                    HudTapKey("TAB", hudScale) { tapKey(GlfwKeys.KEY_TAB) }
                    HudTapKey("DROP", hudScale) { tapKey(GlfwKeys.KEY_Q) }
                }

                // Bottom-Left Movement D-Pad + Sneak/Sprint Toggle
                Column(
                    modifier = Modifier.align(Alignment.BottomStart).padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HudToggleKey("SPRINT", sprintLocked, hudScale) {
                            sprintLocked = !sprintLocked
                            NativeGameBridge.nativePushKey(GlfwKeys.KEY_LEFT_CONTROL, sprintLocked)
                        }
                        HudHoldKey("▲", hudScale, 54) { pressed ->
                            NativeGameBridge.nativePushKey(GlfwKeys.KEY_W, pressed)
                        }
                        HudTapKey("INV", hudScale) { tapKey(GlfwKeys.KEY_E) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HudHoldKey("◀", hudScale, 54) { pressed ->
                            NativeGameBridge.nativePushKey(GlfwKeys.KEY_A, pressed)
                        }
                        HudToggleKey("SNEAK", sneakLocked, hudScale) {
                            sneakLocked = !sneakLocked
                            NativeGameBridge.nativePushKey(GlfwKeys.KEY_LEFT_SHIFT, sneakLocked)
                        }
                        HudHoldKey("▶", hudScale, 54) { pressed ->
                            NativeGameBridge.nativePushKey(GlfwKeys.KEY_D, pressed)
                        }
                    }
                    HudHoldKey("▼", hudScale, 54) { pressed ->
                        NativeGameBridge.nativePushKey(GlfwKeys.KEY_S, pressed)
                    }
                }

                // Bottom-Center 9-Slot Quick Hotbar
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xAA0D111A))
                        .border(1.dp, Color(0x4494A3B8), RoundedCornerShape(10.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    for (slot in 0 until 9) {
                        val selected = activeHotbarSlot == slot
                        Button(
                            onClick = {
                                activeHotbarSlot = slot
                                tapKey(GlfwKeys.KEY_1 + slot)
                            },
                            contentPadding = PaddingValues(0.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selected) Color(0x5510B981) else Color(0x551E293B)
                            ),
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier.size((32 * hudScale).dp)
                        ) {
                            Text("${slot + 1}", fontSize = 11.sp, color = Color.White)
                        }
                    }
                }

                // Bottom-Right Action Cluster (Attack/Break LMB, Place/Use RMB, Jump)
                Column(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HudHoldMouseButton("ATK / MINE", GlfwKeys.MOUSE_LEFT, hudScale, onPointerDelta)
                        HudHoldMouseButton("USE / PLACE", GlfwKeys.MOUSE_RIGHT, hudScale, onPointerDelta)
                    }
                    HudHoldKey("JUMP", hudScale, 74) { pressed ->
                        NativeGameBridge.nativePushKey(GlfwKeys.KEY_SPACE, pressed)
                    }
                }
            }
        }

        // Slide-Over Live Runtime Console / Diagnostic Panel
        if (showLogOverlay) {
            Surface(
                color = Color(0xEE0B0F18),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.84f)
                    .fillMaxHeight(0.80f)
                    .border(1.dp, Color(0x6610B981), RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (jvmExitCode != null && jvmExitCode != 0)
                                "Runtime Diagnostic Console (Exit Code: $jvmExitCode)"
                            else
                                "Live ARM64 JVM & Renderer Console",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onSetShowLogOverlay(false) }) {
                                Text("Close Overlay", fontSize = 12.sp)
                            }
                            Button(
                                onClick = onExitGame,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE11D48))
                            ) {
                                Text("Return to Launcher", fontSize = 12.sp, color = Color.White)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF06080D))
                            .padding(10.dp)
                    ) {
                        items(logLines) { line ->
                            Text(
                                text = line,
                                color = if (line.contains("ERROR") || line.contains("Exception"))
                                    Color(0xFFFDA4AF)
                                else
                                    Color(0xFFCBD5E1),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun tapKey(glfwKey: Int) {
    NativeGameBridge.nativePushKey(glfwKey, true)
    NativeGameBridge.nativePushKey(glfwKey, false)
}

/**
 * Direct Android IME View using a stateless BaseInputConnection (TYPE_NULL / non-composing).
 * Prevents Samsung Keyboard & Gboard from re-sending composing buffer prefixes (e.g. "123" -> "112123").
 */
private class GameKeyboardInputView(context: Context) : View(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (!text.isNullOrEmpty()) {
                    var i = 0
                    while (i < text.length) {
                        val cp = Character.codePointAt(text, i)
                        if (cp == '\n'.code) {
                            tapKey(GlfwKeys.KEY_ENTER)
                        } else {
                            NativeGameBridge.nativePushChar(cp)
                        }
                        i += Character.charCount(cp)
                    }
                }
                return true
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                // Commit immediately without maintaining a composing buffer
                return commitText(text, newCursorPosition)
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                val count = beforeLength.coerceAtLeast(1)
                repeat(count) { tapKey(GlfwKeys.KEY_BACKSPACE) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DEL -> {
                            tapKey(GlfwKeys.KEY_BACKSPACE)
                            return true
                        }
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            tapKey(GlfwKeys.KEY_ENTER)
                            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                            imm?.hideSoftInputFromWindow(windowToken, 0)
                            return true
                        }
                        else -> {
                            val unicode = event.unicodeChar
                            if (unicode > 0) {
                                NativeGameBridge.nativePushChar(unicode)
                                return true
                            }
                        }
                    }
                }
                return super.sendKeyEvent(event)
            }

            override fun performEditorAction(editorAction: Int): Boolean {
                tapKey(GlfwKeys.KEY_ENTER)
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(windowToken, 0)
                return true
            }
        }
    }
}

@Composable
private fun HudTapKey(label: String, scale: Float, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xAA111827)),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .height((34 * scale).dp)
            .border(1.dp, Color(0x55475569), RoundedCornerShape(8.dp))
    ) {
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

@Composable
private fun HudToggleKey(label: String, active: Boolean, scale: Float, onToggle: () -> Unit) {
    Button(
        onClick = onToggle,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (active) Color(0xCC10B981) else Color(0xAA111827)
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .size((54 * scale).dp)
            .border(1.dp, if (active) Color(0xFF6EE7B7) else Color(0x55475569), RoundedCornerShape(10.dp))
    ) {
        Text(
            label,
            fontSize = 9.sp,
            fontWeight = FontWeight.ExtraBold,
            color = if (active) Color(0xFF04130E) else Color.White
        )
    }
}

@Composable
private fun HudHoldKey(label: String, scale: Float, baseSizeDp: Int, onHoldChange: (Boolean) -> Unit) {
    var held by remember { mutableStateOf(false) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size((baseSizeDp * scale).dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (held) Color(0xBB10B981) else Color(0xAA111827))
            .border(1.dp, if (held) Color(0xFF6EE7B7) else Color(0x55475569), RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val anyPressed = event.changes.any { it.pressed }
                        if (anyPressed != held) {
                            held = anyPressed
                            onHoldChange(anyPressed)
                        }
                    }
                }
            }
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
    }
}

@Composable
private fun HudHoldMouseButton(
    label: String,
    button: Int,
    scale: Float,
    onPointerDelta: (Float, Float) -> Unit
) {
    var held by remember { mutableStateOf(false) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width((78 * scale).dp)
            .height((52 * scale).dp)
            .clip(CircleShape)
            .background(if (held) Color(0xBB06B6D4) else Color(0xAA111827))
            .border(1.dp, if (held) Color(0xFF67E8F9) else Color(0x55475569), CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    held = true
                    NativeGameBridge.nativePushMouseButton(button, true)
                    try {
                        do {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                            if (change != null && change.pressed) {
                                val delta = change.positionChange()
                                if (NativeGameBridge.nativeIsCursorGrabbed() && (delta.x != 0f || delta.y != 0f)) {
                                    onPointerDelta(delta.x * 1.35f, delta.y * 1.35f)
                                }
                                change.consume()
                            }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        held = false
                        NativeGameBridge.nativePushMouseButton(button, false)
                    }
                }
            }
    ) {
        Text(label, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
    }
}
