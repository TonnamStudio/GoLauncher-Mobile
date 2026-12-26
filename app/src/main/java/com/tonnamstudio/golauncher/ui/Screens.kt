package com.tonnamstudio.golauncher.ui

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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tonnamstudio.golauncher.core.*
import kotlinx.coroutines.launch

// ============================================================================
// 1. INSTALLATIONS LIST WORKSPACE (CurseForge x Prism 2-Pane Right Workspace)
// ============================================================================
@Composable
fun InstallationsWorkspaceScreen(
    state: LauncherUiState,
    vm: LauncherViewModel,
    onOpenNewDialog: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val filtered = remember(state.profiles, search) {
        if (search.isBlank()) state.profiles
        else state.profiles.filter {
            it.name.contains(search, ignoreCase = true) ||
                it.gameVersion.contains(search, ignoreCase = true) ||
                it.loader.contains(search, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Installations", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                Text(
                    "GPU: ${state.detectedGpu} • Isolated ':game' Zero-UI-RAM Engine",
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.setSection(MobileNavSection.GOSYNC) }) {
                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("GoSync", fontSize = 12.sp)
                }
                Button(onClick = onOpenNewDialog) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("New Installation", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                }
            }
        }

        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search installations by name, version, or modloader...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (filtered.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(GoCardBg)
                    .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                    .padding(24.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("No Installations Yet", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Create a custom Vanilla / Fabric / Quilt / NeoForge / Forge installation, browse Modpacks, or sync from your PC via GoSync.",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = onOpenNewDialog) {
                            Text("+ New Installation", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(onClick = { vm.setSection(MobileNavSection.MODPACKS) }) {
                            Text("Browse Modpacks")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filtered, key = { it.id }) { prof ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                            .clickable { vm.openInstallation(prof.id) }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            ProfileAvatarIcon(prof.icon, size = 48.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    prof.name,
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "MC ${prof.gameVersion} • ${prof.loader.uppercase()} • ${prof.modCount} Mods • ${prof.rendererBackend.uppercase()} (${prof.resolutionScale}%)",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(onClick = { vm.moveInstallationOrder(prof.id, true) }) {
                                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up", tint = Color.Gray)
                            }
                            IconButton(onClick = { vm.moveInstallationOrder(prof.id, false) }) {
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down", tint = Color.Gray)
                            }
                            IconButton(onClick = { vm.duplicateInstallation(prof.id) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate", tint = Color.LightGray)
                            }
                            Button(
                                enabled = !state.isBusyTask,
                                onClick = { vm.launchInstallation(prof.id) }
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Play", fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// 2. INSTALLATION DETAIL WORKSPACE (Mods, +Add Content, Worlds, Renderer & JVM)
// ============================================================================
@Composable
fun InstallationDetailWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    val profile = state.profiles.find { it.id == state.openInstallationId } ?: run {
        vm.closeInstallation()
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Top Hero Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                IconButton(onClick = { vm.closeInstallation() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                ProfileAvatarIcon(profile.icon, size = 44.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        profile.name,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "MC ${profile.gameVersion} • ${profile.loader.uppercase()} • ${profile.memoryMb} MB RAM • GoSync rev #${profile.syncRevision}",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (profile.loader != "vanilla") {
                    OutlinedButton(
                        enabled = !state.isBusyTask,
                        onClick = { vm.runOneTapMobileFpsOptimizer(profile.id) }
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null, tint = GoAmber, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("1-Tap FPS Boost", fontSize = 11.sp, color = Color(0xFFFDE68A))
                    }
                }
                OutlinedButton(onClick = { vm.hostProfileOnLan(profile.id) }) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("LAN Sync", fontSize = 11.sp)
                }
                Button(
                    enabled = !state.isBusyTask,
                    onClick = { vm.launchInstallation(profile.id) }
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Play", fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        // Sub-Tab Selector
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(InstallationTab.entries) { tab ->
                FilterChip(
                    selected = state.installationTab == tab,
                    onClick = { vm.setInstallationTab(tab) },
                    label = { Text(tab.title, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                )
            }
        }

        // Sub-Tab Body
        when (state.installationTab) {
            InstallationTab.MODS -> InstalledContentListTab(
                items = state.installedItems.filter { it.contentType == "mod" },
                emptyHint = "No mods installed yet. Tap '+ Add Content' or '1-Tap FPS Boost' above!",
                onAddClick = { vm.setInstallationTab(InstallationTab.ADD_CONTENT, "mod") },
                onToggle = vm::toggleContent,
                onDelete = vm::deleteContent
            )

            InstallationTab.RESOURCE_PACKS -> InstalledContentListTab(
                items = state.installedItems.filter { it.contentType == "resourcepack" },
                emptyHint = "No resource packs installed yet.",
                onAddClick = { vm.setInstallationTab(InstallationTab.ADD_CONTENT, "resourcepack") },
                onToggle = vm::toggleContent,
                onDelete = vm::deleteContent
            )

            InstallationTab.SHADERS -> InstalledContentListTab(
                items = state.installedItems.filter { it.contentType == "shader" },
                emptyHint = "No shader packs installed yet (Tip: Use MobileGlues renderer + Iris for shaders on mobile!).",
                onAddClick = { vm.setInstallationTab(InstallationTab.ADD_CONTENT, "shader") },
                onToggle = vm::toggleContent,
                onDelete = vm::deleteContent
            )

            InstallationTab.ADD_CONTENT -> AddContentHubTab(state = state, vm = vm)

            InstallationTab.WORLDS -> WorldsAndServersTab(
                profileId = profile.id,
                worlds = state.worlds,
                servers = state.servers,
                vm = vm
            )

            InstallationTab.SCREENSHOTS -> {
                if (state.screenshots.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No screenshots captured in this installation yet.", color = Color.Gray)
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.screenshots) { shot ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(GoCardBg)
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                ProfileAvatarIcon(shot.dataUrl, size = 56.dp)
                                Column {
                                    Text(shot.fileName, color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("${shot.sizeKb} KB • ${shot.modifiedAt}", color = Color.Gray, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }

            InstallationTab.RENDERER_JVM -> RendererAndJvmSettingsTab(
                profile = profile,
                state = state,
                vm = vm
            )
        }
    }
}

@Composable
private fun InstalledContentListTab(
    items: List<InstalledContent>,
    emptyHint: String,
    onAddClick: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit
) {
    var filter by remember { mutableStateOf("") }
    val visible = remember(items, filter) {
        if (filter.isBlank()) items
        else items.filter {
            it.name.contains(filter, ignoreCase = true) || it.fileName.contains(filter, ignoreCase = true)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = { Text("Filter installed files (${items.size})...") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = onAddClick) {
                Text("+ Add More", fontWeight = FontWeight.Bold)
            }
        }

        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(emptyHint, color = Color(0xFF94A3B8), fontSize = 13.sp)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                items(visible, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Checkbox(
                                checked = item.enabled,
                                onCheckedChange = { onToggle(item.id, it) }
                            )
                            ProfileAvatarIcon(item.iconUrl ?: "builtin:modpack", size = 38.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.name,
                                    color = if (item.enabled) Color.White else Color.Gray,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${item.versionName} • ${item.modifiedAt ?: item.fileName}",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SourceBadge(item.source)
                            IconButton(onClick = { onDelete(item.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = GoRose)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddContentHubTab(state: LauncherUiState, vm: LauncherViewModel) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = state.addQuery,
                onValueChange = { vm.updateAddSearchFilter(query = it) },
                placeholder = { Text("Search Modrinth + CurseForge + GitHub (or owner/repo)...") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { vm.searchHubForInstallation() }) {
                Text("Search", fontWeight = FontWeight.Bold)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("mod" to "Mods", "resourcepack" to "Resource Packs", "shader" to "Shaders").forEach { (id, label) ->
                FilterChip(
                    selected = state.addContentType == id,
                    onClick = {
                        vm.updateAddSearchFilter(contentType = id)
                        vm.searchHubForInstallation()
                    },
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
            Spacer(Modifier.width(8.dp))
            listOf("all" to "All Sources", "modrinth" to "Modrinth", "curseforge" to "CurseForge").forEach { (id, label) ->
                FilterChip(
                    selected = state.addSourceFilter == id,
                    onClick = {
                        vm.updateAddSearchFilter(source = id)
                        vm.searchHubForInstallation()
                    },
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
        }

        if (state.addLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GoEmerald)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(state.addResults, key = { it.unifiedId }) { item ->
                    val busy = state.installingIds.contains(item.unifiedId)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            ProfileAvatarIcon(item.iconUrl ?: "builtin:modpack", size = 44.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        item.title,
                                        color = Color.White,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    item.sources.forEach { SourceBadge(it.source) }
                                }
                                Text(
                                    item.description,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            enabled = !busy,
                            onClick = { vm.installHubItemToOpenProfile(item) }
                        ) {
                            Text(if (busy) "Installing..." else "Install", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldsAndServersTab(
    profileId: String,
    worlds: List<WorldSaveEntry>,
    servers: List<SavedServerEntry>,
    vm: LauncherViewModel
) {
    var srvName by remember { mutableStateOf("") }
    var srvAddr by remember { mutableStateOf("") }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
        item {
            Text("Saved Multiplayer Servers (1-Tap Quick Join)", color = Color.White, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = srvName,
                    onValueChange = { srvName = it },
                    placeholder = { Text("Server Name") },
                    singleLine = true,
                    modifier = Modifier.weight(0.4f)
                )
                OutlinedTextField(
                    value = srvAddr,
                    onValueChange = { srvAddr = it },
                    placeholder = { Text("play.example.net") },
                    singleLine = true,
                    modifier = Modifier.weight(0.6f)
                )
                Button(onClick = {
                    if (srvAddr.isNotBlank()) {
                        vm.addServerToOpenProfile(srvName, srvAddr)
                        srvName = ""
                        srvAddr = ""
                    }
                }) {
                    Text("+ Add")
                }
            }
        }

        items(servers) { srv ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GoCardBg)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(srv.name, color = Color.White, fontWeight = FontWeight.Bold)
                    Text(srv.address, color = Color.Gray, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
                Button(onClick = {
                    vm.launchInstallation(profileId, QuickPlayTarget("server", srv.address))
                }) {
                    Text("Quick Join")
                }
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            Text("Singleplayer Worlds (${worlds.size})", color = Color.White, fontWeight = FontWeight.Bold)
        }

        items(worlds) { w ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GoCardBg)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatarIcon(w.iconDataUrl ?: "🌍", size = 40.dp)
                    Column {
                        Text(w.displayName, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("${w.folderName} • ${w.modifiedAt}", color = Color.Gray, fontSize = 11.sp)
                    }
                }
                Button(onClick = {
                    vm.launchInstallation(profileId, QuickPlayTarget("world", w.folderName))
                }) {
                    Text("Play World")
                }
            }
        }
    }
}

@Composable
private fun RendererAndJvmSettingsTab(
    profile: GameProfile,
    state: LauncherUiState,
    vm: LauncherViewModel
) {
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    var memoryMb by remember(profile.id) { mutableIntStateOf(profile.memoryMb) }
    var renderer by remember(profile.id) { mutableStateOf(profile.rendererBackend) }
    var resScale by remember(profile.id) { mutableIntStateOf(profile.resolutionScale) }
    var gcMode by remember(profile.id) { mutableStateOf(profile.gcMode) }
    var jvmArgs by remember(profile.id) { mutableStateOf(profile.jvmArgs.orEmpty()) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        state.gpuRecommendation?.let { rec ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0E1B24))
                    .border(1.dp, Color(0x5506B6D4), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    "Smart SoC Auto-Tuner (${rec.gpuVendor})",
                    color = GoCyan,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp
                )
                Text(rec.reason, color = Color(0xFFCBD5E1), fontSize = 11.sp)
                TextButton(onClick = {
                    renderer = rec.recommendedRenderer
                    resScale = rec.recommendedResolutionScale
                    gcMode = rec.recommendedGcMode
                    memoryMb = rec.recommendedMemoryMb
                }) {
                    Text("Apply Optimal GPU Profile (${rec.recommendedRenderer.uppercase()} • ${rec.recommendedResolutionScale}%)", color = GoEmerald)
                }
            }
        }

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Installation Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Text("Mobile Graphics Renderer Backend", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(
                listOf(
                    "auto" to "Smart Auto",
                    "mobileglues" to "MobileGlues (GLES 3.2 + MDI)",
                    "turnip_zink" to "Turnip + Zink (Adreno Vulkan)",
                    "ltw" to "LTW (Mali Zero-Copy)",
                    "holy_gl4es" to "HolyGL4ES (Legacy Fast-Path)"
                )
            ) { (id, label) ->
                FilterChip(
                    selected = renderer == id,
                    onClick = { renderer = id },
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
        }

        Text("ARM64 JVM Garbage Collector", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "auto" to "Auto (ZGC >= 4GB / Java 21+)",
                "zgc_gen" to "Generational ZGC (<1ms Pause)",
                "g1gc_mobile" to "Mobile Low-Pause G1GC"
            ).forEach { (id, label) ->
                FilterChip(
                    selected = gcMode == id,
                    onClick = { gcMode = id },
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
        }

        Text("Memory Allocation: $memoryMb MB (of ${state.deviceRamMb} MB)", color = Color.LightGray, fontSize = 12.sp)
        Slider(
            value = memoryMb.toFloat(),
            onValueChange = { memoryMb = (it.toInt() / 256) * 256 },
            valueRange = 1536f..state.deviceRamMb.coerceAtLeast(4096).toFloat()
        )

        Text("Hardware Dynamic Resolution Scale: $resScale%", color = Color.LightGray, fontSize = 12.sp)
        Slider(
            value = resScale.toFloat(),
            onValueChange = { resScale = (it.toInt() / 5) * 5 },
            valueRange = 50f..100f
        )

        OutlinedTextField(
            value = jvmArgs,
            onValueChange = { jvmArgs = it },
            label = { Text("Custom JVM Flags (Optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { vm.deleteInstallation(profile.id) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = GoRose)
            ) {
                Text("Delete Installation")
            }
            Button(onClick = {
                vm.updateInstallationSettings(
                    id = profile.id,
                    name = name,
                    gameVersion = profile.gameVersion,
                    loader = profile.loader,
                    memoryMb = memoryMb,
                    rendererBackend = renderer,
                    resolutionScale = resScale,
                    gcMode = gcMode,
                    jvmArgs = jvmArgs.ifBlank { null }
                )
            }) {
                Text("Save Performance Settings", fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

// ============================================================================
// 3. BROWSE MODPACKS WORKSPACE (With Version Selection Modal!)
// ============================================================================
@Composable
fun BrowseModpacksWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    val scope = rememberCoroutineScope()
    var versionTarget by remember { mutableStateOf<UnifiedSearchItem?>(null) }
    var versionList by remember { mutableStateOf<List<ModpackVersionEntry>>(emptyList()) }
    var versionLoading by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Browse Modpacks", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)

        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = state.modpackQuery,
                onValueChange = { vm.updateModpackFilter(query = it) },
                placeholder = { Text("Search Modrinth & CurseForge modpacks (e.g. Fabulously Optimized, Cobblemon)...") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { vm.searchModpacks() }) {
                Text("Search", fontWeight = FontWeight.Bold)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("all", "fabric", "quilt", "neoforge", "forge").forEach { ld ->
                FilterChip(
                    selected = state.modpackLoaderFilter == ld,
                    onClick = {
                        vm.updateModpackFilter(loader = ld)
                        vm.searchModpacks()
                    },
                    label = { Text(if (ld == "all") "All Loaders" else ld.uppercase(), fontSize = 11.sp) }
                )
            }
        }

        if (state.modpackLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GoEmerald)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                items(state.modpackResults, key = { it.unifiedId }) { item ->
                    val busy = state.installingIds.contains(item.unifiedId)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            ProfileAvatarIcon(item.iconUrl ?: "builtin:modpack", size = 50.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        item.title,
                                        color = Color.White,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    item.sources.forEach { SourceBadge(it.source) }
                                }
                                Text(
                                    item.description,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            enabled = !busy,
                            onClick = {
                                val chosen = item.sources.firstOrNull() ?: return@Button
                                versionTarget = item
                                versionLoading = true
                                scope.launch {
                                    versionList = vm.fetchModpackVersions(chosen.source, chosen.projectId)
                                    versionLoading = false
                                }
                            }
                        ) {
                            Text(if (busy) "Installing..." else "Select Version", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    versionTarget?.let { target ->
        ModpackVersionPickerDialog(
            item = target,
            versions = versionList,
            loading = versionLoading,
            onInstallVersion = { ver, customName ->
                vm.installModpackVersion(target, ver, customName)
            },
            onDismiss = { versionTarget = null }
        )
    }
}

// ============================================================================
// 4. GOSYNC CROSS-PLATFORM SYNC WORKSPACE (PC <-> Mobile & PC <-> PC Ready!)
// ============================================================================
@Composable
fun GoSyncWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    var peerHost by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("GoSync — Cross-Device Installation Sync", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
        Text(
            "Synchronize installations between GoLauncher PC and GoLauncher Mobile over local Wi-Fi (~15 KB metadata delta — downloads mods at full 64-thread CDN speed while keeping mobile RAM & Renderer settings safe!).",
            color = Color(0xFF94A3B8),
            fontSize = 12.sp
        )

        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        // Pull from PC or Peer Phone over Wi-Fi
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Pull Installation from PC or Another Device (LAN Wi-Fi)", color = Color.White, fontWeight = FontWeight.Bold)
            Text(
                "This device's Wi-Fi IP: ${state.localLanIp}:${state.settings.gosyncLanPort}",
                color = GoEmerald,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = peerHost,
                    onValueChange = { peerHost = it },
                    placeholder = { Text("Enter PC / Peer IP (e.g. 192.168.1.45 or 192.168.1.45:25588)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    enabled = !state.isBusyTask && peerHost.isNotBlank(),
                    onClick = { vm.pullProfileFromLanPeer(peerHost) }
                ) {
                    Text("Sync Now", fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        // Share / Export Local Installations
        Text("Share or Export Mobile Installations to PC", color = Color.White, fontWeight = FontWeight.Bold)
        state.profiles.forEach { prof ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GoCardBg)
                    .border(1.dp, GoCardBorder, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatarIcon(prof.icon, size = 40.dp)
                    Column {
                        Text(prof.name, color = Color.White, fontWeight = FontWeight.Bold)
                        Text(
                            "Sync UUID: ${prof.syncUuid.take(8)}... • Rev #${prof.syncRevision} • ${prof.modCount} Mods",
                            color = Color.Gray,
                            fontSize = 11.sp
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.exportGoSyncManifestFile(prof.id) }) {
                        Text("Export .gosync.json", fontSize = 11.sp)
                    }
                    Button(onClick = { vm.hostProfileOnLan(prof.id) }) {
                        Text("Host on Wi-Fi", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

// ============================================================================
// 5. CONSOLE & OPTIONS / RUNTIMES WORKSPACES
// ============================================================================
@Composable
fun ConsoleWorkspaceScreen(state: LauncherUiState) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Console & Smart Crash Analyzer", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF06080D))
                .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(state.consoleLines) { line ->
                Text(line, color = Color(0xFFCBD5E1), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
fun OptionsWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    var draft by remember(state.settings) { mutableStateOf(state.settings) }
    var offlineInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. About & 1-Click GitHub `.apk` Self-Updater
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GoCardBg)
                .border(1.dp, Color(0x5510B981), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatarIcon("builtin:golauncher", size = 46.dp)
                    Column {
                        Text("GoLauncher Mobile v${state.version}", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        Text("GitHub Auto-Update: TonnamStudio/GoLauncher-Mobile", color = Color(0xFF94A3B8), fontSize = 11.sp)
                    }
                }
                Button(
                    enabled = !state.checkingUpdate,
                    onClick = { vm.checkMobileUpdate(silent = false) }
                ) {
                    Text(if (state.checkingUpdate) "Checking..." else "Check for Updates", fontWeight = FontWeight.Bold)
                }
            }
        }

        // 2. Player Accounts (1-Click Microsoft Popup + Offline)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Player Accounts", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                Button(onClick = { vm.startMicrosoftSignIn() }) {
                    Text("+ Sign in with Microsoft", fontWeight = FontWeight.ExtraBold)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = offlineInput,
                    onValueChange = { offlineInput = it },
                    placeholder = { Text("Offline username (3-16 chars)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = {
                    if (offlineInput.isNotBlank()) {
                        vm.addOfflineAccount(offlineInput)
                        offlineInput = ""
                    }
                }) {
                    Text("Add Offline")
                }
            }

            state.accounts.forEach { acc ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (acc.isActive) Color(0x2210B981) else Color(0xFF0B0F18))
                        .border(
                            1.dp,
                            if (acc.isActive) GoEmerald else GoCardBorder,
                            RoundedCornerShape(10.dp)
                        )
                        .clickable { vm.switchAccount(acc.id) }
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            "${acc.username} (${acc.accountType.uppercase()})${if (acc.isActive) " • ACTIVE" else ""}",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text("UUID: ${acc.uuid}", color = Color.Gray, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    if (state.accounts.size > 1) {
                        IconButton(onClick = { vm.removeAccount(acc.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove", tint = GoRose)
                        }
                    }
                }
            }
        }

        // 3. Engine Performance & Touch HUD Controls (Beating Zalith Launcher!)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Performance Engine & Touch HUD", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Terminate Launcher UI Process on Game Boot", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text("Frees 300–450 MB of UI RAM while Minecraft runs in its isolated ':game' process", color = Color.Gray, fontSize = 11.sp)
                }
                Switch(
                    checked = draft.killLauncherOnBoot,
                    onCheckedChange = { draft = draft.copy(killLauncherOnBoot = it) }
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Pin Render & JVM Threads to ARM64 Performance/Prime Cores", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text("Prevents Android scheduler from migrating game threads onto slow LITTLE cores", color = Color.Gray, fontSize = 11.sp)
                }
                Switch(
                    checked = draft.pinPerformanceCores,
                    onCheckedChange = { draft = draft.copy(pinPerformanceCores = it) }
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Gyroscope Camera Aiming", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Switch(
                    checked = draft.gyroAimEnabled,
                    onCheckedChange = { draft = draft.copy(gyroAimEnabled = it) }
                )
            }

            Text("Touch HUD Scale (${draft.touchHudScale}%) & Opacity (${draft.touchHudOpacity}%)", color = Color.LightGray, fontSize = 12.sp)
            Slider(
                value = draft.touchHudScale.toFloat(),
                onValueChange = { draft = draft.copy(touchHudScale = it.toInt()) },
                valueRange = 70f..150f
            )
            Slider(
                value = draft.touchHudOpacity.toFloat(),
                onValueChange = { draft = draft.copy(touchHudOpacity = it.toInt()) },
                valueRange = 25f..100f
            )

            OutlinedTextField(
                value = draft.curseforgeApiKey,
                onValueChange = { draft = draft.copy(curseforgeApiKey = it) },
                label = { Text("CurseForge Core API Key (Optional — Modrinth & Microsoft work with zero keys)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = draft.gosyncDeviceName,
                onValueChange = { draft = draft.copy(gosyncDeviceName = it) },
                label = { Text("GoSync Device Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = { vm.saveSettings(draft) },
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("Save All Options", fontWeight = FontWeight.ExtraBold)
            }
        }

        // 4. ARM64 OpenJDK Runtime Statuses
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("ARM64 OpenJDK Runtimes (Java 8 / 17 / 21 / 25)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
            state.runtimeStatuses.forEach { rt ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0B0F18))
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(rt.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(rt.subtitle, color = Color.Gray, fontSize = 11.sp)
                    }
                    Text(
                        if (rt.installed) "Installed" else "Place in runtimes/arm64-v8a/jre-${rt.major}",
                        color = if (rt.installed) GoEmerald else GoAmber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
