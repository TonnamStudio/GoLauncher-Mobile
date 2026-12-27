package com.tonnamstudio.golauncher.core

import kotlinx.serialization.Serializable

@Serializable
data class CoreEnvelope<T>(
    val ok: Boolean,
    val data: T? = null,
    val error: String? = null
)

@Serializable
data class GameProfile(
    val id: String,
    val syncUuid: String,
    val syncRevision: Long = 1,
    val name: String,
    val slug: String,
    val gameVersion: String,
    val loader: String,
    val loaderVersion: String? = null,
    val icon: String? = null,
    val memoryMb: Int = 3072,
    val rendererBackend: String = "auto",
    val resolutionScale: Int = 85,
    val gcMode: String = "auto",
    val jvmArgs: String? = null,
    val lastPlayed: String? = null,
    val createdAt: String = "",
    val playtimeSeconds: Long = 0,
    val sortOrder: Long = 0,
    val modCount: Int = 0
)

@Serializable
data class PlayerAccount(
    val id: String,
    val username: String,
    val uuid: String,
    val accountType: String,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiresAt: Long? = null,
    val skinUrl: String? = null,
    val isActive: Boolean = false
)

@Serializable
data class InstalledContent(
    val id: String,
    val profileId: String,
    val contentType: String,
    val name: String,
    val fileName: String,
    val versionName: String,
    val source: String,
    val sourceProjectId: String? = null,
    val sourceVersionId: String? = null,
    val downloadUrl: String? = null,
    val sha512: String? = null,
    val murmur2: Long? = null,
    val iconUrl: String? = null,
    val author: String? = null,
    val modifiedAt: String? = null,
    val enabled: Boolean = true,
    val hasUpdate: Boolean = false,
    val latestVersionId: String? = null,
    val latestVersionName: String? = null,
    val latestSource: String? = null
)

@Serializable
data class SourceMatch(
    val source: String,
    val projectId: String,
    val slug: String,
    val url: String? = null,
    val downloads: Long = 0,
    val latestVersionId: String? = null
)

@Serializable
data class UnifiedSearchItem(
    val unifiedId: String,
    val title: String,
    val slug: String,
    val author: String,
    val description: String,
    val iconUrl: String? = null,
    val contentType: String,
    val totalDownloads: Long = 0,
    val categories: List<String> = emptyList(),
    val loaders: List<String> = emptyList(),
    val gameVersions: List<String> = emptyList(),
    val sources: List<SourceMatch> = emptyList(),
    val primarySource: String,
    val updatedAt: String? = null
)

@Serializable
data class ModpackVersionEntry(
    val versionId: String,
    val name: String,
    val versionNumber: String,
    val releaseType: String,
    val gameVersions: List<String> = emptyList(),
    val loaders: List<String> = emptyList(),
    val publishedAt: String = "",
    val fileName: String,
    val downloadUrl: String,
    val sha512: String? = null,
    val source: String
)

@Serializable
data class MobileLauncherSettings(
    val defaultMemoryMb: Int = 3072,
    val maxConcurrentDownloads: Int = 48,
    val defaultRenderer: String = "auto",
    val defaultResolutionScale: Int = 85,
    val killLauncherOnBoot: Boolean = false,
    val pinPerformanceCores: Boolean = true,
    val sustainedPerformanceMode: Boolean = true,
    val gyroAimEnabled: Boolean = false,
    val touchHudOpacity: Int = 78,
    val touchHudScale: Int = 100,
    val curseforgeApiKey: String = "",
    val autoInstallDependencies: Boolean = true,
    val customJvmArgs: String = "",
    val gosyncDeviceName: String = "GoLauncher-Android",
    val gosyncLanPort: Int = 25588,
    val dataDir: String = ""
)

@Serializable
data class DownloadProgressEvent(
    val taskId: String,
    val title: String,
    val stage: String,
    val completed: Int,
    val total: Int,
    val percent: Float,
    val speedMbps: Float,
    val finished: Boolean,
    val error: String? = null
)

@Serializable
data class MinecraftVersionEntry(
    val id: String,
    val versionType: String,
    val releaseTime: String
)

@Serializable
data class QuickPlayTarget(
    val kind: String,
    val value: String
)

@Serializable
data class GpuAutoTuneRecommendation(
    val gpuVendor: String,
    val recommendedRenderer: String,
    val recommendedResolutionScale: Int,
    val recommendedGcMode: String,
    val recommendedMemoryMb: Int,
    val reason: String
)

@Serializable
data class MobileLaunchSpec(
    val profileId: String,
    val profileName: String,
    val gameVersion: String,
    val loader: String,
    val gameDir: String,
    val requiredJavaMajor: Int,
    val javaHomeDir: String,
    val lwjglVersion: String = "3.3.3",
    val rendererBackend: String,
    val rendererEnv: List<List<String>> = emptyList(),
    val resolutionScale: Int,
    val pinPerformanceCores: Boolean,
    val killLauncherOnBoot: Boolean,
    val mainClass: String,
    val classpath: String,
    val jvmArgs: List<String>,
    val gameArgs: List<String>
)

@Serializable
data class CrashReportAdvice(
    val profileId: String,
    val exitCode: Int,
    val summary: String,
    val detail: String,
    val suggestedModQuery: String? = null,
    val suggestedAction: String? = null
)

@Serializable
data class SavedServerEntry(
    val name: String,
    val address: String
)

@Serializable
data class WorldSaveEntry(
    val folderName: String,
    val displayName: String,
    val iconDataUrl: String? = null,
    val modifiedAt: String = ""
)

@Serializable
data class ScreenshotEntry(
    val fileName: String,
    val filePath: String,
    val dataUrl: String,
    val modifiedAt: String,
    val sizeKb: Long
)

@Serializable
data class MobileUpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val hasUpdate: Boolean,
    val releaseTitle: String,
    val releaseNotes: String,
    val publishedAt: String,
    val htmlUrl: String,
    val apkDownloadUrl: String? = null,
    val assetName: String? = null,
    val repo: String
)

@Serializable
data class GoSyncExportResult(
    val filePath: String
)

@Serializable
data class GoSyncLanHostResult(
    val port: Int,
    val syncUuid: String
)

@Serializable
data class JavaRuntimeStatus(
    val major: Int,
    val label: String,
    val subtitle: String,
    val installed: Boolean,
    val archiveSizeMb: Int = 28,
    val installDir: String
)

@Serializable
data class ActiveGameSessionMarker(
    val profileId: String,
    val profileName: String,
    val logPath: String,
    val startedAtMs: Long
)

@Serializable
data class GoogleDriveStatus(
    val connected: Boolean = false,
    val email: String? = null,
    val name: String? = null,
    val avatarUrl: String? = null,
    val authError: String? = null
)

@Serializable
data class GoogleDriveAuthStart(
    val authUrl: String
)

@Serializable
data class CloudInstallationEntry(
    val fileId: String,
    val syncUuid: String,
    val profileName: String,
    val gameVersion: String,
    val loader: String,
    val loaderVersion: String? = null,
    val modCount: Int = 0,
    val hasWorlds: Boolean = false,
    val originPlatform: String = "unknown",
    val originDevice: String = "GoLauncher Device",
    val revision: Long = 1,
    val sizeBytes: Long = 0,
    val updatedAt: String = ""
)
