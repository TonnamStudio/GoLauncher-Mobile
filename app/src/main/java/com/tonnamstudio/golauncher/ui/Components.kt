package com.tonnamstudio.golauncher.ui

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.tonnamstudio.golauncher.R
import com.tonnamstudio.golauncher.core.*

val BUILTIN_ICON_PRESETS = listOf(
    "builtin:golauncher" to "GoLauncher",
    "builtin:grass" to "Grass",
    "builtin:crafting" to "Crafting",
    "builtin:diamond" to "Diamond",
    "builtin:modpack" to "Modpack",
    "⚡" to "FPS",
    "🔥" to "Fire",
    "⚔️" to "PvP",
    "🌍" to "World",
    "🏰" to "Castle"
)

val RENDERER_CHOICES = listOf(
    Triple("auto", "Smart Auto (Recommended)", "Automatically tunes renderer for your phone's Snapdragon / Mali / Xclipse GPU"),
    Triple("mobileglues", "MobileGlues (GLES 3.2 + MDI)", "Best for modern Minecraft 1.17–1.21+, Sodium 0.6+, and Iris Shaders"),
    Triple("turnip_zink", "Turnip + Zink (Vulkan 1.3)", "Direct Mesa Vulkan driver for flagship Qualcomm Snapdragon Adreno GPUs"),
    Triple("ltw", "LTW (Zero-Copy GLES 3)", "Stable low-overhead pipeline ideal for ARM Mali & Immortalis GPUs"),
    Triple("holy_gl4es", "HolyGL4ES (Legacy Fast-Path)", "Ultra-high FPS and low RAM for Minecraft 1.7.10 – 1.16.5")
)

@Composable
fun ProfileAvatarIcon(icon: String?, size: Dp = 48.dp) {
    val valStr = icon?.trim().orEmpty().ifEmpty { "builtin:grass" }
    val shape = RoundedCornerShape(14.dp)

    if (valStr == "builtin:golauncher") {
        Image(
            painter = painterResource(id = R.drawable.golauncher_logo),
            contentDescription = "GoLauncher",
            modifier = Modifier.size(size).clip(shape)
        )
        return
    }

    if (valStr.startsWith("http://") || valStr.startsWith("https://")) {
        AsyncImage(
            model = valStr,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(Color(0xFF0F172A))
                .border(1.dp, GoCardBorder, shape)
        )
        return
    }

    if (valStr.startsWith("data:image/")) {
        val bmp = remember(valStr) {
            runCatching {
                val base64Part = valStr.substringAfter("base64,", "")
                if (base64Part.isEmpty()) null
                else {
                    val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()
        }
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(shape)
                    .background(Color(0xFF0F172A))
                    .border(1.dp, GoCardBorder, shape)
            )
            return
        }
    }

    val glyph = when (valStr) {
        "builtin:grass" -> "🟩"
        "builtin:crafting" -> "🧰"
        "builtin:command" -> "🎛️"
        "builtin:diamond" -> "💎"
        "builtin:furnace" -> "🔥"
        "builtin:modpack" -> "📦"
        else -> valStr.take(2)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF152338), Color(0xFF0D1522))))
            .border(1.dp, GoCardBorder, shape)
    ) {
        Text(text = glyph, fontSize = (size.value * 0.44f).sp)
    }
}

@Composable
fun MetaPill(text: String, bg: Color = Color(0xFF172033), fg: Color = Color(0xFFCBD5E1)) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun SourceBadge(source: String) {
    val (bg, fg, label) = when (source.lowercase()) {
        "modrinth" -> Triple(Color(0x2610B981), Color(0xFF6EE7B7), "Modrinth")
        "curseforge" -> Triple(Color(0x26F97316), Color(0xFFFDBA74), "CurseForge")
        "github" -> Triple(Color(0x2694A3B8), Color(0xFFE2E8F0), "GitHub")
        else -> Triple(Color(0x2638BDF8), Color(0xFFBAE6FD), source.replaceFirstChar { it.uppercase() })
    }
    MetaPill(text = label, bg = bg, fg = fg)
}

