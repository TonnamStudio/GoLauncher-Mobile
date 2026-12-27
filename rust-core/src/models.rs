use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum ModLoaderType {
    Vanilla,
    Fabric,
    Quilt,
    Neoforge,
    Forge,
}

impl ModLoaderType {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Vanilla => "vanilla",
            Self::Fabric => "fabric",
            Self::Quilt => "quilt",
            Self::Neoforge => "neoforge",
            Self::Forge => "forge",
        }
    }

    pub fn from_str_lossy(s: &str) -> Self {
        match s.to_lowercase().as_str() {
            "fabric" => Self::Fabric,
            "quilt" => Self::Quilt,
            "neoforge" => Self::Neoforge,
            "forge" => Self::Forge,
            _ => Self::Vanilla,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum ContentType {
    Mod,
    Modpack,
    ResourcePack,
    Shader,
    World,
    Datapack,
}

impl ContentType {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Mod => "mod",
            Self::Modpack => "modpack",
            Self::ResourcePack => "resourcepack",
            Self::Shader => "shader",
            Self::World => "world",
            Self::Datapack => "datapack",
        }
    }

    pub fn from_str_lossy(s: &str) -> Self {
        match s.to_lowercase().as_str() {
            "modpack" => Self::Modpack,
            "resourcepack" => Self::ResourcePack,
            "shader" => Self::Shader,
            "world" => Self::World,
            "datapack" => Self::Datapack,
            _ => Self::Mod,
        }
    }

    pub fn target_subfolder(&self) -> &'static str {
        match self {
            Self::Mod => "mods",
            Self::ResourcePack => "resourcepacks",
            Self::Shader => "shaderpacks",
            Self::World => "saves",
            Self::Datapack => "datapacks",
            Self::Modpack => "",
        }
    }
}

