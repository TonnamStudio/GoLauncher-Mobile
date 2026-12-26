package com.tonnamstudio.golauncher.game

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.tonnamstudio.golauncher.core.MobileLaunchSpec
import com.tonnamstudio.golauncher.core.RustCoreBridge
import com.tonnamstudio.golauncher.engine.MobileRuntimeManager
import com.tonnamstudio.golauncher.engine.NativeGameBridge
import com.tonnamstudio.golauncher.ui.GoLauncherTheme
import kotlinx.coroutines.delay
import java.io.File
import kotlin.concurrent.thread

// Standard GLFW Keycodes forwarded directly into the lock-free C++ ring buffer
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
    const val KEY_TAB = 258
    const val KEY_F3 = 292
    const val KEY_F5 = 294
    const val KEY_LEFT_SHIFT = 340
    const val KEY_LEFT_CONTROL = 341
    const val MOUSE_LEFT = 0
    const val MOUSE_RIGHT = 1
}

class MinecraftGameActivity : ComponentActivity(), SensorEventListener {

    private var sensorManager: SensorManager? = null
    private var gyroEnabled: Boolean = false
    private var cursorX: Float = 640f
    private var cursorY: Float = 360f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Immersive fullscreen + keep screen awake + high refresh rate
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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

        val specJson = intent.getStringExtra("LAUNCH_SPEC_JSON") ?: run {
            finish()
            return
        }
        val hudOpacity = intent.getIntExtra("HUD_OPACITY", 78).coerceIn(20, 100) / 100f
        val hudScale = intent.getIntExtra("HUD_SCALE", 100).coerceIn(70, 150) / 100f
        gyroEnabled = intent.getBooleanExtra("GYRO_ENABLED", false)
        val execDataDir = intent.getStringExtra("EXEC_DATA_DIR") ?: filesDir.absolutePath

        val spec = runCatching {
            RustCoreBridge.json.decodeFromString(MobileLaunchSpec.serializer(), specJson)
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
            writeText("[GoLauncherMobile] Preparing isolated ':game' process for ${spec.profileName}...\n")
        }