@Composable
fun LiveDownloadBanner(progress: DownloadProgressEvent) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0E1826))
            .border(1.dp, Color(0x6610B981), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = progress.title,
                color = Color(0xFF6EE7B7),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${progress.percent.toInt()}%",
                color = Color.White,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        LinearProgressIndicator(
            progress = { (progress.percent / 100f).coerceIn(0.03f, 1f) },
            color = GoEmerald,
            trackColor = Color(0xFF1E293B),
            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = progress.stage,
                color = Color(0xFF94A3B8),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (progress.speedMbps > 0.05f) {
                Text(
                    text = String.format("%.1f MB/s", progress.speedMbps),
                    color = GoCyan,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MicrosoftOAuthDialog(
    authorizeUrl: String,
    onRedirectCaptured: (String) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = GoDarkBg,
            modifier = Modifier.fillMaxSize().safeDrawingPadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(GoSidebarBg)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Sign in with Microsoft",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val u = request?.url?.toString().orEmpty()
                                    if (u.contains("oauth20_desktop.srf") && u.contains("code=")) {
                                        onRedirectCaptured(u)
                                        return true
                                    }
                                    return false
                                }
                            }
                            loadUrl(authorizeUrl)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

// Full-Screen Scrollable Mobile Sheet for Creating an Installation (never overflows or hides buttons!)
@Composable
fun NewInstallationDialog(
    mcVersions: List<MinecraftVersionEntry>,
    defaultRamMb: Int,
    maxDeviceRamMb: Int,
    recommendedRenderer: String,
    onCreate: (
        name: String,
        gameVersion: String,
        loader: String,
        icon: String,
        memoryMb: Int,
        renderer: String,
        resScale: Int
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var gameVersion by remember {
        mutableStateOf(
            mcVersions.firstOrNull { it.id.startsWith("1.21") }?.id
                ?: mcVersions.firstOrNull()?.id
                ?: "1.21.4"
        )
    }
    var loader by remember { mutableStateOf("fabric") }
    var selectedIcon by remember { mutableStateOf("builtin:golauncher") }
    var memoryMb by remember { mutableIntStateOf(defaultRamMb) }
    var renderer by remember { mutableStateOf(recommendedRenderer) }
    var resScale by remember { mutableIntStateOf(85) }
    var showVersionPickerSheet by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(
            color = GoDarkBg,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .imePadding()
            ) {
                // Sticky Mobile Top Bar with Instant Create Action
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(GoSidebarBg)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel", tint = Color.White)
                        }
                        Text(
                            "New Installation",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 17.sp,
                            color = Color.White
                        )
                    }
                    Button(
                        onClick = {
                            onCreate(
                                name.ifBlank { "Minecraft $gameVersion (${loader.uppercase()})" },
                                gameVersion,
                                loader,
                                selectedIcon,
                                memoryMb,
                                renderer,
                                resScale
                            )
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Create", fontWeight = FontWeight.ExtraBold)
                    }
                }

                // Scrollable Mobile Form Body
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // 1. Icon Selector
                    Text("Icon", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCBD5E1))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(BUILTIN_ICON_PRESETS) { (id, _) ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .border(
                                        width = if (selectedIcon == id) 2.5.dp else 1.dp,
                                        color = if (selectedIcon == id) GoEmerald else GoCardBorder,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable { selectedIcon = id }
                                    .padding(3.dp)
                            ) {
                                ProfileAvatarIcon(id, size = 48.dp)
                            }
                        }
                    }

                    // 2. Name
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Installation Name") },
                        placeholder = { Text("Minecraft $gameVersion (${loader.uppercase()})") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // 3. Tappable Minecraft Version Selector Card
                    Text("Minecraft Version", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCBD5E1))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoEmerald.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                            .clickable { showVersionPickerSheet = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Selected Version", color = Color(0xFF94A3B8), fontSize = 11.sp)
                            Text("Minecraft $gameVersion", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Change", color = GoEmerald, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = GoEmerald)
                        }
                    }

                    // 4. Modloader Horizontal Scroll Chips (Big Touch Targets!)
                    Text("Modloader", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCBD5E1))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            listOf(
                                "fabric" to "Fabric (Best FPS)",
                                "vanilla" to "Vanilla",
                                "neoforge" to "NeoForge",
                                "forge" to "Forge",
                                "quilt" to "Quilt"
                            )
                        ) { (id, label) ->
                            val selected = loader == id
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) GoEmerald.copy(alpha = 0.2f) else GoCardBg,
                                modifier = Modifier
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) GoEmerald else GoCardBorder,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable { loader = id }
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) Color(0xFF6EE7B7) else Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                )
                            }
                        }
                    }

                    // 5. Renderer Cards (Clear 1-per-row descriptive touch cards!)
                    Text("Graphics Renderer", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCBD5E1))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RENDERER_CHOICES.forEach { (id, title, desc) ->
                            val selected = renderer == id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) Color(0x1F10B981) else GoCardBg)
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) GoEmerald else GoCardBorder,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable { renderer = id }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                RadioButton(selected = selected, onClick = { renderer = id })
                                Column(Modifier.weight(1f)) {
                                    Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text(desc, color = Color(0xFF94A3B8), fontSize = 11.sp)
                                }
                            }
                        }
                    }

                    // 6. RAM & Resolution Sliders
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Memory (RAM)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("$memoryMb MB", color = GoEmerald, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        }
                        Slider(
                            value = memoryMb.toFloat(),
                            onValueChange = { memoryMb = (it.toInt() / 256) * 256 },
                            valueRange = 1536f..maxDeviceRamMb.coerceAtLeast(4096).toFloat()
                        )

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Dynamic Resolution Scale", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("$resScale%", color = GoCyan, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        }
                        Slider(
                            value = resScale.toFloat(),
                            onValueChange = { resScale = (it.toInt() / 5) * 5 },
                            valueRange = 50f..100f
                        )
                    }

                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    if (showVersionPickerSheet) {
        SearchableVersionPickerDialog(
            versions = mcVersions,
            current = gameVersion,
            onSelect = {
                gameVersion = it
                showVersionPickerSheet = false
            },
            onDismiss = { showVersionPickerSheet = false }
        )
    }
}

