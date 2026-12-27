@file:OptIn(ExperimentalLayoutApi::class)

package com.tonnamstudio.golauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tonnamstudio.golauncher.core.*
import kotlinx.coroutines.launch

// ============================================================================
// 1. INSTALLATIONS SCREEN (Thumb-Friendly Touch Cards + Responsive 1/2 Columns)
// ============================================================================
@Composable
fun InstallationsWorkspaceScreen(
    state: LauncherUiState,
    vm: LauncherViewModel,
    onOpenNewDialog: () -> Unit
) {
    val focusManager = LocalFocusManager.current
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
        modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        // Clean Mobile Search Input
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search installations...", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (search.isNotEmpty()) {
                    IconButton(onClick = { search = "" }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            modifier = Modifier.fillMaxWidth()
        )

        if (filtered.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(18.dp))
                    .background(GoCardBg)
                    .border(1.dp, GoCardBorder, RoundedCornerShape(18.dp))
                    .padding(24.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ProfileAvatarIcon("builtin:golauncher", size = 60.dp)
                    Text(
                        "Create Your First Installation",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 17.sp
                    )
                    Text(
                        "Run Vanilla, Fabric, NeoForge, Forge, or Quilt with MobileGlues & Generational ZGC — or install a Modpack in one tap.",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp
                    )
                    Button(
                        onClick = onOpenNewDialog,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Create New Installation", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.setSection(MobileNavSection.MODPACKS) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) {
                        Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Browse Modpacks", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 310.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 84.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filtered, key = { it.id }) { prof ->
                    MobileInstallationCard(
                        prof = prof,
                        isBusy = state.isBusyTask,
                        onOpenDetail = { vm.openInstallation(prof.id) },
                        onPlay = { vm.launchInstallation(prof.id) },
                        onMoveUp = { vm.moveInstallationOrder(prof.id, true) },
                        onMoveDown = { vm.moveInstallationOrder(prof.id, false) },
                        onDuplicate = { vm.duplicateInstallation(prof.id) },
                        onHostLan = { vm.hostProfileOnLan(prof.id) },
                        onDelete = { vm.deleteInstallation(prof.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun MobileInstallationCard(
    prof: GameProfile,
    isBusy: Boolean,
    onOpenDetail: () -> Unit,
    onPlay: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDuplicate: () -> Unit,
    onHostLan: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(GoCardBg)
            .border(1.dp, GoCardBorder, RoundedCornerShape(18.dp))
            .clickable { onOpenDetail() }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Top Row: Avatar + Title/Wrapped Pills + Overflow `⋮` Menu
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ProfileAvatarIcon(prof.icon, size = 54.dp)

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = prof.name,
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MetaPill("MC ${prof.gameVersion}", Color(0xFF17253B), Color(0xFF93C5FD))
                    MetaPill(prof.loader.uppercase(), Color(0x2610B981), Color(0xFF6EE7B7))
                    MetaPill("${prof.modCount} Mods")
                    MetaPill("${prof.rendererBackend.uppercase()} ${prof.resolutionScale}%")
                }
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More Options", tint = Color(0xFF94A3B8))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Move Up") },
                        leadingIcon = { Icon(Icons.Default.KeyboardArrowUp, contentDescription = null) },
                        onClick = { menuExpanded = false; onMoveUp() }
                    )
                    DropdownMenuItem(
                        text = { Text("Move Down") },
                        leadingIcon = { Icon(Icons.Default.KeyboardArrowDown, contentDescription = null) },
                        onClick = { menuExpanded = false; onMoveDown() }
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate Installation") },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                        onClick = { menuExpanded = false; onDuplicate() }
                    )
                    DropdownMenuItem(
                        text = { Text("Share on Wi-Fi (GoSync)") },
                        leadingIcon = { Icon(Icons.Default.WifiTethering, contentDescription = null) },
                        onClick = { menuExpanded = false; onHostLan() }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete Installation", color = GoRose) },
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = GoRose) },
                        onClick = { menuExpanded = false; onDelete() }
                    )
                }
            }
        }

        // Bottom Row: Two Big Thumb-Friendly Buttons (`Mods & Settings` | `▶ Play`)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onOpenDetail,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(0.45f).height(44.dp)
            ) {
                Icon(Icons.Default.Extension, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Manage", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }

            Button(
                enabled = !isBusy,
                onClick = onPlay,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(0.55f).height(44.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Play", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
            }
        }
    }
}