        setContent {
            GoLauncherTheme {
                IsolatedGameScreen(
                    spec = spec,
                    execDataDir = execDataDir,
                    nativeLibDir = applicationInfo.nativeLibraryDir,
                    logFile = logFile,
                    hudOpacity = hudOpacity,
                    hudScale = hudScale,
                    onPointerDelta = { dx, dy ->
                        cursorX += dx
                        cursorY += dy
                        NativeGameBridge.nativePushPointer(cursorX, cursorY)
                    },
                    onExitGame = { finish() }
                )
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!gyroEnabled || event?.sensor?.type != Sensor.TYPE_GYROSCOPE) return
        // Smooth gyroscope camera delta
        val pitch = -event.values[0] * 14f
        val yaw = -event.values[1] * 14f
        if (kotlin.math.abs(pitch) > 0.04f || kotlin.math.abs(yaw) > 0.04f) {
            cursorX += yaw
            cursorY += pitch
            NativeGameBridge.nativePushPointer(cursorX, cursorY)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // Hardware Keyboard & Bluetooth Gamepad forwarding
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

    // Physical USB / Bluetooth Mouse support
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
private fun IsolatedGameScreen(
    spec: MobileLaunchSpec,
    execDataDir: String,
    nativeLibDir: String,
    logFile: File,
    hudOpacity: Float,
    hudScale: Float,
    onPointerDelta: (Float, Float) -> Unit,
    onExitGame: () -> Unit
) {
    var hudVisible by remember { mutableStateOf(true) }
    var showLogOverlay by remember { mutableStateOf(false) }
    var sneakLocked by remember { mutableStateOf(false) }
    var sprintLocked by remember { mutableStateOf(false) }
    var activeHotbarSlot by remember { mutableIntStateOf(0) }
    var pinnedCores by remember { mutableIntStateOf(0) }
    var jvmExitCode by remember { mutableStateOf<Int?>(null) }
    var logLines by remember { mutableStateOf(listOf<String>()) }
    var usedRamMb by remember { mutableLongStateOf(0L) }

    // Tail runtime log & memory stats cleanly
    LaunchedEffect(Unit) {
        while (true) {
            val rt = Runtime.getRuntime()
            usedRamMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
            if (logFile.exists()) {
                logLines = logFile.readLines().takeLast(80)
            }
            delay(500)
        }
    }

    // Boot isolated native JVM worker thread pinned to ARM64 Performance/Prime cores
    LaunchedEffect(spec.profileId) {
        thread(name = "GoLauncher-ARM64-JVM", isDaemon = false) {
            if (spec.pinPerformanceCores) {
                pinnedCores = NativeGameBridge.nativePinPerformanceCores()
            }
            for (pair in spec.rendererEnv) {
                if (pair.size >= 2) {
                    NativeGameBridge.nativeSetEnvironment(pair[0], pair[1])
                }
            }
            val jreLibPaths = listOf(
                "${spec.javaHomeDir}/lib",
                "${spec.javaHomeDir}/lib/server",
                "${spec.javaHomeDir}/lib/jli",
                "${spec.javaHomeDir}/jre/lib/aarch64",
                "${spec.javaHomeDir}/jre/lib/aarch64/server",
                "${spec.javaHomeDir}/jre/lib/aarch64/jli",
                nativeLibDir
            ).joinToString(":")

            NativeGameBridge.nativeSetEnvironment("JAVA_HOME", spec.javaHomeDir)
            NativeGameBridge.nativeSetEnvironment("LD_LIBRARY_PATH", jreLibPaths)
            NativeGameBridge.nativeSetEnvironment("HOME", spec.gameDir)

            val rendererSo = MobileRuntimeManager.resolveRendererLibraryPath(
                baseDataDir = execDataDir,
                nativeLibDir = nativeLibDir,
                backend = spec.rendererBackend
            )

            val fullJvmOpts = buildList {
                addAll(spec.jvmArgs)
                add("-Djava.home=${spec.javaHomeDir}")
                add("-Djava.class.path=${spec.classpath}")
                add("-Duser.dir=${spec.gameDir}")
                add("-Djava.library.path=$jreLibPaths")
            }.toTypedArray()

            val rc = NativeGameBridge.nativeLaunchEmbeddedOpenJdk(
                javaHome = spec.javaHomeDir,
                rendererSoPath = rendererSo,
                mainClass = spec.mainClass,
                jvmOptions = fullJvmOpts,
                gameArgs = spec.gameArgs.toTypedArray(),
                logFile = logFile.absolutePath
            )
            jvmExitCode = rc
            if (rc != 0) {
                showLogOverlay = true
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        // Zero-Copy EGL/Vulkan ANativeWindow SurfaceView with hardware Dynamic Resolution Scaling!
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) {
                            NativeGameBridge.nativeAttachSurface(
                                h.surface,
                                width.coerceAtLeast(1280),
                                height.coerceAtLeast(720),
                                spec.resolutionScale
                            )
                        }

                        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
                            NativeGameBridge.nativeAttachSurface(
                                h.surface,
                                w,
                                hgt,
                                spec.resolutionScale
                            )
                        }

                        override fun surfaceDestroyed(h: SurfaceHolder) {
                            NativeGameBridge.nativeAttachSurface(null, 0, 0, 100)
                        }
                    })
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onPointerDelta(dragAmount.x * 1.35f, dragAmount.y * 1.35f)
                    }
                }
        )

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
            if (pinnedCores > 0) {
                Text(
                    text = "PERF-CORES: $pinnedCores",
                    color = Color(0xFF38BDF8),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            TextButton(
                onClick = { hudVisible = !hudVisible },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.height(22.dp)
            ) {
                Text(if (hudVisible) "Hide HUD" else "Show HUD", fontSize = 10.sp, color = Color.White)
            }
            TextButton(
                onClick = { showLogOverlay = !showLogOverlay },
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
                // Top-Left Quick Function Keys (ESC, F3, F5, Chat, Tab)
                Row(
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HudTapKey("ESC", hudScale) { tapKey(GlfwKeys.KEY_ESCAPE) }
                    HudTapKey("F3", hudScale) { tapKey(GlfwKeys.KEY_F3) }
                    HudTapKey("F5", hudScale) { tapKey(GlfwKeys.KEY_F5) }
                    HudTapKey("CHAT", hudScale) { tapKey(GlfwKeys.KEY_T) }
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
                        HudHoldMouseButton("ATK / MINE", GlfwKeys.MOUSE_LEFT, hudScale)
                        HudHoldMouseButton("USE / PLACE", GlfwKeys.MOUSE_RIGHT, hudScale)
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
                    .fillMaxWidth(0.78f)
                    .fillMaxHeight(0.76f)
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
                            OutlinedButton(onClick = { showLogOverlay = false }) {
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
                                color = if (line.contains("ERROR")) Color(0xFFFDA4AF) else Color(0xFFCBD5E1),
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
private fun HudHoldMouseButton(label: String, button: Int, scale: Float) {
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
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val anyPressed = event.changes.any { it.pressed }
                        if (anyPressed != held) {
                            held = anyPressed
                            NativeGameBridge.nativePushMouseButton(button, anyPressed)
                        }
                    }
                }
            }
    ) {
        Text(label, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
    }
}
