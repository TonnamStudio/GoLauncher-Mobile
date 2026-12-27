package com.tonnamstudio.golauncher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tonnamstudio.golauncher.R

private data class NavDestination(
    val section: MobileNavSection,
    val label: String,
    val icon: ImageVector
)

private val NAV_DESTINATIONS = listOf(
    NavDestination(MobileNavSection.INSTALLATIONS, "Play", Icons.Default.SportsEsports),
    NavDestination(MobileNavSection.MODPACKS, "Modpacks", Icons.Default.Explore),
    NavDestination(MobileNavSection.GOSYNC, "GoSync", Icons.Default.Sync),
    NavDestination(MobileNavSection.SETTINGS, "Options", Icons.Default.Tune)
)

@Composable
fun GoLauncherApp(vm: LauncherViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    var showNewInstallationModal by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Detect abnormal ':game' process exit whenever user returns to MainActivity!
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.checkReturnedGameSession()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Natural Android Back Gesture Handling!
    BackHandler(enabled = state.openInstallationId != null || state.activeSection != MobileNavSection.INSTALLATIONS) {
        if (state.openInstallationId != null) {
            vm.closeInstallation()
        } else {
            vm.setSection(MobileNavSection.INSTALLATIONS)
        }
    }

    if (state.isBooting) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().background(GoDarkBg).safeDrawingPadding()
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(
                    painter = painterResource(id = R.drawable.golauncher_logo),
                    contentDescription = "GoLauncher Mobile",
                    modifier = Modifier.size(76.dp).clip(RoundedCornerShape(18.dp))
                )
                Text("GoLauncher Mobile", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(color = GoEmerald, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Text(state.bootStage, color = GoEmerald, fontSize = 12.sp)
                }
            }
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(GoDarkBg)) {
        val isLandscapeOrTablet = maxWidth >= 640.dp
        val activeAcc = state.accounts.find { it.isActive }
        val showNewFab = state.activeSection == MobileNavSection.INSTALLATIONS && state.openInstallationId == null

        if (isLandscapeOrTablet) {
            // ================================================================
            // LANDSCAPE / TABLET LAYOUT: Notch-Safe Navigation Rail + Workspace
            // ================================================================
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
            ) {
                NavigationRail(
                    containerColor = GoSidebarBg,
                    header = {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = 6.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.golauncher_logo),
                                contentDescription = "GoLauncher",
                                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(9.dp))
                            )
                            if (showNewFab) {
                                FloatingActionButton(
                                    onClick = { showNewInstallationModal = true },
                                    containerColor = GoEmerald,
                                    contentColor = Color(0xFF04130E),
                                    modifier = Modifier.size(42.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "New Installation")
                                }
                            }
                        }
                    }
                ) {
                    Spacer(Modifier.height(8.dp))
                    NAV_DESTINATIONS.forEach { dest ->
                        val selected = state.activeSection == dest.section
                        NavigationRailItem(
                            selected = selected,
                            onClick = { vm.setSection(dest.section) },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = Color(0xFF04130E),
                                selectedTextColor = GoEmerald,
                                indicatorColor = GoEmerald,
                                unselectedIconColor = Color(0xFF94A3B8),
                                unselectedTextColor = Color(0xFF94A3B8)
                            )
                        )
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    ActiveWorkspaceBody(
                        state = state,
                        vm = vm,
                        onOpenNewDialog = { showNewInstallationModal = true }
                    )
                }
            }
        } else {
            // ================================================================
            // PORTRAIT PHONE LAYOUT: Full-Width Screen + Top Bar + Bottom Nav!
            // ================================================================
            Scaffold(
                containerColor = GoDarkBg,
                topBar = {
                    if (state.openInstallationId == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(GoSidebarBg)
                                .statusBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.golauncher_logo),
                                    contentDescription = "GoLauncher",
                                    modifier = Modifier.size(32.dp).clip(RoundedCornerShape(8.dp))
                                )
                                Column {
                                    Text(
                                        text = when (state.activeSection) {
                                            MobileNavSection.INSTALLATIONS -> "GoLauncher"
                                            MobileNavSection.MODPACKS -> "Browse Modpacks"
                                            MobileNavSection.GOSYNC -> "GoSync"
                                            MobileNavSection.SETTINGS, MobileNavSection.CONSOLE -> "Options"
                                        },
                                        color = Color.White,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 17.sp
                                    )
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val upd = state.updateInfo
                                if (upd != null && upd.hasUpdate) {
                                    Button(
                                        onClick = { vm.setUpdateModalOpen(true) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        shape = RoundedCornerShape(50),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Text("Update", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                                    }
                                }

                                // Quick Account Chip
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(GoCardBg)
                                        .border(1.dp, GoCardBorder, RoundedCornerShape(50))
                                        .clickable { vm.setSection(MobileNavSection.SETTINGS) }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Person,
                                        contentDescription = null,
                                        tint = if (activeAcc?.accountType == "microsoft") GoEmerald else GoAmber,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        activeAcc?.username ?: "Sign In",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(Modifier.fillMaxWidth().background(GoSidebarBg).statusBarsPadding())
                    }
                },
                floatingActionButton = {
                    if (showNewFab) {
                        ExtendedFloatingActionButton(
                            onClick = { showNewInstallationModal = true },
                            containerColor = GoEmerald,
                            contentColor = Color(0xFF04130E),
                            icon = { Icon(Icons.Default.Add, contentDescription = null) },
                            text = { Text("New", fontWeight = FontWeight.ExtraBold) }
                        )
                    }
                },
                bottomBar = {
                    if (state.openInstallationId == null) {
                        NavigationBar(
                            containerColor = GoSidebarBg,
                            tonalElevation = 0.dp
                        ) {
                            NAV_DESTINATIONS.forEach { dest ->
                                val selected = state.activeSection == dest.section
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { vm.setSection(dest.section) },
                                    icon = { Icon(dest.icon, contentDescription = dest.label) },
                                    label = { Text(dest.label, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = Color(0xFF04130E),
                                        selectedTextColor = GoEmerald,
                                        indicatorColor = GoEmerald,
                                        unselectedIconColor = Color(0xFF94A3B8),
                                        unselectedTextColor = Color(0xFF94A3B8)
                                    )
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    ActiveWorkspaceBody(
                        state = state,
                        vm = vm,
                        onOpenNewDialog = { showNewInstallationModal = true }
                    )
                }
            }
        }

        // Floating Toast Feedback Banner (placed safely above bottom nav!)
        state.toastMessage?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 60.dp, start = 16.dp, end = 16.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xF20F172A))
                    .border(1.dp, GoEmerald, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(msg, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showNewInstallationModal) {
        NewInstallationDialog(
            mcVersions = state.mcVersions,
            defaultRamMb = state.gpuRecommendation?.recommendedMemoryMb ?: state.settings.defaultMemoryMb,
            maxDeviceRamMb = state.deviceRamMb,
            recommendedRenderer = state.gpuRecommendation?.recommendedRenderer ?: "mobileglues",
            onCreate = { name, gv, ld, icon, mem, rend, scale ->
                vm.createInstallation(name, gv, ld, icon, mem, rend, scale)
            },
            onDismiss = { showNewInstallationModal = false }
        )
    }

    state.microsoftLoginUrl?.let { url ->
        MicrosoftOAuthDialog(
            authorizeUrl = url,
            onRedirectCaptured = vm::completeMicrosoftSignIn,
            onDismiss = vm::dismissMicrosoftSignIn
        )
    }

    val upd = state.updateInfo
    if (state.updateModalOpen && upd != null && upd.hasUpdate) {
        MobileUpdateModal(
            info = upd,
            progress = state.activeProgress,
            isBusy = state.isBusyTask,
            onInstallUpdate = vm::downloadAndInstallApkUpdate,
            onDismiss = { vm.setUpdateModalOpen(false) }
        )
    }

    if (state.crashModalOpen && !state.lastCrashLogText.isNullOrBlank()) {
        GameCrashDiagnosticModal(
            crash = state.lastCrash,
            logText = state.lastCrashLogText.orEmpty(),
            onCopied = { vm.showToast("Copied full runtime log to clipboard!") },
            onDismiss = vm::dismissCrashModal
        )
    }
}

@Composable
private fun ActiveWorkspaceBody(
    state: LauncherUiState,
    vm: LauncherViewModel,
    onOpenNewDialog: () -> Unit
) {
    when (state.activeSection) {
        MobileNavSection.INSTALLATIONS -> {
            if (state.openInstallationId != null) {
                InstallationDetailWorkspaceScreen(state = state, vm = vm)
            } else {
                InstallationsWorkspaceScreen(state = state, vm = vm, onOpenNewDialog = onOpenNewDialog)
            }
        }
        MobileNavSection.MODPACKS -> BrowseModpacksWorkspaceScreen(state = state, vm = vm)
        MobileNavSection.GOSYNC -> GoSyncWorkspaceScreen(state = state, vm = vm)
        MobileNavSection.CONSOLE, MobileNavSection.SETTINGS -> OptionsWorkspaceScreen(state = state, vm = vm)
    }
}