// ============================================================================
// 2. INSTALLATION DETAIL SCREEN (Clean Mobile Sub-Page + Scrollable Tabs)
// ============================================================================
@Composable
fun InstallationDetailWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    val profile = state.profiles.find { it.id == state.openInstallationId } ?: run {
        vm.closeInstallation()
        return
    }
    var detailMenuOpen by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Compact Mobile Detail Header + Big Play Button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(GoSidebarBg)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(onClick = { vm.closeInstallation() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            ProfileAvatarIcon(profile.icon, size = 40.dp)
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
                    "MC ${profile.gameVersion} • ${profile.loader.uppercase()} • ${profile.memoryMb} MB",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }

            Button(
                enabled = !state.isBusyTask,
                onClick = { vm.launchInstallation(profile.id) },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Play", fontWeight = FontWeight.ExtraBold)
            }

            Box {
                IconButton(onClick = { detailMenuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Actions", tint = Color.LightGray)
                }
                DropdownMenu(
                    expanded = detailMenuOpen,
                    onDismissRequest = { detailMenuOpen = false }
                ) {
                    if (profile.loader != "vanilla") {
                        DropdownMenuItem(
                            text = { Text("⚡ 1-Tap Mobile FPS Boost") },
                            onClick = {
                                detailMenuOpen = false
                                vm.runOneTapMobileFpsOptimizer(profile.id)
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Share on Wi-Fi (GoSync)") },
                        onClick = {
                            detailMenuOpen = false
                            vm.hostProfileOnLan(profile.id)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate Installation") },
                        onClick = {
                            detailMenuOpen = false
                            vm.duplicateInstallation(profile.id)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete Installation", color = GoRose) },
                        onClick = {
                            detailMenuOpen = false
                            vm.deleteInstallation(profile.id)
                        }
                    )
                }
            }
        }

        // Scrollable Material3 Tab Bar (Swipeable & Never Crushed!)
        val tabIndex = InstallationTab.entries.indexOf(state.installationTab).coerceAtLeast(0)
        ScrollableTabRow(
            selectedTabIndex = tabIndex,
            containerColor = GoSidebarBg,
            contentColor = GoEmerald,
            edgePadding = 12.dp
        ) {
            InstallationTab.entries.forEach { tab ->
                val selected = state.installationTab == tab
                Tab(
                    selected = selected,
                    onClick = { vm.setInstallationTab(tab) },
                    text = {
                        Text(
                            text = tab.title,
                            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
                            fontSize = 13.sp,
                            color = if (selected) GoEmerald else Color(0xFF94A3B8)
                        )
                    }
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.activeProgress != null) {
                LiveDownloadBanner(state.activeProgress)
            }

            // 1-Tap FPS Optimizer Quick Strip inside Mods tab for Modded Loaders
            if (state.installationTab == InstallationTab.MODS && profile.loader != "vanilla") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x1AF59E0B))
                        .border(1.dp, Color(0x4DF59E0B), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("⚡ Mobile FPS Optimizer", color = Color(0xFFFDE68A), fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        Text("Auto-install Sodium, Lithium, FerriteCore & EntityCulling", color = Color(0xFFCBD5E1), fontSize = 11.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = !state.isBusyTask,
                        onClick = { vm.runOneTapMobileFpsOptimizer(profile.id) },
                        colors = ButtonDefaults.buttonColors(containerColor = GoAmber, contentColor = Color(0xFF1A1100)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Boost", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                    }
                }
            }

            when (state.installationTab) {
                InstallationTab.MODS -> InstalledContentListTab(
                    items = state.installedItems.filter { it.contentType == "mod" },
                    emptyHint = "No mods installed yet.",
                    addButtonLabel = "+ Add Mods",
                    onAddClick = { vm.setInstallationTab(InstallationTab.ADD_CONTENT, "mod") },
                    onToggle = vm::toggleContent,
                    onDelete = vm::deleteContent
                )

                InstallationTab.RESOURCE_PACKS -> InstalledContentListTab(
                    items = state.installedItems.filter { it.contentType == "resourcepack" },
                    emptyHint = "No resource packs installed yet.",
                    addButtonLabel = "+ Add Resource Packs",
                    onAddClick = { vm.setInstallationTab(InstallationTab.ADD_CONTENT, "resourcepack") },
                    onToggle = vm::toggleContent,
                    onDelete = vm::deleteContent
                )

                InstallationTab.SHADERS -> InstalledContentListTab(
                    items = state.installedItems.filter { it.contentType == "shader" },
                    emptyHint = "No shaders installed yet (use MobileGlues + Iris for shaders).",
                    addButtonLabel = "+ Add Shaders",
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
                            Text("No screenshots captured yet.", color = Color.Gray)
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(state.screenshots) { shot ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(GoCardBg)
                                        .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                                        .padding(12.dp),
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
}

@Composable
private fun InstalledContentListTab(
    items: List<InstalledContent>,
    emptyHint: String,
    addButtonLabel: String,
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

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = { Text("Filter (${items.size})...", fontSize = 13.sp) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = onAddClick,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.height(52.dp)
            ) {
                Text(addButtonLabel, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
            }
        }

        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(emptyHint, color = Color(0xFF94A3B8), fontSize = 14.sp)
                    Button(onClick = onAddClick, shape = RoundedCornerShape(12.dp)) {
                        Text(addButtonLabel, fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visible, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ProfileAvatarIcon(item.iconUrl ?: "builtin:modpack", size = 44.dp)

                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                item.name,
                                color = if (item.enabled) Color.White else Color.Gray,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                SourceBadge(item.source)
                                Text(
                                    item.versionName,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Switch(
                            checked = item.enabled,
                            onCheckedChange = { onToggle(item.id, it) }
                        )

                        IconButton(onClick = { onDelete(item.id) }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = GoRose)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddContentHubTab(state: LauncherUiState, vm: LauncherViewModel) {
    val focusManager = LocalFocusManager.current

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = state.addQuery,
            onValueChange = { vm.updateAddSearchFilter(query = it) },
            placeholder = { Text("Search Modrinth, CurseForge, or GitHub...", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                IconButton(onClick = {
                    focusManager.clearFocus()
                    vm.searchHubForInstallation()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Search", tint = GoEmerald)
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focusManager.clearFocus()
                vm.searchHubForInstallation()
            }),
            modifier = Modifier.fillMaxWidth()
        )

        // Scrollable Filter Row (NEVER squashes on Portrait phones!)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("mod" to "Mods", "resourcepack" to "Resource Packs", "shader" to "Shaders")) { (id, label) ->
                FilterChip(
                    selected = state.addContentType == id,
                    onClick = {
                        vm.updateAddSearchFilter(contentType = id)
                        vm.searchHubForInstallation()
                    },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
            items(listOf("all" to "All Sources", "modrinth" to "Modrinth", "curseforge" to "CurseForge")) { (id, label) ->
                FilterChip(
                    selected = state.addSourceFilter == id,
                    onClick = {
                        vm.updateAddSearchFilter(source = id)
                        vm.searchHubForInstallation()
                    },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

        if (state.addLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GoEmerald)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(state.addResults, key = { it.unifiedId }) { item ->
                    val busy = state.installingIds.contains(item.unifiedId)
                    val alreadyInstalled = state.installedItems.any { inst ->
                        item.sources.any { s -> s.projectId == inst.sourceProjectId }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            ProfileAvatarIcon(item.iconUrl ?: "builtin:modpack", size = 48.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    item.title,
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    item.sources.forEach { SourceBadge(it.source) }
                                    MetaPill("by ${item.author}")
                                }
                                Text(
                                    item.description,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Button(
                            enabled = !busy && !alreadyInstalled,
                            onClick = { vm.installHubItemToOpenProfile(item) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(42.dp)
                        ) {
                            Text(
                                when {
                                    alreadyInstalled -> "Installed ✓"
                                    busy -> "Installing..."
                                    else -> "Install"
                                },
                                fontWeight = FontWeight.ExtraBold
                            )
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

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(GoCardBg)
                    .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Add Multiplayer Server", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                OutlinedTextField(
                    value = srvName,
                    onValueChange = { srvName = it },
                    placeholder = { Text("Server Name (Optional)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = srvAddr,
                    onValueChange = { srvAddr = it },
                    placeholder = { Text("Server Address (e.g. mc.hypixel.net)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    enabled = srvAddr.isNotBlank(),
                    onClick = {
                        vm.addServerToOpenProfile(srvName, srvAddr)
                        srvName = ""
                        srvAddr = ""
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                ) {
                    Text("+ Save Server", fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        items(servers) { srv ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(GoCardBg)
                    .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(srv.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(srv.address, color = Color.Gray, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                Button(
                    onClick = { vm.launchInstallation(profileId, QuickPlayTarget("server", srv.address)) },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Join", fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        if (worlds.isNotEmpty()) {
            item {
                Text("Singleplayer Worlds (${worlds.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
            items(worlds) { w ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GoCardBg)
                        .border(1.dp, GoCardBorder, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        ProfileAvatarIcon(w.iconDataUrl ?: "🌍", size = 44.dp)
                        Column(Modifier.weight(1f)) {
                            Text(w.displayName, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(w.modifiedAt, color = Color.Gray, fontSize = 11.sp)
                        }
                    }
                    Button(
                        onClick = { vm.launchInstallation(profileId, QuickPlayTarget("world", w.folderName)) },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Play", fontWeight = FontWeight.ExtraBold)
                    }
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
    val reqJavaMajor = remember(profile.gameVersion) { requiredJavaMajorForMc(profile.gameVersion) }
    val matchingJavaRt = state.javaRuntimes.find { it.major == reqJavaMajor }
    val isInstallingReqJava = state.installingJavaMajor == reqJavaMajor

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Required ARM64 OpenJDK Runtime Card for this Installation
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GoCardBg)
                .border(
                    1.dp,
                    if (matchingJavaRt?.installed == true) Color(0x6610B981) else Color(0x66F59E0B),
                    RoundedCornerShape(14.dp)
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Required Runtime: ARM64 OpenJDK $reqJavaMajor",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 14.sp
                    )
                    Text(
                        if (matchingJavaRt?.installed == true)
                            "Installed in internal executable storage • Ready to launch"
                        else
                            "Auto-downloads when you tap Play, or install right now (~${matchingJavaRt?.archiveSizeMb ?: 28} MB)",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
                MetaPill(
                    if (matchingJavaRt?.installed == true) "Installed ✓" else "Missing",
                    if (matchingJavaRt?.installed == true) Color(0x2610B981) else Color(0x26F59E0B),
                    if (matchingJavaRt?.installed == true) GoEmerald else GoAmber
                )
            }
            if (matchingJavaRt?.installed != true) {
                Button(
                    enabled = state.installingJavaMajor == null && !state.isBusyTask,
                    onClick = { vm.installJavaRuntime(reqJavaMajor) },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (isInstallingReqJava) "Installing OpenJDK $reqJavaMajor..." else "Install OpenJDK $reqJavaMajor Now",
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }
        state.gpuRecommendation?.let { rec ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0E1B24))
                    .border(1.dp, Color(0x5506B6D4), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Smart SoC GPU Auto-Tuner (${rec.gpuVendor})",
                    color = GoCyan,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 14.sp
                )
                Text(rec.reason, color = Color(0xFFCBD5E1), fontSize = 12.sp)
                Button(
                    onClick = {
                        renderer = rec.recommendedRenderer
                        resScale = rec.recommendedResolutionScale
                        gcMode = rec.recommendedGcMode
                        memoryMb = rec.recommendedMemoryMb
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Apply Recommended (${rec.recommendedRenderer.uppercase()} • ${rec.recommendedResolutionScale}%)", fontWeight = FontWeight.Bold)
                }
            }
        }

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Installation Name") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Text("Graphics Renderer", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        RENDERER_CHOICES.forEach { (id, title, desc) ->
            val selected = renderer == id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) Color(0x1F10B981) else GoCardBg)
                    .border(1.dp, if (selected) GoEmerald else GoCardBorder, RoundedCornerShape(12.dp))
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

        Text("ARM64 Garbage Collector", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(
                listOf(
                    "auto" to "Smart Auto",
                    "zgc_gen" to "Ultra-Low-Pause G1GC (25ms)",
                    "g1gc_mobile" to "Balanced Mobile G1GC"
                )
            ) { (id, label) ->
                FilterChip(
                    selected = gcMode == id,
                    onClick = { gcMode = id },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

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
                Text("RAM Allocation", color = Color.White, fontWeight = FontWeight.Bold)
                Text("$memoryMb MB / ${state.deviceRamMb} MB", color = GoEmerald, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = memoryMb.toFloat(),
                onValueChange = { memoryMb = (it.toInt() / 256) * 256 },
                valueRange = 1536f..state.deviceRamMb.coerceAtLeast(4096).toFloat()
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Dynamic Resolution Scale", color = Color.White, fontWeight = FontWeight.Bold)
                Text("$resScale%", color = GoCyan, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = resScale.toFloat(),
                onValueChange = { resScale = (it.toInt() / 5) * 5 },
                valueRange = 50f..100f
            )
        }

        OutlinedTextField(
            value = jvmArgs,
            onValueChange = { jvmArgs = it },
            label = { Text("Custom JVM Arguments (Optional)") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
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
            },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Text("Save Performance Settings", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
        }

        Spacer(Modifier.height(24.dp))
    }
}

// ============================================================================
// 3. BROWSE MODPACKS SCREEN (Mobile Cards + Full-Screen Version Sheet)
// ============================================================================
@Composable
fun BrowseModpacksWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var versionTarget by remember { mutableStateOf<UnifiedSearchItem?>(null) }
    var versionList by remember { mutableStateOf<List<ModpackVersionEntry>>(emptyList()) }
    var versionLoading by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        OutlinedTextField(
            value = state.modpackQuery,
            onValueChange = { vm.updateModpackFilter(query = it) },
            placeholder = { Text("Search Modpacks (e.g. Fabulously Optimized, Cobblemon)...", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                IconButton(onClick = {
                    focusManager.clearFocus()
                    vm.searchModpacks()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Search", tint = GoEmerald)
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focusManager.clearFocus()
                vm.searchModpacks()
            }),
            modifier = Modifier.fillMaxWidth()
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("all", "fabric", "quilt", "neoforge", "forge")) { ld ->
                FilterChip(
                    selected = state.modpackLoaderFilter == ld,
                    onClick = {
                        vm.updateModpackFilter(loader = ld)
                        vm.searchModpacks()
                    },
                    label = { Text(if (ld == "all") "All Loaders" else ld.uppercase(), fontSize = 12.sp) }
                )
            }
        }

        if (state.modpackLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GoEmerald)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 310.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(state.modpackResults, key = { it.unifiedId }) { item ->
                    val busy = state.installingIds.contains(item.unifiedId)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            ProfileAvatarIcon(item.iconUrl ?: "builtin:modpack", size = 54.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    item.title,
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    item.sources.forEach { SourceBadge(it.source) }
                                    MetaPill("by ${item.author}")
                                }
                                Text(
                                    item.description,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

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
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (busy) "Installing Modpack..." else "Select Version & Install", fontWeight = FontWeight.ExtraBold)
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
// 4. GOSYNC SCREEN (Google Drive Cloud Sync + Wi-Fi LAN Sync)
// ============================================================================
@Composable
fun GoSyncWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    var peerHost by remember { mutableStateOf("") }
    var includeWorlds by remember { mutableStateOf(false) }
    var showLanSync by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.loadGoogleDriveStatus()
    }

    val isConnected = state.googleDriveStatus.connected

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        if (!state.cloudError.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0x33F43F5E))
                    .border(1.dp, Color(0x88F43F5E), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Google Drive Error", color = Color(0xFFFDA4AF), fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                Text(state.cloudError, color = Color(0xFFFFE4E6), fontSize = 11.sp)
            }
        }

        // 1. Google Drive 1-Click Sign-In Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GoCardBg)
                .border(1.dp, Color(0x5510B981), RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.Cloud, contentDescription = null, tint = GoEmerald, modifier = Modifier.size(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (isConnected) (state.googleDriveStatus.name ?: "Google Drive Connected")
                        else "Cloud Sync — Google Drive",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp
                    )
                    Text(
                        if (isConnected) "${state.googleDriveStatus.email ?: ""} • GoLauncher Sync"
                        else "Sync installations, mods, configs & maps between PC and Mobile",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp
                    )
                }
            }

            if (isConnected) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !state.cloudLoading,
                        onClick = { vm.refreshCloudInstallations(silent = false) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.cloudLoading) "Refreshing..." else "Refresh Drive", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.signOutGoogleDrive() },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Text("Sign Out", color = Color(0xFFFDA4AF), fontSize = 12.sp)
                    }
                }
            } else {
                Button(
                    enabled = !state.cloudSigningIn,
                    onClick = { vm.signInGoogleDrive() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0F172A)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                ) {
                    Icon(Icons.Default.Cloud, contentDescription = null, tint = Color(0xFF10B981))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (state.cloudSigningIn) "Waiting for Google Sign-In..." else "Sign in with Google",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.sp
                    )
                }
            }
        }

        // 2. Cloud Installations on Google Drive -> Download to Mobile
        if (isConnected) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Installations on Google Drive", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                Text("${state.cloudInstallations.size} cloud", color = GoEmerald, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }

            if (state.cloudLoading && state.cloudInstallations.isEmpty()) {
                Text("Loading GoLauncher Sync folder...", color = Color(0xFF94A3B8), fontSize = 12.sp)
            } else if (state.cloudInstallations.isEmpty()) {
                Text("No cloud backups yet. Upload from PC or Mobile below!", color = Color.Gray, fontSize = 12.sp)
            } else {
                state.cloudInstallations.forEach { item ->
                    val isLocalMatch = state.profiles.any { it.syncUuid == item.syncUuid }
                    val sizeLabel = if (item.sizeBytes < 1024 * 1024) {
                        "${maxOf(1L, item.sizeBytes / 1024)} KB"
                    } else {
                        String.format("%.1f MB", item.sizeBytes.toDouble() / (1024.0 * 1024.0))
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(GoCardBg)
                            .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(item.profileName, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                        Text(
                            "MC ${item.gameVersion} • ${item.loader.uppercase()} • ${item.modCount} Mods • $sizeLabel • ${item.originDevice}" +
                                if (item.hasWorlds) " • Worlds" else "",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                enabled = state.cloudBusyId == null && !state.isBusyTask,
                                onClick = { vm.downloadInstallationFromDrive(item.fileId) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isLocalMatch) "Sync Down" else "Download", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                enabled = state.cloudBusyId == null,
                                onClick = { vm.deleteCloudInstallation(item.fileId) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.height(42.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = Color(0xFFFDA4AF), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        // 3. Upload Local Mobile Installations -> Google Drive
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Upload Mobile Installations", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Worlds", color = Color(0xFF94A3B8), fontSize = 11.sp)
                Spacer(Modifier.width(4.dp))
                Switch(checked = includeWorlds, onCheckedChange = { includeWorlds = it })
            }
        }

        if (state.profiles.isEmpty()) {
            Text("No local installations yet.", color = Color.Gray, fontSize = 13.sp)
        } else {
            state.profiles.forEach { prof ->
                val syncedInCloud = state.cloudInstallations.any { it.syncUuid == prof.syncUuid }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(GoCardBg)
                        .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProfileAvatarIcon(prof.icon, size = 44.dp)
                        Column(Modifier.weight(1f)) {
                            Text(prof.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text("MC ${prof.gameVersion} • ${prof.loader.uppercase()} • ${prof.modCount} Mods", color = Color.Gray, fontSize = 11.sp)
                        }
                    }
                    Button(
                        enabled = isConnected && state.cloudBusyId == null && !state.isBusyTask,
                        onClick = { vm.uploadInstallationToDrive(prof.id, includeWorlds) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (syncedInCloud) "Update on Google Drive" else "Upload to Google Drive",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // 4. Collapsible Wi-Fi LAN Sync (Bonus Offline Mode)
        OutlinedButton(
            onClick = { showLanSync = !showLanSync },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (showLanSync) "Hide Local Wi-Fi Sync" else "Local Wi-Fi Sync (Offline)", fontSize = 12.sp)
        }

        if (showLanSync) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(GoCardBg)
                    .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Pull Installation Over Wi-Fi", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                Text(
                    "Phone Wi-Fi Address: ${state.localLanIp}:${state.settings.gosyncLanPort}",
                    color = GoEmerald,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                OutlinedTextField(
                    value = peerHost,
                    onValueChange = { peerHost = it },
                    placeholder = { Text("Peer IP (e.g. 192.168.1.45)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    enabled = !state.isBusyTask && peerHost.isNotBlank(),
                    onClick = { vm.pullProfileFromLanPeer(peerHost) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                ) {
                    Icon(Icons.Default.Sync, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Pull Over Wi-Fi", fontWeight = FontWeight.ExtraBold)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ============================================================================
// 5. OPTIONS, ACCOUNTS, RUNTIMES & CONSOLE SCREEN
// ============================================================================
@Composable
fun OptionsWorkspaceScreen(state: LauncherUiState, vm: LauncherViewModel) {
    var draft by remember(state.settings) { mutableStateOf(state.settings) }
    var offlineInput by remember { mutableStateOf("") }
    var showLogsSection by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (state.activeProgress != null) {
            LiveDownloadBanner(state.activeProgress)
        }

        // 1. App Version & 1-Click APK Updater Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GoCardBg)
                .border(1.dp, Color(0x5510B981), RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatarIcon("builtin:golauncher", size = 48.dp)
                Column(Modifier.weight(1f)) {
                    Text("GoLauncher Mobile v${state.version}", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Text("TonnamStudio/GoLauncher-Mobile", color = Color(0xFF94A3B8), fontSize = 12.sp)
                }
            }
            Button(
                enabled = !state.checkingUpdate,
                onClick = { vm.checkMobileUpdate(silent = false) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (state.checkingUpdate) "Checking GitHub..." else "Check for App Updates", fontWeight = FontWeight.ExtraBold)
            }
        }

        // 2. ARM64 Java Runtimes (1-Tap OpenJDK 8 / 17 / 21 / 25 Installer!)
        val missingJavaCount = state.javaRuntimes.count { !it.installed }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GoCardBg)
                .border(1.dp, Color(0x5506B6D4), RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("ARM64 Java Runtimes (OpenJDK)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Text(
                        "Auto-installs when you tap Play, or download any Java version below in 1 tap.",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
                MetaPill(
                    "${state.javaRuntimes.count { it.installed }}/${state.javaRuntimes.size} Ready",
                    Color(0x2606B6D4),
                    GoCyan
                )
            }

            if (missingJavaCount > 0) {
                Button(
                    enabled = state.installingJavaMajor == null && !state.isBusyTask,
                    onClick = { vm.installAllMissingJavaRuntimes() },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (state.installingJavaMajor != null)
                            "Installing OpenJDK ${state.installingJavaMajor}..."
                        else
                            "Install All Missing Java Runtimes ($missingJavaCount)",
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            state.javaRuntimes.forEach { rt ->
                val isInstallingThis = state.installingJavaMajor == rt.major
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0B0F18))
                        .border(
                            1.dp,
                            if (rt.installed) Color(0x4410B981) else GoCardBorder,
                            RoundedCornerShape(14.dp)
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(rt.label, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            Text(rt.subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        MetaPill(
                            if (rt.installed) "Installed ✓" else "~${rt.archiveSizeMb} MB",
                            if (rt.installed) Color(0x2610B981) else Color(0x26F59E0B),
                            if (rt.installed) GoEmerald else GoAmber
                        )
                    }

                    if (!rt.installed) {
                        Button(
                            enabled = state.installingJavaMajor == null && !state.isBusyTask,
                            onClick = { vm.installJavaRuntime(rt.major, forceReinstall = false) },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(40.dp)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (isInstallingThis) "Downloading & Extracting..." else "Install Java ${rt.major}",
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                enabled = state.installingJavaMajor == null && !state.isBusyTask,
                                onClick = { vm.installJavaRuntime(rt.major, forceReinstall = true) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f).height(38.dp)
                            ) {
                                Text(
                                    if (isInstallingThis) "Reinstalling..." else "Reinstall",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            OutlinedButton(
                                enabled = state.installingJavaMajor == null && !state.isBusyTask,
                                onClick = { vm.removeJavaRuntime(rt.major) },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = GoRose),
                                modifier = Modifier.height(38.dp)
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Remove", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // 2. Player Accounts Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Player Accounts", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)

            Button(
                onClick = { vm.startMicrosoftSignIn() },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(46.dp)
            ) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Sign in with Microsoft (1-Tap)", fontWeight = FontWeight.ExtraBold)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = offlineInput,
                    onValueChange = { offlineInput = it },
                    placeholder = { Text("Offline username...") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        if (offlineInput.isNotBlank()) {
                            vm.addOfflineAccount(offlineInput)
                            offlineInput = ""
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(52.dp)
                ) {
                    Text("Add")
                }
            }

            state.accounts.forEach { acc ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (acc.isActive) Color(0x2210B981) else Color(0xFF0B0F18))
                        .border(1.dp, if (acc.isActive) GoEmerald else GoCardBorder, RoundedCornerShape(12.dp))
                        .clickable { vm.switchAccount(acc.id) }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${acc.username} • ${acc.accountType.uppercase()}",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        if (acc.isActive) {
                            Text("Active Player Account", color = GoEmerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (state.accounts.size > 1) {
                        IconButton(onClick = { vm.removeAccount(acc.id) }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = GoRose)
                        }
                    }
                }
            }
        }

        // 3. Mobile Performance & Touch HUD Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Performance Engine & Touch HUD", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Free Launcher UI RAM on Boot", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Saves 300–450 MB RAM while Minecraft is running", color = Color(0xFF94A3B8), fontSize = 12.sp)
                }
                Switch(
                    checked = draft.killLauncherOnBoot,
                    onCheckedChange = { draft = draft.copy(killLauncherOnBoot = it) }
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Pin ARM64 Performance Cores", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Locks game threads to high-clock Prime/Big CPU cores", color = Color(0xFF94A3B8), fontSize = 12.sp)
                }
                Switch(
                    checked = draft.pinPerformanceCores,
                    onCheckedChange = { draft = draft.copy(pinPerformanceCores = it) }
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Gyroscope Camera Aiming", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Tilt phone slightly for fine camera aim in-game", color = Color(0xFF94A3B8), fontSize = 12.sp)
                }
                Switch(
                    checked = draft.gyroAimEnabled,
                    onCheckedChange = { draft = draft.copy(gyroAimEnabled = it) }
                )
            }

            Text("Touch Controls Size: ${draft.touchHudScale}%", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Slider(
                value = draft.touchHudScale.toFloat(),
                onValueChange = { draft = draft.copy(touchHudScale = it.toInt()) },
                valueRange = 70f..150f
            )

            Text("Touch Controls Opacity: ${draft.touchHudOpacity}%", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Slider(
                value = draft.touchHudOpacity.toFloat(),
                onValueChange = { draft = draft.copy(touchHudOpacity = it.toInt()) },
                valueRange = 25f..100f
            )

            OutlinedTextField(
                value = draft.curseforgeApiKey,
                onValueChange = { draft = draft.copy(curseforgeApiKey = it) },
                label = { Text("CurseForge API Key (Optional)") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = { vm.saveSettings(draft) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(46.dp)
            ) {
                Text("Save Options", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
            }
        }

        // 5. Collapsible Diagnostic Console Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GoCardBg)
                .border(1.dp, GoCardBorder, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { showLogsSection = !showLogsSection },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Engine Diagnostic Console", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                Icon(
                    if (showLogsSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = Color.LightGray
                )
            }

            if (showLogsSection) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF06080D))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    state.consoleLines.forEach { line ->
                        Text(line, color = Color(0xFFCBD5E1), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

private fun requiredJavaMajorForMc(mcVersion: String): Int {
    val v = mcVersion.trim()
    if (v.startsWith("26.") || v.startsWith("26w") || v.startsWith("27.")) return 25
    val parts = v.split('.', '-')
    if (parts.size >= 2) {
        val first = parts[0].toIntOrNull()
        if (first != null) {
            if (first >= 26) return 25
            if (first == 1) {
                val minor = parts[1].toIntOrNull() ?: 21
                val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
                return when {
                    minor >= 21 || (minor == 20 && patch >= 5) -> 21
                    minor >= 17 -> 17
                    else -> 8
                }
            }
        }
    }
    return 21
}