@Composable
fun SearchableVersionPickerDialog(
    versions: List<MinecraftVersionEntry>,
    current: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val fallbackList = remember {
        listOf("1.21.4", "1.21.3", "1.21.1", "1.20.4", "1.20.1", "1.19.4", "1.18.2", "1.16.5", "1.12.2", "1.8.9")
            .map { MinecraftVersionEntry(it, "release", "") }
    }
    val source = versions.ifEmpty { fallbackList }
    val filtered = remember(source, query) {
        if (query.isBlank()) source else source.filter { it.id.contains(query, ignoreCase = true) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(color = GoDarkBg, modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(GoSidebarBg)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                    Text("Select Minecraft Version", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Type version (e.g. 1.21.4, 1.20.1, 1.12.2)...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(14.dp)
                )

                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.id }) { ver ->
                        val active = ver.id == current
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) Color(0x2610B981) else GoCardBg)
                                .border(1.dp, if (active) GoEmerald else GoCardBorder, RoundedCornerShape(12.dp))
                                .clickable { onSelect(ver.id) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Minecraft ${ver.id}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            if (active) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = GoEmerald)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModpackVersionPickerDialog(
    item: UnifiedSearchItem,
    versions: List<ModpackVersionEntry>,
    loading: Boolean,
    onInstallVersion: (ModpackVersionEntry, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var customName by remember { mutableStateOf(item.title) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(color = GoDarkBg, modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(GoSidebarBg)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                    Text(
                        item.title,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        label = { Text("Installation Name") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (loading) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = GoEmerald)
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(versions) { ver ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(GoCardBg)
                                        .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            ver.name.ifBlank { ver.versionNumber },
                                            color = Color.White,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            "MC ${ver.gameVersions.take(3).joinToString(", ")} • ${ver.loaders.joinToString("/").uppercase()} • ${ver.releaseType.uppercase()}",
                                            color = Color(0xFF94A3B8),
                                            fontSize = 12.sp
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            onInstallVersion(ver, customName)
                                            onDismiss()
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth().height(42.dp)
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Install This Version", fontWeight = FontWeight.ExtraBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MobileUpdateModal(
    info: MobileUpdateInfo,
    progress: DownloadProgressEvent?,
    isBusy: Boolean,
    onInstallUpdate: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = { if (!isBusy) onDismiss() }) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = GoCardBg,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .border(1.dp, Color(0x6610B981), RoundedCornerShape(20.dp))
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(
                        painter = painterResource(id = R.drawable.golauncher_logo),
                        contentDescription = "GoLauncher",
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                    )
                    Column {
                        Text("New Update Ready", color = GoEmerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(info.releaseTitle, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        Text(
                            "v${info.currentVersion} → v${info.latestVersion}",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Text(
                    text = info.releaseNotes,
                    color = Color(0xFFE2E8F0),
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0A0E17))
                        .padding(12.dp)
                )

                if (progress != null) {
                    LiveDownloadBanner(progress)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isBusy) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(0.38f)) {
                            Text("Later")
                        }
                    }
                    Button(
                        enabled = !isBusy && info.apkDownloadUrl != null,
                        onClick = onInstallUpdate,
                        modifier = Modifier.weight(0.62f)
                    ) {
                        Text(
                            if (isBusy) "Downloading..." else "Update Now",
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun GameCrashDiagnosticModal(
    crash: CrashReportAdvice?,
    logText: String,
    onCopied: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(color = GoDarkBg, modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            crash?.summary ?: "Game Exited Unexpectedly",
                            color = GoRose,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 17.sp
                        )
                        if (!crash?.suggestedAction.isNullOrBlank()) {
                            Text(
                                "Tip: ${crash?.suggestedAction}",
                                color = GoEmerald,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF06080D))
                        .border(1.dp, GoCardBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = logText,
                        color = Color(0xFFE2E8F0),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(logText))
                            onCopied()
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        Text("Copy Full Log", fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        Text("Close", fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }
    }
}