/// Mobile Renderer Backends engineered to outperform legacy GL wrappers:
/// - `mobileglues`: MobileGlues GLES 3.2 + MultiDraw Indirect / Compute Shader (Best for Sodium 0.6+ & Shaders)
/// - `turnip_zink`: Mesa Turnip + Zink Vulkan 1.3 Driver (Peak throughput on Snapdragon Adreno 6xx/7xx/8xx)
/// - `ltw`: LightThinWrapper Zero-Copy UBO GLES 3.x (High stability & speed on Mali / Immortalis / Xclipse)
/// - `holy_gl4es`: GL 2.1 Ultra-Low-Overhead Fast Path (Best for Legacy 1.8.9 - 1.16.5)
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GameProfile {
    pub id: String,
    pub sync_uuid: String,
    pub sync_revision: u64,
    pub name: String,
    pub slug: String,
    pub game_version: String,
    pub loader: ModLoaderType,
    pub loader_version: Option<String>,
    pub icon: Option<String>,
    pub memory_mb: u32,
    pub renderer_backend: String,
    pub resolution_scale: u32, // 50..=100 (%)
    pub gc_mode: String,       // "auto" | "zgc_gen" | "g1gc_mobile"
    pub jvm_args: Option<String>,
    pub last_played: Option<String>,
    pub created_at: String,
    pub playtime_seconds: u64,
    pub sort_order: i64,
    pub mod_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayerAccount {
    pub id: String,
    pub username: String,
    pub uuid: String,
    pub account_type: String, // "microsoft" | "offline"
    pub access_token: Option<String>,
    pub refresh_token: Option<String>,
    pub expires_at: Option<i64>,
    pub skin_url: Option<String>,
    pub is_active: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledContent {
    pub id: String,
    pub profile_id: String,
    pub content_type: ContentType,
    pub name: String,
    pub file_name: String,
    pub version_name: String,
    pub source: String,
    pub source_project_id: Option<String>,
    pub source_version_id: Option<String>,
    pub download_url: Option<String>,
    pub sha512: Option<String>,
    pub murmur2: Option<u32>,
    pub icon_url: Option<String>,
    pub author: Option<String>,
    pub modified_at: Option<String>,
    pub enabled: bool,
    pub has_update: bool,
    pub latest_version_id: Option<String>,
    pub latest_version_name: Option<String>,
    pub latest_source: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ModpackVersionEntry {
    pub version_id: String,
    pub name: String,
    pub version_number: String,
    pub release_type: String,
    pub game_versions: Vec<String>,
    pub loaders: Vec<String>,
    pub published_at: String,
    pub file_name: String,
    pub download_url: String,
    pub sha512: Option<String>,
    pub source: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectGalleryImage {
    pub url: String,
    pub title: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectDetailsInfo {
    pub project_id: String,
    pub source: String,
    pub title: String,
    pub author: String,
    pub summary: String,
    pub body: String,
    pub icon_url: Option<String>,
    pub web_url: Option<String>,
    pub downloads: u64,
    pub categories: Vec<String>,
    pub gallery: Vec<ProjectGalleryImage>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SourceMatch {
    pub source: String,
    pub project_id: String,
    pub slug: String,
    pub url: Option<String>,
    pub downloads: u64,
    pub latest_version_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UnifiedSearchItem {
    pub unified_id: String,
    pub title: String,
    pub slug: String,
    pub author: String,
    pub description: String,
    pub icon_url: Option<String>,
    pub content_type: ContentType,
    pub total_downloads: u64,
    pub categories: Vec<String>,
    pub loaders: Vec<String>,
    pub game_versions: Vec<String>,
    pub sources: Vec<SourceMatch>,
    pub primary_source: String,
    pub updated_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MobileLauncherSettings {
    pub default_memory_mb: u32,
    pub max_concurrent_downloads: usize,
    pub default_renderer: String,      // "auto" | "mobileglues" | "turnip_zink" | "ltw" | "holy_gl4es"
    pub default_resolution_scale: u32, // 50..=100
    pub kill_launcher_on_boot: bool,   // Terminates UI process to save 300-450 MB RAM!
    pub pin_performance_cores: bool,   // Pins render & server threads to ARM64 big/Prime cores!
    pub sustained_performance_mode: bool,
    pub gyro_aim_enabled: bool,
    pub touch_hud_opacity: u32,        // 20..=100
    pub touch_hud_scale: u32,          // 70..=150
    pub curseforge_api_key: String,
    pub auto_install_dependencies: bool,
    pub custom_jvm_args: String,
    pub gosync_device_name: String,
    pub gosync_lan_port: u16,
    pub data_dir: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadProgressEvent {
    pub task_id: String,
    pub title: String,
    pub stage: String,
    pub completed: usize,
    pub total: usize,
    pub percent: f32,
    pub speed_mbps: f32,
    pub finished: bool,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MinecraftVersionEntry {
    pub id: String,
    pub version_type: String,
    pub release_time: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuickPlayTarget {
    pub kind: String, // "world" | "server"
    pub value: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GpuAutoTuneRecommendation {
    pub gpu_vendor: String,
    pub recommended_renderer: String,
    pub recommended_resolution_scale: u32,
    pub recommended_gc_mode: String,
    pub recommended_memory_mb: u32,
    pub reason: String,
}

/// Complete launch specification passed to the isolated `:game` NDK/OpenJDK process!
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MobileLaunchSpec {
    pub profile_id: String,
    pub profile_name: String,
    pub game_version: String,
    pub loader: String,
    pub game_dir: String,
    pub required_java_major: u32,
    pub java_home_dir: String,
    pub lwjgl_version: String,
    pub renderer_backend: String,
    pub renderer_env: Vec<(String, String)>,
    pub resolution_scale: u32,
    pub pin_performance_cores: bool,
    pub kill_launcher_on_boot: bool,
    pub main_class: String,
    pub classpath: String,
    pub jvm_args: Vec<String>,
    pub game_args: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CrashReportAdvice {
    pub profile_id: String,
    pub exit_code: i32,
    pub summary: String,
    pub detail: String,
    pub suggested_mod_query: Option<String>,
    pub suggested_action: Option<String>,
}

/// Portable Cross-Platform Sync Manifest shared between GoLauncher PC & GoLauncher Mobile (`GoSync`)!
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GoSyncManifest {
    pub schema_version: u32,
    pub sync_uuid: String,
    pub revision: u64,
    pub exported_at: String,
    pub origin_platform: String, // "android-arm64" | "windows-x64"
    pub origin_device: String,
    pub profile_name: String,
    pub game_version: String,
    pub loader: ModLoaderType,
    pub loader_version: Option<String>,
    pub icon: Option<String>,
    pub items: Vec<GoSyncItemEntry>,
    pub servers: Vec<SavedServerEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GoSyncItemEntry {
    pub content_type: ContentType,
    pub name: String,
    pub file_name: String,
    pub version_name: String,
    pub source: String,
    pub source_project_id: Option<String>,
    pub source_version_id: Option<String>,
    pub download_url: Option<String>,
    pub sha512: Option<String>,
    pub murmur2: Option<u32>,
    pub icon_url: Option<String>,
    pub author: Option<String>,
    pub enabled: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SavedServerEntry {
    pub name: String,
    pub address: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldSaveEntry {
    pub folder_name: String,
    pub display_name: String,
    pub icon_data_url: Option<String>,
    pub modified_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScreenshotEntry {
    pub file_name: String,
    pub file_path: String,
    pub data_url: String,
    pub modified_at: String,
    pub size_kb: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MobileUpdateInfo {
    pub current_version: String,
    pub latest_version: String,
    pub has_update: bool,
    pub release_title: String,
    pub release_notes: String,
    pub published_at: String,
    pub html_url: String,
    pub apk_download_url: Option<String>,
    pub asset_name: Option<String>,
    pub repo: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct JavaRuntimeStatus {
    pub major: u32,
    pub label: String,
    pub subtitle: String,
    pub installed: bool,
    pub archive_size_mb: u32,
    pub install_dir: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GoogleDriveStatus {
    pub connected: bool,
    pub email: Option<String>,
    pub name: Option<String>,
    pub avatar_url: Option<String>,
    pub auth_error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CloudInstallationEntry {
    pub file_id: String,
    pub sync_uuid: String,
    pub profile_name: String,
    pub game_version: String,
    pub loader: String,
    pub loader_version: Option<String>,
    pub mod_count: usize,
    pub has_worlds: bool,
    pub origin_platform: String,
    pub origin_device: String,
    pub revision: u64,
    pub size_bytes: u64,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GoSyncCloudItem {
    pub content_type: ContentType,
    pub name: String,
    pub file_name: String,
    pub version_name: String,
    pub source: String,
    pub source_project_id: Option<String>,
    pub source_version_id: Option<String>,
    pub sha512: Option<String>,
    pub murmur2: Option<u32>,
    pub icon_url: Option<String>,
    pub author: Option<String>,
    pub enabled: bool,
    pub bundled_in_zip: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GoSyncCloudManifest {
    pub schema_version: u32,
    pub sync_uuid: String,
    pub revision: u64,
    pub exported_at: String,
    pub origin_platform: String,
    pub origin_device: String,
    pub profile_name: String,
    pub game_version: String,
    pub loader: ModLoaderType,
    pub loader_version: Option<String>,
    pub icon: Option<String>,
    pub include_worlds: bool,
    pub items: Vec<GoSyncCloudItem>,
    pub servers: Vec<SavedServerEntry>,
}
