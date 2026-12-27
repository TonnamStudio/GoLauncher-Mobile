package com.tonnamstudio.golauncher.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tonnamstudio.golauncher.core.*
import com.tonnamstudio.golauncher.engine.MobileRuntimeManager
import com.tonnamstudio.golauncher.engine.NativeGameBridge
import com.tonnamstudio.golauncher.game.MinecraftGameActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import java.io.File
import java.net.NetworkInterface

enum class MobileNavSection {
    INSTALLATIONS,
    MODPACKS,
    GOSYNC,
    CONSOLE,
    SETTINGS
}

enum class InstallationTab(val title: String) {
    MODS("Mods"),
    ADD_CONTENT("+ Add Content"),
    RESOURCE_PACKS("Resource Packs"),
    SHADERS("Shaders"),
    WORLDS("Worlds & Servers"),
    SCREENSHOTS("Screenshots"),
    RENDERER_JVM("Renderer & JVM")
}

data class LauncherUiState(
    val isBooting: Boolean = true,
    val bootStage: String = "Initializing GoLauncher Mobile 1.0.12...",
    val version: String = "1.0.12",
    val detectedGpu: String = "Detecting Mobile GPU...",
    val deviceRamMb: Int = 8192,
    val localLanIp: String = "127.0.0.1",
    val gpuRecommendation: GpuAutoTuneRecommendation? = null,

    val activeSection: MobileNavSection = MobileNavSection.INSTALLATIONS,
    val profiles: List<GameProfile> = emptyList(),
    val openInstallationId: String? = null,
    val installationTab: InstallationTab = InstallationTab.MODS,

    val accounts: List<PlayerAccount> = emptyList(),
    val settings: MobileLauncherSettings = MobileLauncherSettings(),
    val mcVersions: List<MinecraftVersionEntry> = emptyList(),
    val javaRuntimes: List<JavaRuntimeStatus> = emptyList(),
    val installingJavaMajor: Int? = null,

    val installedItems: List<InstalledContent> = emptyList(),
    val worlds: List<WorldSaveEntry> = emptyList(),
    val servers: List<SavedServerEntry> = emptyList(),
    val screenshots: List<ScreenshotEntry> = emptyList(),

    // Unified Content Hub state
    val addQuery: String = "",
    val addContentType: String = "mod",
    val addSourceFilter: String = "all",
    val addResults: List<UnifiedSearchItem> = emptyList(),
    val addLoading: Boolean = false,
    val installingIds: Set<String> = emptySet(),

    // Standalone Modpacks Browser state
    val modpackQuery: String = "",
    val modpackLoaderFilter: String = "all",
    val modpackResults: List<UnifiedSearchItem> = emptyList(),
    val modpackLoading: Boolean = false,

    // Microsoft Login Dialog
    val microsoftLoginUrl: String? = null,

    // Progress, Updates & Feedback
    val activeProgress: DownloadProgressEvent? = null,
    val isBusyTask: Boolean = false,
    val updateInfo: MobileUpdateInfo? = null,
    val checkingUpdate: Boolean = false,
    val updateModalOpen: Boolean = false,
    val consoleLines: List<String> = listOf(
        "[GoLauncherMobile] Native ARM64 Rust Core & Multi-Renderer Stack Ready.",
        "[GoLauncherMobile] Isolated ':game' process frees 300-450 MB UI RAM during gameplay."
    ),
    val lastCrash: CrashReportAdvice? = null,
    val lastCrashLogText: String? = null,
    val crashModalOpen: Boolean = false,
    val toastMessage: String? = null,

    // Google Drive Cloud Sync (PC <-> Mobile)
    val googleDriveStatus: GoogleDriveStatus = GoogleDriveStatus(),
    val cloudInstallations: List<CloudInstallationEntry> = emptyList(),
    val cloudLoading: Boolean = false,
    val cloudSigningIn: Boolean = false,
    val cloudBusyId: String? = null,
    val cloudError: String? = null
)

class LauncherViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(LauncherUiState())
    val state: StateFlow<LauncherUiState> = _state.asStateFlow()

    private var progressJob: Job? = null
    private lateinit var baseDataDir: String
    private lateinit var internalExecDir: String

    init {
        bootLauncher()
    }

    private fun bootLauncher() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val rootFile = ctx.getExternalFilesDir(null) ?: File(ctx.filesDir, "golauncher")
            rootFile.mkdirs()
            baseDataDir = rootFile.absolutePath
            internalExecDir = ctx.filesDir.absolutePath

            // Ensure bundled Android ARM64 LWJGL3 + GLFW Bridge JARs are unpacked before building launch specs
            MobileRuntimeManager.unpackBundledComponents(ctx, internalExecDir)

            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val totalRamMb = ((memInfo.totalMem / (1024L * 1024L)).toInt()).coerceAtLeast(3072)

            val gpuName = runCatching { NativeGameBridge.nativeProbeGpuRenderer() }
                .getOrDefault("Mobile OpenGL ES 3.2 GPU")
            val lanIp = detectLanIpv4()

            RustCoreBridge.initialize(baseDataDir, internalExecDir).onFailure { err ->
                showToast("Core init error: ${err.message}")
            }

            val coreVer = RustCoreBridge.call<String>("get_version").getOrDefault("1.0.5")
            val settings = RustCoreBridge.call<MobileLauncherSettings>("get_settings")
                .getOrDefault(MobileLauncherSettings(dataDir = baseDataDir))
            val profiles = RustCoreBridge.call<List<GameProfile>>("list_profiles")
                .getOrDefault(emptyList())
            val accounts = RustCoreBridge.call<List<PlayerAccount>>("list_accounts")
                .getOrDefault(emptyList())
            val runtimes = RustCoreBridge.call<List<JavaRuntimeStatus>>("list_java_runtimes")
                .getOrDefault(emptyList())
            val gpuRec = RustCoreBridge.call<GpuAutoTuneRecommendation>(
                "recommend_gpu_profile",
                buildJsonObject {
                    put("glRenderer", gpuName)
                    put("totalRamMb", totalRamMb)
                    put("vulkanSupported", true)
                    put("gameVersion", "1.21.4")
                }
            ).getOrNull()

            _state.update {
                it.copy(
                    isBooting = false,
                    version = coreVer,
                    detectedGpu = gpuName,
                    deviceRamMb = totalRamMb,
                    localLanIp = lanIp,
                    gpuRecommendation = gpuRec,
                    settings = settings,
                    profiles = profiles,
                    accounts = accounts,
                    javaRuntimes = runtimes
                )
            }

            // Non-blocking background fetches: Minecraft versions & GitHub APK auto-update check
            launch {
                RustCoreBridge.call<List<MinecraftVersionEntry>>(
                    "get_minecraft_versions",
                    buildJsonObject { put("includeSnapshots", false) }
                ).onSuccess { vers ->
                    _state.update { it.copy(mcVersions = vers) }
                }
            }
            checkMobileUpdate(silent = true)
        }
    }

    private fun startProgressPolling() {
        if (progressJob?.isActive == true) return
        progressJob = viewModelScope.launch {
            while (true) {
                val snap = RustCoreBridge.pollProgressSnapshot()
                _state.update { it.copy(activeProgress = snap) }
                if (snap != null && snap.finished) {
                    delay(1200)
                    _state.update { it.copy(activeProgress = null) }
                    break
                }
                delay(120)
            }
        }
    }

    fun showToast(msg: String) {
        _state.update { it.copy(toastMessage = msg) }
        viewModelScope.launch {
            delay(3800)
            _state.update { if (it.toastMessage == msg) it.copy(toastMessage = null) else it }
        }
    }

    fun setSection(section: MobileNavSection) {
        _state.update {
            it.copy(
                activeSection = section,
                openInstallationId = if (section == MobileNavSection.INSTALLATIONS) null else it.openInstallationId
            )
        }
        if (section == MobileNavSection.MODPACKS && _state.value.modpackResults.isEmpty()) {
            searchModpacks()
        }
    }

    fun openInstallation(profileId: String, tab: InstallationTab = InstallationTab.MODS) {
        _state.update {
            it.copy(
                activeSection = MobileNavSection.INSTALLATIONS,
                openInstallationId = profileId,
                installationTab = tab,
                installedItems = emptyList()
            )
        }
        refreshOpenInstallationData()
        if (tab == InstallationTab.ADD_CONTENT) {
            searchHubForInstallation()
        }
    }

    fun closeInstallation() {
        _state.update { it.copy(openInstallationId = null) }
    }

    fun setInstallationTab(tab: InstallationTab, contentTypeOverride: String? = null) {
        _state.update {
            it.copy(
                installationTab = tab,
                addContentType = contentTypeOverride ?: it.addContentType
            )
        }
        if (tab == InstallationTab.ADD_CONTENT) {
            searchHubForInstallation()
        } else if (tab == InstallationTab.WORLDS || tab == InstallationTab.SCREENSHOTS) {
            refreshOpenInstallationData()
        }
    }

    fun refreshProfiles() {
        viewModelScope.launch {
            RustCoreBridge.call<List<GameProfile>>("list_profiles").onSuccess { list ->
                _state.update { it.copy(profiles = list) }
            }
        }
    }

    fun refreshOpenInstallationData() {
        val pid = _state.value.openInstallationId ?: return
        viewModelScope.launch {
            val items = RustCoreBridge.call<List<InstalledContent>>(
                "list_profile_content",
                buildJsonObject { put("profileId", pid) }
            ).getOrDefault(emptyList())
            val worlds = RustCoreBridge.call<List<WorldSaveEntry>>(
                "list_profile_worlds",
                buildJsonObject { put("profileId", pid) }
            ).getOrDefault(emptyList())
            val servers = RustCoreBridge.call<List<SavedServerEntry>>(
                "list_profile_servers",
                buildJsonObject { put("profileId", pid) }
            ).getOrDefault(emptyList())
            val shots = RustCoreBridge.call<List<ScreenshotEntry>>(
                "list_profile_screenshots",
                buildJsonObject { put("profileId", pid) }
            ).getOrDefault(emptyList())

            _state.update {
                it.copy(
                    installedItems = items,
                    worlds = worlds,
                    servers = servers,
                    screenshots = shots
                )
            }
        }
    }

    fun createInstallation(
        name: String,
        gameVersion: String,
        loader: String,
        icon: String,
        memoryMb: Int,
        rendererBackend: String,
        resolutionScale: Int
    ) {
        viewModelScope.launch {
            RustCoreBridge.call<GameProfile>(
                "create_profile",
                buildJsonObject {
                    put("name", name.ifBlank { "Minecraft $gameVersion" })
                    put("gameVersion", gameVersion)
                    put("loader", loader)
                    put("icon", icon)
                    put("memoryMb", memoryMb)
                    put("rendererBackend", rendererBackend)
                    put("resolutionScale", resolutionScale)
                }
            ).onSuccess { created ->
                refreshProfiles()
                openInstallation(created.id, InstallationTab.MODS)
                showToast("Created \"${created.name}\"!")
            }.onFailure { showToast(it.message ?: "Create failed") }
        }
    }

    fun updateInstallationSettings(
        id: String,
        name: String,
        gameVersion: String,
        loader: String,
        memoryMb: Int,
        rendererBackend: String,
        resolutionScale: Int,
        gcMode: String,
        jvmArgs: String?
    ) {
        viewModelScope.launch {
            RustCoreBridge.call<GameProfile>(
                "update_profile",
                buildJsonObject {
                    put("id", id)
                    put("name", name)
                    put("gameVersion", gameVersion)
                    put("loader", loader)
                    put("memoryMb", memoryMb)
                    put("rendererBackend", rendererBackend)
                    put("resolutionScale", resolutionScale)
                    put("gcMode", gcMode)
                    if (jvmArgs != null) put("jvmArgs", jvmArgs)
                }
            ).onSuccess {
                refreshProfiles()
                showToast("Installation performance settings saved!")
            }.onFailure { showToast(it.message ?: "Update failed") }
        }
    }

    fun deleteInstallation(id: String) {
        viewModelScope.launch {
            RustCoreBridge.call<Boolean>("delete_profile", buildJsonObject { put("id", id) })
                .onSuccess {
                    if (_state.value.openInstallationId == id) closeInstallation()
                    refreshProfiles()
                    showToast("Installation deleted")
                }
        }
    }

    fun duplicateInstallation(id: String) {
        viewModelScope.launch {
            RustCoreBridge.call<GameProfile>(
                "duplicate_profile",
                buildJsonObject { put("profileId", id) }
            ).onSuccess { cloned ->
                refreshProfiles()
                showToast("Duplicated as \"${cloned.name}\"!")
            }.onFailure { showToast(it.message ?: "Duplicate failed") }
        }
    }

    fun moveInstallationOrder(id: String, moveUp: Boolean) {
        val current = _state.value.profiles.toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx == -1) return
        val target = if (moveUp) idx - 1 else idx + 1
        if (target !in current.indices) return
        val item = current.removeAt(idx)
        current.add(target, item)
        _state.update { it.copy(profiles = current) }
        viewModelScope.launch {
            RustCoreBridge.call<Boolean>(
                "reorder_profiles",
                buildJsonObject {
                    put("orderedIds", JsonArray(current.map { JsonPrimitive(it.id) }))
                }
            )
        }
    }

    // 1-Tap Mobile FPS Booster!
    fun runOneTapMobileFpsOptimizer(profileId: String) {
        viewModelScope.launch {
            _state.update { it.copy(isBusyTask = true) }
            startProgressPolling()
            RustCoreBridge.call<List<InstalledContent>>(
                "install_mobile_fps_pack",
                buildJsonObject { put("profileId", profileId) }
            ).onSuccess { installed ->
                refreshProfiles()
                refreshOpenInstallationData()
                showToast("Installed ${installed.size} Mobile FPS Booster mods (Sodium, FerriteCore, Lithium, EntityCulling)!")
            }.onFailure {
                showToast(it.message ?: "FPS Optimizer failed")
            }
            _state.update { it.copy(isBusyTask = false) }
        }
    }

    // Launch Game in Isolated ':game' Process!
    fun launchInstallation(profileId: String, quickPlay: QuickPlayTarget? = null) {
        viewModelScope.launch {
            _state.update { it.copy(isBusyTask = true) }
            startProgressPolling()
            val s = _state.value
            RustCoreBridge.call<MobileLaunchSpec>(
                "prepare_launch_spec",
                buildJsonObject {
                    put("profileId", profileId)
                    put("glRenderer", s.detectedGpu)
                    if (quickPlay != null) {
                        put("quickPlay", RustCoreBridge.json.encodeToJsonElement(quickPlay))
                    }
                }
            ).onSuccess { spec ->
                refreshJavaRuntimes()
                _state.update { it.copy(isBusyTask = false) }
                val ctx = getApplication<Application>()
                val specJson = RustCoreBridge.json.encodeToString(MobileLaunchSpec.serializer(), spec)
                val specFile = File(ctx.filesDir, "active_launch_spec.json")
                specFile.writeText(specJson)

                val runtimeLogFile = File(spec.gameDir, "logs/golauncher_runtime.log")
                val marker = ActiveGameSessionMarker(
                    profileId = spec.profileId,
                    profileName = spec.profileName,
                    logPath = runtimeLogFile.absolutePath,
                    startedAtMs = System.currentTimeMillis()
                )
                File(ctx.filesDir, "active_game_session.json").writeText(
                    RustCoreBridge.json.encodeToString(ActiveGameSessionMarker.serializer(), marker)
                )

                val intent = Intent(ctx, MinecraftGameActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("LAUNCH_SPEC_PATH", specFile.absolutePath)
                    putExtra("BASE_DATA_DIR", baseDataDir)
                    putExtra("EXEC_DATA_DIR", internalExecDir)
                    putExtra("HUD_OPACITY", s.settings.touchHudOpacity)
                    putExtra("HUD_SCALE", s.settings.touchHudScale)
                    putExtra("GYRO_ENABLED", s.settings.gyroAimEnabled)
                }
                ctx.startActivity(intent)
            }.onFailure { err ->
                _state.update { it.copy(isBusyTask = false) }
                showToast("Launch prep failed: ${err.message}")
            }
        }
    }

    fun dismissCrashModal() {
        _state.update { it.copy(crashModalOpen = false) }
    }

    fun checkReturnedGameSession() {
        val ctx = getApplication<Application>()
        val markerFile = File(ctx.filesDir, "active_game_session.json")
        if (!markerFile.isFile) return

        val marker = runCatching {
            RustCoreBridge.json.decodeFromString(
                ActiveGameSessionMarker.serializer(),
                markerFile.readText()
            )
        }.getOrNull()

        if (marker == null) {
            markerFile.delete()
            return
        }
        // Ignore if `:game` just started within the last 1.2 seconds
        if (System.currentTimeMillis() - marker.startedAtMs < 1200L) return

        markerFile.delete()
        viewModelScope.launch {
            val runtimeLog = File(marker.logPath)
            val mcLatestLog = File(runtimeLog.parentFile, "latest.log")
            val instanceDir = runtimeLog.parentFile?.parentFile
            val crashReportsDir = File(instanceDir, "crash-reports")
            val newestCrashReport = crashReportsDir
                .takeIf { it.isDirectory }
                ?.listFiles { f -> f.isFile && f.name.startsWith("crash-") && f.name.endsWith(".txt") }
                ?.filter { it.lastModified() >= marker.startedAtMs - 5_000L }
                ?.maxByOrNull { it.lastModified() }
            val newestHsErr = instanceDir
                ?.takeIf { it.isDirectory }
                ?.listFiles { f -> f.isFile && f.name.startsWith("hs_err_pid") && f.name.endsWith(".log") }
                ?.filter { it.lastModified() >= marker.startedAtMs - 5_000L }
                ?.maxByOrNull { it.lastModified() }

            val runtimeTail = if (runtimeLog.isFile) runtimeLog.readLines().takeLast(90).joinToString("\n") else ""
            val latestTail = if (mcLatestLog.isFile) mcLatestLog.readLines().takeLast(60).joinToString("\n") else ""

            // Detect clean Minecraft "Quit Game" exit so we NEVER falsely pop up the Crash Modal!
            val cleanMinecraftStop = newestCrashReport == null &&
                newestHsErr == null &&
                (latestTail.contains("Stopping!") || runtimeTail.contains("Stopping!")) &&
                !runtimeTail.contains("#@!@# Game crashed!") &&
                !latestTail.contains("#@!@# Game crashed!") &&
                !runtimeTail.contains("Incompatible mods found!") &&
                !runtimeTail.contains("SIGSEGV")

            if (cleanMinecraftStop) {
                _state.update {
                    it.copy(
                        consoleLines = (it.consoleLines + "[GoLauncherMobile] ${marker.profileName} exited cleanly.").takeLast(120)
                    )
                }
                return@launch
            }

            val combinedLog = buildString {
                if (newestHsErr != null) {
                    appendLine("=== HotSpot Native Crash (${newestHsErr.name}) ===")
                    appendLine(newestHsErr.readLines().take(65).joinToString("\n"))
                    appendLine()
                }
                if (newestCrashReport != null) {
                    appendLine("=== Minecraft Crash Report (${newestCrashReport.name}) ===")
                    appendLine(newestCrashReport.readLines().take(90).joinToString("\n"))
                    appendLine()
                }
                if (runtimeTail.isNotBlank()) {
                    appendLine("=== GoLauncher Native & JVM Log ===")
                    appendLine(runtimeTail)
                }
                if (latestTail.isNotBlank()) {
                    appendLine("\n=== Minecraft latest.log ===")
                    appendLine(latestTail)
                }
            }.ifBlank { "The ':game' process exited without writing log output." }

            val advice = RustCoreBridge.call<CrashReportAdvice>(
                "analyze_crash",
                buildJsonObject {
                    put("profileId", marker.profileId)
                    put("exitCode", 1)
                    put("logs", combinedLog)
                }
            ).getOrNull()

            _state.update {
                it.copy(
                    lastCrash = advice,
                    lastCrashLogText = combinedLog,
                    crashModalOpen = true,
                    consoleLines = (it.consoleLines + combinedLog.lines().takeLast(25)).takeLast(120)
                )
            }
        }
    }

    // Unified Content Hub Search & Install
    fun updateAddSearchFilter(query: String? = null, contentType: String? = null, source: String? = null) {
        _state.update {
            it.copy(
                addQuery = query ?: it.addQuery,
                addContentType = contentType ?: it.addContentType,
                addSourceFilter = source ?: it.addSourceFilter
            )
        }
    }

    fun searchHubForInstallation() {
        val s = _state.value
        val prof = s.profiles.find { it.id == s.openInstallationId } ?: return
        viewModelScope.launch {
            _state.update { it.copy(addLoading = true) }
            RustCoreBridge.call<List<UnifiedSearchItem>>(
                "search_hub",
                buildJsonObject {
                    put("query", s.addQuery)
                    put("contentType", s.addContentType)
                    put("gameVersion", prof.gameVersion)
                    if (s.addContentType == "mod") put("loader", prof.loader)
                    put("sourceFilter", s.addSourceFilter)
                }
            ).onSuccess { res ->
                _state.update { it.copy(addResults = res, addLoading = false) }
            }.onFailure { err ->
                _state.update { it.copy(addLoading = false) }
                showToast("Search error: ${err.message}")
            }
        }
    }

    fun installHubItemToOpenProfile(item: UnifiedSearchItem) {
        val pid = _state.value.openInstallationId ?: return
        val chosen = item.sources.firstOrNull() ?: return
        val fallbacks = item.sources.drop(1).map {
            JsonArray(listOf(JsonPrimitive(it.source), JsonPrimitive(it.projectId)))
        }

        viewModelScope.launch {
            _state.update { it.copy(installingIds = it.installingIds + item.unifiedId) }
            startProgressPolling()
            RustCoreBridge.call<List<InstalledContent>>(
                "install_hub_item",
                buildJsonObject {
                    put("profileId", pid)
                    put("source", chosen.source)
                    put("projectId", chosen.projectId)
                    put("fallbackSources", JsonArray(fallbacks))
                    put("contentType", item.contentType)
                }
            ).onSuccess {
                refreshProfiles()
                refreshOpenInstallationData()
                showToast("Installed \"${item.title}\"!")
            }.onFailure { err ->
                showToast("Install failed: ${err.message}")
            }
            _state.update { it.copy(installingIds = it.installingIds - item.unifiedId) }
        }
    }

    fun toggleContent(itemId: String, enabled: Boolean) {
        val pid = _state.value.openInstallationId ?: return
        viewModelScope.launch {
            RustCoreBridge.call<Boolean>(
                "toggle_profile_content",
                buildJsonObject {
                    put("profileId", pid)
                    put("itemId", itemId)
                    put("enabled", enabled)
                }
            ).onSuccess { refreshOpenInstallationData() }
        }
    }

    fun deleteContent(itemId: String) {
        val pid = _state.value.openInstallationId ?: return
        viewModelScope.launch {
            RustCoreBridge.call<Boolean>(
                "delete_profile_content",
                buildJsonObject {
                    put("profileId", pid)
                    put("itemId", itemId)
                }
            ).onSuccess {
                refreshProfiles()
                refreshOpenInstallationData()
            }
        }
    }

    fun addServerToOpenProfile(name: String, address: String) {
        val pid = _state.value.openInstallationId ?: return
        val next = _state.value.servers + SavedServerEntry(name.ifBlank { address }, address.trim())
        viewModelScope.launch {
            RustCoreBridge.call<List<SavedServerEntry>>(
                "save_profile_servers",
                buildJsonObject {
                    put("profileId", pid)
                    put("servers", RustCoreBridge.json.encodeToJsonElement(next))
                }
            ).onSuccess { list -> _state.update { it.copy(servers = list) } }
        }
    }

    // Modpacks Browser + Version Picker
    fun updateModpackFilter(query: String? = null, loader: String? = null) {
        _state.update {
            it.copy(
                modpackQuery = query ?: it.modpackQuery,
                modpackLoaderFilter = loader ?: it.modpackLoaderFilter
            )
        }
    }

    fun searchModpacks() {
        val s = _state.value
        viewModelScope.launch {
            _state.update { it.copy(modpackLoading = true) }
            RustCoreBridge.call<List<UnifiedSearchItem>>(
                "search_hub",
                buildJsonObject {
                    put("query", s.modpackQuery)
                    put("contentType", "modpack")
                    if (s.modpackLoaderFilter != "all") put("loader", s.modpackLoaderFilter)
                    put("sourceFilter", "all")
                }
            ).onSuccess { res ->
                _state.update { it.copy(modpackResults = res, modpackLoading = false) }
            }.onFailure { err ->
                _state.update { it.copy(modpackLoading = false) }
                showToast(err.message ?: "Modpack search failed")
            }
        }
    }

    suspend fun fetchModpackVersions(source: String, projectId: String): List<ModpackVersionEntry> {
        return RustCoreBridge.call<List<ModpackVersionEntry>>(
            "get_modpack_versions",
            buildJsonObject {
                put("source", source)
                put("projectId", projectId)
            }
        ).getOrDefault(emptyList())
    }

    fun installModpackVersion(item: UnifiedSearchItem, ver: ModpackVersionEntry, customName: String?) {
        viewModelScope.launch {
            _state.update { it.copy(isBusyTask = true, installingIds = it.installingIds + item.unifiedId) }
            startProgressPolling()
            RustCoreBridge.call<GameProfile>(
                "install_specific_modpack_version",
                buildJsonObject {
                    put("title", item.title)
                    put("fileName", ver.fileName)
                    put("downloadUrl", ver.downloadUrl)
                    if (ver.sha512 != null) put("sha512", ver.sha512)
                    if (item.iconUrl != null) put("iconUrl", item.iconUrl)
                    if (!customName.isNullOrBlank()) put("customName", customName)
                }
            ).onSuccess { created ->
                refreshProfiles()
                openInstallation(created.id, InstallationTab.MODS)
                showToast("Installed modpack \"${created.name}\"!")
            }.onFailure { err ->
                showToast("Modpack install failed: ${err.message}")
            }
            _state.update {
                it.copy(isBusyTask = false, installingIds = it.installingIds - item.unifiedId)
            }
        }
    }

    // Accounts (1-Click Microsoft Popup + Offline)
    fun startMicrosoftSignIn() {
        viewModelScope.launch {
            RustCoreBridge.call<String>("get_microsoft_login_url").onSuccess { url ->
                _state.update { it.copy(microsoftLoginUrl = url) }
            }
        }
    }

    fun dismissMicrosoftSignIn() {
        _state.update { it.copy(microsoftLoginUrl = null) }
    }

    fun completeMicrosoftSignIn(redirectUrl: String) {
        _state.update { it.copy(microsoftLoginUrl = null) }
        viewModelScope.launch {
            RustCoreBridge.call<PlayerAccount>(
                "complete_microsoft_login",
                buildJsonObject { put("redirectUrl", redirectUrl) }
            ).onSuccess { acc ->
                reloadAccounts()
                showToast("Signed in with Microsoft as \"${acc.username}\"!")
            }.onFailure { err ->
                showToast("Microsoft sign-in failed: ${err.message}")
            }
        }
    }

    fun addOfflineAccount(username: String) {
        viewModelScope.launch {
            RustCoreBridge.call<PlayerAccount>(
                "add_offline_account",
                buildJsonObject { put("username", username) }
            ).onSuccess { acc ->
                reloadAccounts()
                showToast("Active offline account: ${acc.username}")
            }.onFailure { showToast(it.message ?: "Invalid username") }
        }
    }

    fun switchAccount(id: String) {
        viewModelScope.launch {
            RustCoreBridge.call<Boolean>("set_active_account", buildJsonObject { put("id", id) })
                .onSuccess { reloadAccounts() }
        }
    }

    fun removeAccount(id: String) {
        viewModelScope.launch {
            RustCoreBridge.call<Boolean>("remove_account", buildJsonObject { put("id", id) })
                .onSuccess { reloadAccounts() }
        }
    }

    private suspend fun reloadAccounts() {
        RustCoreBridge.call<List<PlayerAccount>>("list_accounts").onSuccess { accs ->
            _state.update { it.copy(accounts = accs) }
        }
    }

    // ARM64 OpenJDK Runtime Installer (Java 8 / 17 / 21 / 25)
    fun refreshJavaRuntimes() {
        viewModelScope.launch {
            RustCoreBridge.call<List<JavaRuntimeStatus>>("list_java_runtimes").onSuccess { list ->
                _state.update { it.copy(javaRuntimes = list) }
            }
        }
    }

    fun installJavaRuntime(major: Int, forceReinstall: Boolean = false) {
        if (_state.value.installingJavaMajor != null) return
        viewModelScope.launch {
            _state.update { it.copy(isBusyTask = true, installingJavaMajor = major) }
            startProgressPolling()
            RustCoreBridge.call<List<JavaRuntimeStatus>>(
                "install_java_runtime",
                buildJsonObject {
                    put("major", major)
                    put("forceReinstall", forceReinstall)
                }
            ).onSuccess { list ->
                _state.update {
                    it.copy(
                        javaRuntimes = list,
                        isBusyTask = false,
                        installingJavaMajor = null,
                        consoleLines = it.consoleLines + "[JavaInstaller] ARM64 OpenJDK $major installed & verified."
                    )
                }
                showToast("ARM64 OpenJDK $major is installed & ready!")
            }.onFailure { err ->
                _state.update { it.copy(isBusyTask = false, installingJavaMajor = null) }
                showToast("Java $major install failed: ${err.message}")
            }
        }
    }

    fun installAllMissingJavaRuntimes() {
        if (_state.value.installingJavaMajor != null) return
        val missing = _state.value.javaRuntimes.filter { !it.installed }.map { it.major }
        if (missing.isEmpty()) {
            showToast("All ARM64 Java runtimes are already installed!")
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isBusyTask = true) }
            for (major in missing) {
                _state.update { it.copy(installingJavaMajor = major) }
                startProgressPolling()
                val res = RustCoreBridge.call<List<JavaRuntimeStatus>>(
                    "install_java_runtime",
                    buildJsonObject {
                        put("major", major)
                        put("forceReinstall", false)
                    }
                )
                res.onSuccess { list ->
                    _state.update {
                        it.copy(
                            javaRuntimes = list,
                            consoleLines = it.consoleLines + "[JavaInstaller] ARM64 OpenJDK $major installed & verified."
                        )
                    }
                }.onFailure { err ->
                    _state.update { it.copy(isBusyTask = false, installingJavaMajor = null) }
                    showToast("Java $major install failed: ${err.message}")
                    return@launch
                }
            }
            _state.update { it.copy(isBusyTask = false, installingJavaMajor = null) }
            showToast("Installed ${missing.size} ARM64 OpenJDK runtimes!")
        }
    }

    fun removeJavaRuntime(major: Int) {
        if (_state.value.installingJavaMajor != null) return
        viewModelScope.launch {
            RustCoreBridge.call<List<JavaRuntimeStatus>>(
                "remove_java_runtime",
                buildJsonObject { put("major", major) }
            ).onSuccess { list ->
                _state.update {
                    it.copy(
                        javaRuntimes = list,
                        consoleLines = it.consoleLines + "[JavaInstaller] Removed ARM64 OpenJDK $major."
                    )
                }
                showToast("Removed ARM64 OpenJDK $major")
            }.onFailure { err ->
                showToast("Remove failed: ${err.message}")
            }
        }
    }

    // Settings
    fun saveSettings(next: MobileLauncherSettings) {
        viewModelScope.launch {
            RustCoreBridge.call<Boolean>(
                "save_settings",
                buildJsonObject {
                    put("settings", RustCoreBridge.json.encodeToJsonElement(next))
                }
            ).onSuccess {
                _state.update { it.copy(settings = next) }
                showToast("Settings saved!")
            }.onFailure { showToast(it.message ?: "Save failed") }
        }
    }

    // GoSync Cross-Platform (PC <-> Mobile & Mobile <-> Mobile)
    fun hostProfileOnLan(profileId: String) {
        viewModelScope.launch {
            RustCoreBridge.call<GoSyncLanHostResult>(
                "host_gosync_lan",
                buildJsonObject { put("profileId", profileId) }
            ).onSuccess { res ->
                val ip = _state.value.localLanIp
                showToast("Hosting GoSync on Wi-Fi: http://$ip:${res.port}/gosync (active for 2 min)")
            }.onFailure { showToast(it.message ?: "LAN host failed") }
        }
    }

    fun exportGoSyncManifestFile(profileId: String) {
        viewModelScope.launch {
            RustCoreBridge.call<GoSyncExportResult>(
                "export_gosync_manifest",
                buildJsonObject { put("profileId", profileId) }
            ).onSuccess { res ->
                showToast("Exported GoSync manifest: ${res.filePath}")
            }.onFailure { showToast(it.message ?: "Export failed") }
        }
    }

    fun pullProfileFromLanPeer(peerHost: String) {
        if (peerHost.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(isBusyTask = true) }
            startProgressPolling()
            RustCoreBridge.call<GameProfile>(
                "pull_gosync_lan",
                buildJsonObject { put("peerHost", peerHost.trim()) }
            ).onSuccess { synced ->
                refreshProfiles()
                openInstallation(synced.id, InstallationTab.MODS)
                showToast("GoSync pulled \"${synced.name}\" successfully!")
            }.onFailure { err ->
                showToast("GoSync pull failed: ${err.message}")
            }
            _state.update { it.copy(isBusyTask = false) }
        }
    }

    // 1-Click GitHub `.apk` Self-Updater!
    fun loadGoogleDriveStatus() {
        viewModelScope.launch {
            // Also finish any pending Google OAuth code now that GoLauncher is in the foreground!
            val status = RustCoreBridge.call<GoogleDriveStatus>("google_drive_finish_pending_auth").getOrNull()
                ?: RustCoreBridge.call<GoogleDriveStatus>("google_drive_get_status").getOrNull()
                ?: return@launch
            _state.update { it.copy(googleDriveStatus = status, cloudError = status.authError) }
            if (status.connected) {
                refreshCloudInstallations(silent = true)
            }
        }
    }

    fun signInGoogleDrive() {
        if (_state.value.cloudSigningIn) return
        viewModelScope.launch {
            _state.update { it.copy(cloudSigningIn = true, cloudError = null) }
            RustCoreBridge.call<GoogleDriveAuthStart>("google_drive_start_auth").onSuccess { start ->
                val ctx = getApplication<Application>()
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(start.authUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(intent)
                }.onFailure { err ->
                    _state.update { it.copy(cloudSigningIn = false, cloudError = "Unable to open browser: ${err.message}") }
                    return@launch
                }

                // Poll and exchange pending OAuth code once GoLauncher returns to foreground!
                for (attempt in 0 until 150) {
                    delay(1200)
                    val st = RustCoreBridge.call<GoogleDriveStatus>("google_drive_finish_pending_auth").getOrNull()
                        ?: RustCoreBridge.call<GoogleDriveStatus>("google_drive_get_status").getOrNull()
                    if (st != null && st.connected) {
                        _state.update {
                            it.copy(
                                googleDriveStatus = st,
                                cloudSigningIn = false,
                                cloudError = null
                            )
                        }
                        showToast("Connected Google Drive (${st.email ?: "Signed in"})!")
                        refreshCloudInstallations(silent = true)
                        return@launch
                    }
                    if (!st?.authError.isNullOrBlank()) {
                        _state.update {
                            it.copy(
                                googleDriveStatus = st!!,
                                cloudSigningIn = false,
                                cloudError = st.authError
                            )
                        }
                        showToast("Google Sign-In failed: ${st.authError}")
                        return@launch
                    }
                }
                _state.update { it.copy(cloudSigningIn = false) }
            }.onFailure { err ->
                _state.update { it.copy(cloudSigningIn = false, cloudError = err.message) }
                showToast("Google Sign-In error: ${err.message}")
            }
        }
    }

    fun signOutGoogleDrive() {
        viewModelScope.launch {
            RustCoreBridge.call<GoogleDriveStatus>("google_drive_sign_out").onSuccess { status ->
                _state.update {
                    it.copy(
                        googleDriveStatus = status,
                        cloudInstallations = emptyList(),
                        cloudError = null
                    )
                }
                showToast("Disconnected from Google Drive")
            }
        }
    }

    fun refreshCloudInstallations(silent: Boolean = false) {
        viewModelScope.launch {
            _state.update { it.copy(cloudLoading = true, cloudError = null) }
            RustCoreBridge.call<List<CloudInstallationEntry>>("google_drive_list").onSuccess { list ->
                _state.update {
                    it.copy(
                        cloudInstallations = list,
                        cloudLoading = false,
                        cloudError = null
                    )
                }
                if (!silent) showToast("Synced ${list.size} installation(s) from Google Drive")
            }.onFailure { err ->
                _state.update { it.copy(cloudLoading = false, cloudError = err.message) }
                if (!silent) showToast("Drive sync failed: ${err.message}")
            }
        }
    }

    fun uploadInstallationToDrive(profileId: String, includeWorlds: Boolean) {
        if (_state.value.cloudBusyId != null) return
        viewModelScope.launch {
            _state.update { it.copy(cloudBusyId = profileId, cloudError = null, isBusyTask = true) }
            startProgressPolling()
            RustCoreBridge.call<CloudInstallationEntry>(
                "google_drive_upload",
                buildJsonObject {
                    put("profileId", profileId)
                    put("includeWorlds", includeWorlds)
                }
            ).onSuccess { entry ->
                _state.update { s ->
                    s.copy(
                        cloudBusyId = null,
                        isBusyTask = false,
                        cloudError = null,
                        cloudInstallations = listOf(entry) + s.cloudInstallations.filter {
                            it.syncUuid != entry.syncUuid && it.fileId != entry.fileId
                        }
                    )
                }
                showToast("Uploaded '${entry.profileName}' to Google Drive!")
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        cloudBusyId = null,
                        isBusyTask = false,
                        cloudError = err.message
                    )
                }
                showToast("Upload failed: ${err.message}")
            }
        }
    }

    fun downloadInstallationFromDrive(fileId: String) {
        if (_state.value.cloudBusyId != null) return
        viewModelScope.launch {
            _state.update { it.copy(cloudBusyId = fileId, cloudError = null, isBusyTask = true) }
            startProgressPolling()
            RustCoreBridge.call<GameProfile>(
                "google_drive_download",
                buildJsonObject { put("fileId", fileId) }
            ).onSuccess { prof ->
                val list = RustCoreBridge.call<List<GameProfile>>("list_profiles")
                    .getOrDefault(_state.value.profiles)
                _state.update {
                    it.copy(
                        profiles = list,
                        cloudBusyId = null,
                        isBusyTask = false,
                        cloudError = null
                    )
                }
                showToast("Downloaded '${prof.name}' from Google Drive!")
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        cloudBusyId = null,
                        isBusyTask = false,
                        cloudError = err.message
                    )
                }
                showToast("Download failed: ${err.message}")
            }
        }
    }

    fun deleteCloudInstallation(fileId: String) {
        if (_state.value.cloudBusyId != null) return
        viewModelScope.launch {
            _state.update { it.copy(cloudBusyId = fileId, cloudError = null) }
            RustCoreBridge.call<Boolean>(
                "google_drive_delete",
                buildJsonObject { put("fileId", fileId) }
            ).onSuccess {
                _state.update { s ->
                    s.copy(
                        cloudBusyId = null,
                        cloudInstallations = s.cloudInstallations.filter { it.fileId != fileId }
                    )
                }
                showToast("Deleted cloud backup from Google Drive")
            }.onFailure { err ->
                _state.update { it.copy(cloudBusyId = null, cloudError = err.message) }
                showToast("Delete failed: ${err.message}")
            }
        }
    }

    fun setUpdateModalOpen(open: Boolean) {
        _state.update { it.copy(updateModalOpen = open) }
    }

    fun checkMobileUpdate(silent: Boolean = false) {
        if (_state.value.checkingUpdate) return
        viewModelScope.launch {
            _state.update { it.copy(checkingUpdate = true) }
            RustCoreBridge.call<MobileUpdateInfo>("check_mobile_update").onSuccess { info ->
                _state.update {
                    it.copy(
                        updateInfo = info,
                        checkingUpdate = false,
                        updateModalOpen = if (info.hasUpdate) true else it.updateModalOpen
                    )
                }
                if (info.hasUpdate) {
                    showToast("GoLauncher Mobile v${info.latestVersion} is ready!")
                } else if (!silent) {
                    showToast("GoLauncher Mobile v${info.currentVersion} is up to date!")
                }
            }.onFailure { err ->
                _state.update { it.copy(checkingUpdate = false) }
                if (!silent) showToast("Update check failed: ${err.message}")
            }
        }
    }

    fun downloadAndInstallApkUpdate() {
        val info = _state.value.updateInfo ?: return
        val url = info.apkDownloadUrl ?: return
        val name = info.assetName ?: "GoLauncher-Mobile-update.apk"
        viewModelScope.launch {
            _state.update { it.copy(isBusyTask = true) }
            startProgressPolling()
            RustCoreBridge.call<String>(
                "download_mobile_update",
                buildJsonObject {
                    put("downloadUrl", url)
                    put("assetName", name)
                }
            ).onSuccess { apkPath ->
                _state.update { it.copy(isBusyTask = false, updateModalOpen = false) }
                val ctx = getApplication<Application>()
                val apkFile = File(apkPath)
                val uri = FileProvider.getUriForFile(
                    ctx,
                    "${ctx.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                ctx.startActivity(installIntent)
            }.onFailure { err ->
                _state.update { it.copy(isBusyTask = false) }
                showToast("APK update failed: ${err.message}")
            }
        }
    }

    private fun detectLanIpv4(): String {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            for (nif in ifaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    val host = addr.hostAddress ?: continue
                    if (!addr.isLoopbackAddress && host.indexOf(':') < 0) {
                        return host
                    }
                }
            }
            "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }
}
