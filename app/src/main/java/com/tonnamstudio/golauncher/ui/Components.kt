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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import coil.compose.AsyncImage
import com.tonnamstudio.golauncher.R
import com.tonnamstudio.golauncher.core.*

val BUILTIN_ICON_PRESETS = listOf(
    "builtin:golauncher" to "G",
    "builtin:grass" to "🟩",
    "builtin:crafting" to "🟫",
    "builtin:diamond" to "💎",
    "builtin:modpack" to "📦",
    "⚡" to "⚡",
    "🔥" to "🔥",
    "⚔️" to "⚔️",
    "🌍" to "🌍",
    "🏰" to "🏰"
)

@Composable
fun ProfileAvatarIcon(icon: String?, size: Dp = 44.dp) {
    val valStr = icon?.trim().orEmpty().ifEmpty { "builtin:grass" }
    val shape = RoundedCornerShape(12.dp)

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
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF132032), Color(0xFF0D1522))
                )
            )
            .border(1.dp, GoCardBorder, shape)
    ) {
        Text(text = glyph, fontSize = (size.value * 0.44f).sp)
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
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(label, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun LiveDownloadBanner(progress: DownloadProgressEvent) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0E1624))
            .border(1.dp, Color(0x5510B981), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = progress.title,
                color = Color(0xFF6EE7B7),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${progress.percent.toInt()}%",
                color = Color.White,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        LinearProgressIndicator(
            progress = { (progress.percent / 100f).coerceIn(0.03f, 1f) },
            color = GoEmerald,
            trackColor = Color(0xFF1E293B),
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = progress.stage,
                color = Color(0xFF94A3B8),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (progress.speedMbps > 0.05f) {
                Text(
                    text = String.format("%.1f MB/s", progress.speedMbps),
                    color = GoCyan,
                    fontSize = 10.sp,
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
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = GoCardBg,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .border(1.dp, GoCardBorder, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(GoSidebarBg)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Sign in with Microsoft",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.LightGray)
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
        mutableStateOf(mcVersions.firstOrNull()?.id ?: "1.21.4")
    }
    var loader by remember { mutableStateOf("fabric") }
    var selectedIcon by remember { mutableStateOf("builtin:golauncher") }
    var memoryMb by remember { mutableIntStateOf(defaultRamMb) }
    var renderer by remember { mutableStateOf(recommendedRenderer) }
    var resScale by remember { mutableIntStateOf(85) }
    var showVersionList by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = GoCardBg,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, GoCardBorder, RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Create New Installation", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, color = Color.White)

                // Icon Picker Row
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BUILTIN_ICON_PRESETS) { (id, _) ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .border(
                                    width = if (selectedIcon == id) 2.dp else 1.dp,
                                    color = if (selectedIcon == id) GoEmerald else GoCardBorder,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { selectedIcon = id }
                                .padding(2.dp)
                        ) {
                            ProfileAvatarIcon(id, size = 38.dp)
                        }
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Installation Name") },
                    placeholder = { Text("e.g. Mobile FPS 1.21.4") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Minecraft Version & Modloader
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { showVersionList = !showVersionList },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("MC: $gameVersion", fontSize = 12.sp)
                    }
                    listOf("vanilla", "fabric", "quilt", "neoforge", "forge").forEach { ld ->
                        val active = loader == ld
                        FilterChip(
                            selected = active,
                            onClick = { loader = ld },
                            label = { Text(ld.uppercase(), fontSize = 10.sp) }
                        )
                    }
                }

                if (showVersionList && mcVersions.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(mcVersions.take(25)) { ver ->
                            AssistChip(
                                onClick = {
                                    gameVersion = ver.id
                                    showVersionList = false
                                },
                                label = { Text(ver.id, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                // Renderer Selector
                Text("Graphics Renderer", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCBD5E1))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "auto" to "Smart Auto",
                        "mobileglues" to "MobileGlues",
                        "turnip_zink" to "Turnip+Zink",
                        "ltw" to "LTW",
                        "holy_gl4es" to "HolyGL4ES"
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = renderer == id,
                            onClick = { renderer = id },
                            label = { Text(label, fontSize = 10.sp) }
                        )
                    }
                }

                // RAM & Dynamic Resolution Sliders
                Text(
                    "RAM Allocation: $memoryMb MB • Dynamic Resolution: $resScale%",
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8)
                )
                Slider(
                    value = memoryMb.toFloat(),
                    onValueChange = { memoryMb = (it.toInt() / 256) * 256 },
                    valueRange = 1536f..maxDeviceRamMb.coerceAtLeast(4096).toFloat()
                )
                Slider(
                    value = resScale.toFloat(),
                    onValueChange = { resScale = (it.toInt() / 5) * 5 },
                    valueRange = 50f..100f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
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
                        }
                    ) {
                        Text("Create Installation", fontWeight = FontWeight.Bold)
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

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = GoCardBg,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.84f)
                .border(1.dp, GoCardBorder, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Select Version — ${item.title}",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.LightGray)
                    }
                }

                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = { Text("Installation Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = GoEmerald)
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(versions) { ver ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF0D131F))
                                    .border(1.dp, GoCardBorder, RoundedCornerShape(12.dp))
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        ver.name.ifBlank { ver.versionNumber },
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        "MC ${ver.gameVersions.take(3).joinToString(", ")} • ${ver.loaders.joinToString("/").uppercase()} • ${ver.releaseType.uppercase()}",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 11.sp
                                    )
                                }
                                Button(
                                    onClick = {
                                        onInstallVersion(ver, customName)
                                        onDismiss()
                                    }
                                ) {
                                    Text("Install", fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
            shape = RoundedCornerShape(18.dp),
            color = GoCardBg,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color(0x6610B981), RoundedCornerShape(18.dp))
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

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (!isBusy) {
                        TextButton(onClick = onDismiss) { Text("Later") }
                        Spacer(Modifier.width(8.dp))
                    }
                    Button(
                        enabled = !isBusy && info.apkDownloadUrl != null,
                        onClick = onInstallUpdate
                    ) {
                        Text(
                            if (isBusy) "Downloading APK..." else "Download & Install v${info.latestVersion}",
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }
}
