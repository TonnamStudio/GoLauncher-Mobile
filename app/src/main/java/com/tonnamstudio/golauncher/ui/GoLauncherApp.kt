package com.tonnamstudio.golauncher.ui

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tonnamstudio.golauncher.R

private data class SidebarOptionItem(
    val section: MobileNavSection,
    val label: String,
    val subtitle: String,
    val icon: ImageVector
)

private val SIDEBAR_OPTIONS = listOf(
    SidebarOptionItem(MobileNavSection.INSTALLATIONS, "Installations", "Instances & Mods", Icons.Default.Inventory2),
    SidebarOptionItem(MobileNavSection.MODPACKS, "Browse Modpacks", "Modrinth & CurseForge", Icons.Default.Explore),
    SidebarOptionItem(MobileNavSection.GOSYNC, "GoSync", "PC ↔ Mobile Sync", Icons.Default.Sync),
    SidebarOptionItem(MobileNavSection.CONSOLE, "Console & Logs", "Live Crash Analyzer", Icons.Default.Terminal),
    SidebarOptionItem(MobileNavSection.SETTINGS, "Options & Accounts", "Auth, GPU & HUD", Icons.Default.Tune)
)

@Composable
fun GoLauncherApp(vm: LauncherViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    var showNewInstallationModal by remember { mutableStateOf(false) }

    if (state.isBooting) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().background(GoDarkBg)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(
                    painter = painterResource(id = R.drawable.golauncher_logo),
                    contentDescription = "GoLauncher Mobile",
                    modifier = Modifier.size(76.dp).clip(RoundedCornerShape(18.dp))
                )
                Text("GoLauncher Mobile 1.0.0", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(color = GoEmerald, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Text(state.bootStage, color = GoEmerald, fontSize = 12.sp)
                }
            }
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(GoDarkBg)) {
        val isWideTwoPane = maxWidth >= 600.dp

        if (isWideTwoPane) {
            // Strict 2-Pane CurseForge × Prism Layout (Left `Options` Sidebar | Right `Installation` Workspace)
            Row(modifier = Modifier.fillMaxSize()) {
                LeftOptionsSidebar(
                    state = state,
                    vm = vm,
                    compact = false
                )
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    ActiveWorkspacePane(
                        state = state,
                        vm = vm,
                        onOpenNewDialog = { showNewInstallationModal = true }
                    )
                }
            }
        } else {
            // Portrait Phone Adaptive Layout: Compact Left Icon Rail + Right Workspace (keeps 2-pane feel on narrow screens!)
            Row(modifier = Modifier.fillMaxSize()) {
                LeftOptionsSidebar(
                    state = state,
                    vm = vm,
                    compact = true
                )
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    ActiveWorkspacePane(
                        state = state,
                        vm = vm,
                        onOpenNewDialog = { showNewInstallationModal = true }
                    )
                }
            }
        }

        // Toast Feedback Pill
        state.toastMessage?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xEE0F172A))
                    .border(1.dp, GoEmerald, RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(msg, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
}

@Composable
private fun ActiveWorkspacePane(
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
        MobileNavSection.CONSOLE -> ConsoleWorkspaceScreen(state = state)
        MobileNavSection.SETTINGS -> OptionsWorkspaceScreen(state = state, vm = vm)
    }
}

@Composable
private fun LeftOptionsSidebar(
    state: LauncherUiState,
    vm: LauncherViewModel,
    compact: Boolean
) {
    val activeAcc = state.accounts.find { it.isActive }
    val sidebarWidth = if (compact) 70.dp else 224.dp

    Column(
        modifier = Modifier
            .width(sidebarWidth)
            .fillMaxHeight()
            .background(GoSidebarBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top Brand + Options Navigation
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.golauncher_logo),
                    contentDescription = "GoLauncher",
                    modifier = Modifier.size(28.dp).clip(RoundedCornerShape(7.dp))
                )
                if (!compact) {
                    Text("GoLauncher", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0x2610B981))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text("Mobile", color = GoEmerald, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (!compact) {
                Text(
                    "OPTIONS",
                    color = Color(0xFF64748B),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 6.dp, top = 4.dp)
                )
            }

            SIDEBAR_OPTIONS.forEach { item ->
                val selected = state.activeSection == item.section
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) Color(0x2610B981) else Color.Transparent)
                        .border(
                            1.dp,
                            if (selected) Color(0x5910B981) else Color.Transparent,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { vm.setSection(item.section) }
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label,
                        tint = if (selected) GoEmerald else Color(0xFF94A3B8),
                        modifier = Modifier.size(18.dp)
                    )
                    if (!compact) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.label,
                                color = if (selected) Color(0xFFA7F3D0) else Color(0xFFCBD5E1),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                item.subtitle,
                                color = Color(0xFF64748B),
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Bottom 1-Click Update Strip + Active Player Account Card
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val upd = state.updateInfo
            if (upd != null && upd.hasUpdate) {
                Button(
                    onClick = { vm.setUpdateModalOpen(true) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (compact) "UPD" else "Update v${upd.latestVersion}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            } else if (!compact) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF111724))
                        .border(1.dp, GoCardBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "v${state.version}",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (state.checkingUpdate) "Checking..." else "Update",
                        color = GoEmerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { vm.checkMobileUpdate(silent = false) }
                    )
                }
            }

            // Active Account Quick Card
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF121826))
                    .border(1.dp, GoCardBorder, RoundedCornerShape(12.dp))
                    .clickable { vm.setSection(MobileNavSection.SETTINGS) }
                    .padding(8.dp)
            ) {
                Icon(
                    Icons.Default.Person,
                    contentDescription = "Account",
                    tint = if (activeAcc?.accountType == "microsoft") GoEmerald else GoAmber,
                    modifier = Modifier.size(20.dp)
                )
                if (!compact) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            activeAcc?.username ?: "Sign In",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (activeAcc?.accountType == "microsoft") "Microsoft" else "Offline",
                            color = Color(0xFF94A3B8),
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }
    }
}
