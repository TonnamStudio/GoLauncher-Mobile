use crate::downloader::{
    download_batch, download_single_file_with_progress, DownloadTaskItem,
};
use crate::java_runtime::{ensure_mobile_java_runtime, normalize_supported_java_major};
use crate::models::{
    CrashReportAdvice, GameProfile, MinecraftVersionEntry, MobileLaunchSpec,
    MobileLauncherSettings, ModLoaderType, PlayerAccount, QuickPlayTarget,
};
use crate::paths::LauncherPaths;
use crate::progress::ProgressHub;
use regex::Regex;
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::PathBuf;

const MOJANG_MANIFEST_URL: &str =
    "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
const FABRIC_META: &str = "https://meta.fabricmc.net/v2";
const QUILT_META: &str = "https://meta.quiltmc.org/v3";

#[derive(Deserialize)]
struct MojangManifest {
    versions: Vec<MojangEntry>,
}

#[derive(Deserialize)]
struct MojangEntry {
    id: String,
    #[serde(rename = "type")]
    version_type: String,
    url: String,
    #[serde(rename = "releaseTime")]
    release_time: String,
}

pub fn required_java_major(mc_version: &str) -> u32 {
    let v = mc_version.trim();
    if v.starts_with("26.") || v.starts_with("26w") || v.starts_with("27.") {
        return 25;
    }
    let parts: Vec<&str> = v.split(['.', '-']).collect();
    if parts.len() >= 2 {
        if let Ok(first) = parts[0].parse::<u32>() {
            if first >= 26 {
                return 25;
            }
            if first == 1 {
                if let Ok(minor) = parts[1].parse::<u32>() {
                    let patch = parts
                        .get(2)
                        .and_then(|p| p.parse::<u32>().ok())
                        .unwrap_or(0);
                    if minor >= 21 || (minor == 20 && patch >= 5) {
                        return 21;
                    }
                    if minor >= 17 {
                        return 17;
                    }
                    return 8;
                }
            }
        }
    }
    21
}

pub fn maven_to_rel_path(coords: &str) -> Option<PathBuf> {
    let (coord_part, ext) = coords.split_once('@').unwrap_or((coords, "jar"));
    let parts: Vec<&str> = coord_part.split(':').collect();
    if parts.len() < 3 {
        return None;
    }
    let group = parts[0].replace('.', "/");
    let artifact = parts[1];
    let version = parts[2];
    let classifier = parts.get(3).copied();
    let filename = if let Some(cls) = classifier {
        format!("{artifact}-{version}-{cls}.{ext}")
    } else {
        format!("{artifact}-{version}.{ext}")
    };
    let mut path = PathBuf::new();
    for seg in group.split('/') {
        path.push(seg);
    }
    path.push(artifact);
    path.push(version);
    path.push(filename);
    Some(path)
}

pub fn maven_dedup_key(coords: &str) -> String {
    let coord_part = coords.split('@').next().unwrap_or(coords);
    let parts: Vec<&str> = coord_part.split(':').collect();
    if parts.len() >= 4 {
        format!("{}:{}:{}", parts[0], parts[1], parts[3])
    } else if parts.len() >= 2 {
        format!("{}:{}", parts[0], parts[1])
    } else {
        coords.to_string()
    }
}

/// Evaluates Mojang rules for Android ARM64 (`linux` Java ecosystem, skipping desktop native DLL/SO classifiers).
pub fn evaluate_mobile_rules(rules_val: Option<&Value>) -> bool {
    let Some(rules) = rules_val.and_then(|v| v.as_array()) else {
        return true;
    };
    if rules.is_empty() {
        return true;
    }
    let mut allowed = false;
    for rule in rules {
        let action = rule
            .get("action")
            .and_then(|v| v.as_str())
            .unwrap_or("allow");
        if let Some(features) = rule.get("features").and_then(|v| v.as_object()) {
            if features.values().any(|v| v.as_bool() == Some(true)) {
                continue;
            }
        }
        let mut os_match = true;
        if let Some(os) = rule.get("os") {
            if let Some(name) = os.get("name").and_then(|v| v.as_str()) {
                if name != "linux" {
                    os_match = false;
                }
            }
            if let Some(arch) = os.get("arch").and_then(|v| v.as_str()) {
                if arch == "x86" {
                    os_match = false;
                }
            }
        }
        if os_match {
            allowed = action == "allow";
        }
    }
    allowed
}

/// Returns true if a Maven coordinate is a desktop x86/Windows/macOS native bundle that Android ARM64 does NOT need!
pub fn is_desktop_native_artifact(name: &str) -> bool {
    let low = name.to_lowercase();
    low.contains(":natives-")
        || low.contains("natives-windows")
        || low.contains("natives-macos")
        || low.contains("natives-osx")
        || low.contains("natives-linux")
        || low.contains("twitch-platform")
        || low.contains("twitch-external-platform")
}

/// Returns true if a Maven coordinate is a desktop LWJGL module that we replace with our Android-patched LWJGL3/3.4 JARs.
/// Pure-Java auxiliary LWJGL modules (lwjgl-vma, lwjgl-vulkan, lwjgl-shaderc, lwjgl-spvc, etc. required by MC 26.2+) are KEPT!
pub fn is_desktop_lwjgl_artifact(name: &str) -> bool {
    let low = name.trim().to_lowercase();
    if !low.starts_with("org.lwjgl:") {
        return false;
    }
    let artifact = low
        .strip_prefix("org.lwjgl:")
        .and_then(|rest| rest.split(':').next())
        .unwrap_or_default();
    matches!(
        artifact,
        "lwjgl"
            | "lwjgl-glfw"
            | "lwjgl-opengl"
            | "lwjgl-stb"
            | "lwjgl-openal"
            | "lwjgl-tinyfd"
            | "lwjgl-freetype"
            | "lwjgl-nanovg"
            | "lwjgl-spng"
            | "lwjgl-sdl"
            | "lwjgl-jemalloc"
    )
}

pub async fn fetch_minecraft_versions(
    client: &reqwest::Client,
    include_snapshots: bool,
) -> anyhow::Result<Vec<MinecraftVersionEntry>> {
    let manifest: MojangManifest = client
        .get(MOJANG_MANIFEST_URL)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    Ok(manifest
        .versions
        .into_iter()
        .filter(|v| include_snapshots || v.version_type == "release")
        .map(|v| MinecraftVersionEntry {
            id: v.id,
            version_type: v.version_type,
            release_time: v.release_time,
        })
        .collect())
}

pub async fn fetch_modloader_versions(
    client: &reqwest::Client,
    loader: &ModLoaderType,
    game_version: &str,
) -> anyhow::Result<Vec<String>> {
    match loader {
        ModLoaderType::Vanilla => Ok(vec![]),
        ModLoaderType::Fabric => {
            let url = format!(
                "{FABRIC_META}/versions/loader/{}",
                urlencoding::encode(game_version)
            );
            let arr: Vec<Value> = client.get(&url).send().await?.error_for_status()?.json().await?;
            Ok(arr
                .into_iter()
                .filter_map(|v| {
                    v.pointer("/loader/version")
                        .and_then(|s| s.as_str())
                        .map(|s| s.to_string())
                })
                .collect())
        }
        ModLoaderType::Quilt => {
            let url = format!(
                "{QUILT_META}/versions/loader/{}",
                urlencoding::encode(game_version)
            );
            let arr: Vec<Value> = client.get(&url).send().await?.error_for_status()?.json().await?;
            Ok(arr
                .into_iter()
                .filter_map(|v| {
                    v.pointer("/loader/version")
                        .and_then(|s| s.as_str())
                        .map(|s| s.to_string())
                })
                .collect())
        }
        ModLoaderType::Neoforge => {
            let resp: Value = client
                .get("https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/neoforge")
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            let prefix = game_version.strip_prefix("1.").unwrap_or(game_version);
            let mut list: Vec<String> = resp
                .get("versions")
                .and_then(|v| v.as_array())
                .cloned()
                .unwrap_or_default()
                .into_iter()
                .filter_map(|v| v.as_str().map(|s| s.to_string()))
                .filter(|s| s.starts_with(prefix))
                .collect();
            list.reverse();
            Ok(list)
        }
        ModLoaderType::Forge => {
            let promos: Value = client
                .get("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json")
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            let mut out = Vec::new();
            if let Some(p) = promos.get("promos").and_then(|v| v.as_object()) {
                for suffix in ["recommended", "latest"] {
                    let key = format!("{game_version}-{suffix}");
                    if let Some(v) = p.get(&key).and_then(|x| x.as_str()) {
                        if !out.contains(&v.to_string()) {
                            out.push(v.to_string());
                        }
                    }
                }
            }
            Ok(out)
        }
    }
}

pub async fn prepare_vanilla_arm64(
    progress: &ProgressHub,
    client: &reqwest::Client,
    paths: &LauncherPaths,
    mc_version: &str,
    concurrency: usize,
) -> anyhow::Result<Value> {
    let ver_dir = paths.shared_versions.join(mc_version);
    fs::create_dir_all(&ver_dir)?;
    let ver_json_path = ver_dir.join(format!("{mc_version}.json"));

    let ver_json: Value = if ver_json_path.exists() {
        serde_json::from_str(&fs::read_to_string(&ver_json_path)?)?
    } else {
        let manifest: MojangManifest = client
            .get(MOJANG_MANIFEST_URL)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        let found = manifest
            .versions
            .into_iter()
            .find(|v| v.id == mc_version)
            .ok_or_else(|| anyhow::anyhow!("Minecraft version {mc_version} not found"))?;
        let raw = client
            .get(&found.url)
            .send()
            .await?
            .error_for_status()?
            .text()
            .await?;
        fs::write(&ver_json_path, &raw)?;
        serde_json::from_str(&raw)?
    };

    // 1. Client JAR
    if let Some(client_dl) = ver_json.pointer("/downloads/client") {
        if let Some(url) = client_dl.get("url").and_then(|v| v.as_str()) {
            let jar_path = ver_dir.join(format!("{mc_version}.jar"));
            download_single_file_with_progress(
                progress,
                client,
                "mc-client",
                &format!("Minecraft {mc_version}"),
                "Downloading client.jar...",
                &DownloadTaskItem {
                    url: url.to_string(),
                    dest: jar_path,
                    sha1: client_dl
                        .get("sha1")
                        .and_then(|v| v.as_str())
                        .map(|s| s.to_string()),
                    sha512: None,
                    expected_size: client_dl.get("size").and_then(|v| v.as_u64()),
                    fast_exist_check: true,
                },
            )
            .await?;
        }
    }

    // 2. Pure-Java Libraries (skipping desktop x86/Windows/macOS native jars — Android supplies native ARM64 LWJGL3!)
    let mut lib_tasks = Vec::new();
    if let Some(libs) = ver_json.get("libraries").and_then(|v| v.as_array()) {
        for lib in libs {
            if !evaluate_mobile_rules(lib.get("rules")) {
                continue;
            }
            let name = lib.get("name").and_then(|v| v.as_str()).unwrap_or_default();
            if is_desktop_native_artifact(name) || is_desktop_lwjgl_artifact(name) {
                continue;
            }
            // Unify JNA across all Minecraft versions to 5.17.0 so it matches our bundled Android ARM64 libjnidispatch.so (7.0.4)!
            if name.starts_with("net.java.dev.jna:jna:") {
                lib_tasks.push(DownloadTaskItem {
                    url: "https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.17.0/jna-5.17.0.jar"
                        .to_string(),
                    dest: paths
                        .shared_libraries
                        .join("net/java/dev/jna/jna/5.17.0/jna-5.17.0.jar"),
                    sha1: Some("33d12735bef894440780fce64f9758d420c7bae2".to_string()),
                    sha512: None,
                    expected_size: None,
                    fast_exist_check: true,
                });
                continue;
            }
            if let Some(art) = lib.pointer("/downloads/artifact") {
                if let (Some(url), Some(rel)) = (
                    art.get("url").and_then(|v| v.as_str()),
                    art.get("path").and_then(|v| v.as_str()),
                ) {
                    lib_tasks.push(DownloadTaskItem {
                        url: url.to_string(),
                        dest: paths.shared_libraries.join(rel),
                        sha1: art
                            .get("sha1")
                            .and_then(|v| v.as_str())
                            .map(|s| s.to_string()),
                        sha512: None,
                        expected_size: art.get("size").and_then(|v| v.as_u64()),
                        fast_exist_check: true,
                    });
                }
            }
        }
    }

    download_batch(
        progress,
        client,
        "mc-libs",
        &format!("Minecraft {mc_version}"),
        "Downloading core libraries...",
        lib_tasks,
        concurrency,
    )
    .await?;

    // 3. Asset Index + Objects
    if let Some(asset_idx) = ver_json.get("assetIndex") {
        if let (Some(idx_id), Some(idx_url)) = (
            asset_idx.get("id").and_then(|v| v.as_str()),
            asset_idx.get("url").and_then(|v| v.as_str()),
        ) {
            let indexes_dir = paths.shared_assets.join("indexes");
            fs::create_dir_all(&indexes_dir)?;
            let idx_file = indexes_dir.join(format!("{idx_id}.json"));
            let idx_raw = if idx_file.exists() {
                fs::read_to_string(&idx_file)?
            } else {
                let txt = client
                    .get(idx_url)
                    .send()
                    .await?
                    .error_for_status()?
                    .text()
                    .await?;
                fs::write(&idx_file, &txt)?;
                txt
            };
            let idx_json: Value = serde_json::from_str(&idx_raw)?;
            let mut asset_tasks = Vec::new();
            let objects_dir = paths.shared_assets.join("objects");
            if let Some(objs) = idx_json.get("objects").and_then(|v| v.as_object()) {
                for (_name, obj) in objs {
                    if let Some(hash) = obj.get("hash").and_then(|v| v.as_str()) {
                        if hash.len() >= 2 {
                            let sub = &hash[0..2];
                            asset_tasks.push(DownloadTaskItem {
                                url: format!(
                                    "https://resources.download.minecraft.net/{sub}/{hash}"
                                ),
                                dest: objects_dir.join(sub).join(hash),
                                sha1: Some(hash.to_string()),
                                sha512: None,
                                expected_size: obj.get("size").and_then(|v| v.as_u64()),
                                fast_exist_check: true,
                            });
                        }
                    }
                }
            }
            download_batch(
                progress,
                client,
                "mc-assets",
                &format!("Minecraft {mc_version}"),
                "Downloading game assets...",
                asset_tasks,
                concurrency,
            )
            .await?;
        }
    }

    Ok(ver_json)
}

async fn prepare_fabric_or_quilt_arm64(
    progress: &ProgressHub,
    client: &reqwest::Client,
    paths: &LauncherPaths,
    loader: &ModLoaderType,
    game_version: &str,
    loader_version: Option<&str>,
    vanilla_json: &Value,
    concurrency: usize,
) -> anyhow::Result<Value> {
    let base = if *loader == ModLoaderType::Quilt {
        QUILT_META
    } else {
        FABRIC_META
    };
    let ver = match loader_version.filter(|s| !s.trim().is_empty()) {
        Some(v) => v.to_string(),
        None => fetch_modloader_versions(client, loader, game_version)
            .await?
            .into_iter()
            .next()
            .ok_or_else(|| anyhow::anyhow!("No {} version for {}", loader.as_str(), game_version))?,
    };

    let url = format!(
        "{base}/versions/loader/{}/{}/profile/json",
        urlencoding::encode(game_version),
        urlencoding::encode(&ver)
    );
    let child_json: Value = client.get(&url).send().await?.error_for_status()?.json().await?;

    let mut tasks = Vec::new();
    if let Some(libs) = child_json.get("libraries").and_then(|v| v.as_array()) {
        for lib in libs {
            let Some(name) = lib.get("name").and_then(|v| v.as_str()) else {
                continue;
            };
            let Some(rel) = maven_to_rel_path(name) else {
                continue;
            };
            let repo_base = lib
                .get("url")
                .and_then(|v| v.as_str())
                .unwrap_or("https://maven.fabricmc.net/");
            let full_url = format!(
                "{}/{}",
                repo_base.trim_end_matches('/'),
                rel.to_string_lossy().replace('\\', "/")
            );
            tasks.push(DownloadTaskItem::new(
                full_url,
                paths.shared_libraries.join(rel),
            ));
        }
    }

    download_batch(
        progress,
        client,
        "loader-libs",
        &format!("Preparing {}", loader.as_str()),
        "Downloading modloader libraries...",
        tasks,
        concurrency,
    )
    .await?;

    Ok(merge_version_json(vanilla_json, &child_json))
}

pub fn merge_version_json(parent: &Value, child: &Value) -> Value {
    let mut merged = parent.clone();
    if let Some(mc) = child.get("mainClass") {
        merged["mainClass"] = mc.clone();
    }

    // Child modloader libraries override parent duplicates (e.g. newer ASM 9.7 over 9.6)
    let mut seen_keys = HashSet::new();
    let mut final_libs = Vec::new();
    for src in [child.get("libraries"), parent.get("libraries")] {
        if let Some(arr) = src.and_then(|v| v.as_array()) {
            for lib in arr {
                let key = lib
                    .get("name")
                    .and_then(|v| v.as_str())
                    .map(maven_dedup_key)
                    .unwrap_or_default();
                if key.is_empty() || seen_keys.insert(key) {
                    final_libs.push(lib.clone());
                }
            }
        }
    }
    merged["libraries"] = Value::Array(final_libs);

    for arg_kind in ["jvm", "game"] {
        let mut combined = Vec::new();
        if let Some(p_arr) = parent
            .pointer(&format!("/arguments/{arg_kind}"))
            .and_then(|v| v.as_array())
        {
            combined.extend(p_arr.iter().cloned());
        }
        if let Some(c_arr) = child
            .pointer(&format!("/arguments/{arg_kind}"))
            .and_then(|v| v.as_array())
        {
            combined.extend(c_arr.iter().cloned());
        }
        if !combined.is_empty() {
            if !merged.get("arguments").map(|v| v.is_object()).unwrap_or(false) {
                merged["arguments"] = json!({});
            }
            merged["arguments"][arg_kind] = Value::Array(combined);
        }
    }
    merged
}

/// Computes renderer environment variables for the chosen Android graphics translation layer!
pub fn build_renderer_environment(
    renderer_backend: &str,
    gpu_renderer_hint: &str,
    mc_version: &str,
    resolution_scale: u32,
    paths: &LauncherPaths,
) -> (String, String, Vec<(String, String)>) {
    let requested = if renderer_backend == "auto" || renderer_backend.is_empty() {
        let req_java = required_java_major(mc_version);
        if req_java == 8 {
            "holy_gl4es".to_string()
        } else {
            let _ = gpu_renderer_hint;
            "mobileglues".to_string()
        }
    } else {
        renderer_backend.to_string()
    };

    // Fallback gracefully to bundled MobileGlues only if an external optional plugin (.so) is not installed yet.
    // Note: MobileGlues, LTW (`libltw.so`), and HolyGL4ES (`libgl4es_114.so`) are ALL natively bundled in jniLibs!
    let effective = match requested.as_str() {
        "turnip_zink" if !paths.renderers_arm64.join("libOSMesa_zink.so").is_file() => {
            "mobileglues".to_string()
        }
        other => other.to_string(),
    };

    let mut env = vec![
        (
            "GOLAUNCHER_RES_SCALE".to_string(),
            resolution_scale.clamp(50, 100).to_string(),
        ),
        // NEVER force VSync on EGL — let Minecraft's own VSync setting control swap interval for uncapped 120+ FPS!
        ("FORCE_VSYNC".into(), "false".into()),
    ];

    let gl_lib_name = match effective.as_str() {
        "turnip_zink" => {
            env.push(("AMETHYST_RENDERER".into(), "vulkan_zink".into()));
            env.push(("GOLAUNCHER_RENDERER".into(), "vulkan_zink".into()));
            env.push(("MESA_LOADER_DRIVER_OVERRIDE".into(), "zink".into()));
            env.push(("GALLIUM_DRIVER".into(), "zink".into()));
            env.push(("TU_DEBUG".into(), "noconform".into()));
            env.push(("MESA_GL_VERSION_OVERRIDE".into(), "4.6COMPAT".into()));
            env.push(("MESA_GLSL_VERSION_OVERRIDE".into(), "460".into()));
            "libOSMesa_zink.so".to_string()
        }
        "ltw" => {
            // Bundled LTW (Lightweight Translator Wrapper) uses Android system libEGL.so directly for minimal GLES3 overhead!
            env.push(("AMETHYST_RENDERER".into(), "opengles3_ltw".into()));
            env.push(("GOLAUNCHER_RENDERER".into(), "opengles3_ltw".into()));
            env.push(("LIBGL_ES".into(), "3".into()));
            "libltw.so".to_string()
        }
        "holy_gl4es" => {
            env.push(("AMETHYST_RENDERER".into(), "opengles2".into()));
            env.push(("GOLAUNCHER_RENDERER".into(), "opengles2".into()));
            env.push(("LIBGL_ES".into(), "2".into()));
            env.push(("LIBGL_MIPMAP".into(), "3".into()));
            env.push(("LIBGL_NORMALIZE".into(), "1".into()));
            env.push(("LIBGL_NOERROR".into(), "1".into()));
            env.push(("LIBGL_NOINTOVLHACK".into(), "1".into()));
            "libgl4es_114.so".to_string()
        }
        _ => {
            // MobileGlues 2.0 (OpenGL 4.6 over OpenGL ES 3.2 + Scoped-Storage-Safe MG_DIR_PATH)
            // NOTE: Keep AMETHYST_RENDERER (required by LWJGL GLFW.glfwCreateWindow) while omitting POJAV_RENDERER (so Sodium 0.6+/0.8+ passes)!
            let _ = fs::create_dir_all(&paths.mobileglues_dir);
            env.push(("AMETHYST_RENDERER".into(), "opengles_mobileglues".into()));
            env.push(("GOLAUNCHER_RENDERER".into(), "opengles_mobileglues".into()));
            env.push(("POJAVEXEC_EGL".into(), "libmobileglues.so".into()));
            env.push((
                "MG_DIR_PATH".into(),
                paths.mobileglues_dir.to_string_lossy().to_string(),
            ));
            env.push(("LIBGL_ES".into(), "3".into()));
            "libmobileglues.so".to_string()
        }
    };

    (effective, gl_lib_name, env)
}

/// Builds high-FPS Android ARM64 JVM C2 JIT, GC & LWJGL Fast-Path flags (100% safe on 39-bit VA Android kernels!).
pub fn build_mobile_gc_and_perf_flags(
    java_major: u32,
    memory_mb: u32,
    gc_mode: &str,
    gl_lib_name: &str,
) -> Vec<String> {
    let mem = memory_mb.clamp(1024, 8192);
    let xms = (mem / 2).clamp(512, 1536);
    let mut flags = vec![
        format!("-Xmx{mem}M"),
        format!("-Xms{xms}M"),
        "-XX:+UnlockExperimentalVMOptions".to_string(),
        "-XX:+UnlockDiagnosticVMOptions".to_string(),
        "-XX:+DisableExplicitGC".to_string(),
        "-XX:+AlwaysActAsServerClassMachine".to_string(),
        "-XX:-DontCompileHugeMethods".to_string(),
        "-XX:+UseFastUnorderedTimeStamps".to_string(),
        "-XX:FreqInlineSize=325".to_string(),
        "-XX:MaxInlineLevel=15".to_string(),
        "-XX:MaxTrivialSize=12".to_string(),
        "-XX:CompileThreshold=1500".to_string(),
        "-XX:+TieredCompilation".to_string(),
        "-XX:CICompilerCount=3".to_string(),
        "-XX:+EliminateLocks".to_string(),
        "-XX:+EliminateAllocations".to_string(),
        "-XX:+PerfDisableSharedMem".to_string(),
        "-Dsun.rmi.dgc.server.gcInterval=2147483646".to_string(),
        "-Djava.awt.headless=true".to_string(),
        "-Dos.name=Linux".to_string(),
        "-Djdk.lang.Process.launchMechanism=FORK".to_string(),
        "-Dloader.disable_forked_guis=true".to_string(),
        "-Dlog4j2.formatMsgNoLookups=true".to_string(),
        "-Djava.net.preferIPv4Stack=true".to_string(),
        "-Dorg.lwjgl.system.allocator=system".to_string(),
        "-Dorg.lwjgl.system.stackSize=128".to_string(),
        // Strips LWJGL 3 Java-side validation overhead on EVERY OpenGL draw/bind call!
        "-Dorg.lwjgl.util.NoChecks=true".to_string(),
        "-Dorg.lwjgl.vulkan.libname=libvulkan.so".to_string(),
        format!("-Dorg.lwjgl.opengl.libname={gl_lib_name}"),
        "-Dsodium.checks.issue2561=false".to_string(),
        "-Dfml.earlyprogresswindow=false".to_string(),
    ];

    if java_major >= 17 {
        flags.push("-XX:+TrustFinalNonStaticFields".into());
        flags.push("-XX:ReservedCodeCacheSize=256M".into());
        flags.push("-XX:+SegmentedCodeCache".into());
    }

    // Default (`auto` / `parallel_max_fps`) uses Zero-Barrier ParallelGC:
    // eliminates G1GC's 10-15% SATB/card write-barrier CPU tax on ARM64 render loops
    // and avoids background concurrent GC threads stealing cores from Sodium/C2ME!
    if gc_mode == "g1gc_mobile" {
        flags.push("-XX:+UseG1GC".into());
        flags.push("-XX:+ParallelRefProcEnabled".into());
        flags.push("-XX:MaxGCPauseMillis=30".into());
        flags.push("-XX:G1NewSizePercent=20".into());
        flags.push("-XX:G1MaxNewSizePercent=35".into());
        flags.push("-XX:G1HeapRegionSize=8M".into());
        flags.push("-XX:G1ReservePercent=15".into());
        flags.push("-XX:ParallelGCThreads=2".into());
        flags.push("-XX:ConcGCThreads=1".into());
    } else {
        flags.push("-XX:+UseParallelGC".into());
        flags.push("-XX:ParallelGCThreads=2".into());
        flags.push("-XX:MaxGCPauseMillis=25".into());
        flags.push("-XX:+UseAdaptiveSizePolicy".into());
        flags.push("-XX:NewRatio=2".into());
    }

    flags
}

/// Prepares all game & modloader files and returns a complete `MobileLaunchSpec` for the isolated `:game` process!
pub async fn prepare_and_build_mobile_launch_spec(
    progress: &ProgressHub,
    client: &reqwest::Client,
    paths: &LauncherPaths,
    profile: &GameProfile,
    account: &PlayerAccount,
    settings: &MobileLauncherSettings,
    gpu_renderer_hint: &str,
    quick_play: Option<QuickPlayTarget>,
) -> anyhow::Result<MobileLaunchSpec> {
    let game_dir = paths.ensure_profile_dirs(&profile.slug)?;
    let concurrency = settings.max_concurrent_downloads.clamp(16, 64);

    progress.emit(
        "mobile-launch-prep",
        &format!("Preparing {}", profile.name),
        "Verifying Minecraft files...",
        5,
        100,
        false,
        None,
    );

    let vanilla_json = prepare_vanilla_arm64(
        progress,
        client,
        paths,
        &profile.game_version,
        concurrency,
    )
    .await?;

    let raw_java_major = vanilla_json
        .pointer("/javaVersion/majorVersion")
        .and_then(|v| v.as_u64())
        .map(|m| m as u32)
        .unwrap_or_else(|| required_java_major(&profile.game_version));
    let java_major = normalize_supported_java_major(raw_java_major);

    // Automatically download & extract the required ARM64 OpenJDK runtime if not yet installed!
    let installed_jre_dir =
        ensure_mobile_java_runtime(progress, client, paths, java_major, false).await?;

    let effective_json = match profile.loader {
        ModLoaderType::Vanilla => vanilla_json,
        ModLoaderType::Fabric | ModLoaderType::Quilt => {
            prepare_fabric_or_quilt_arm64(
                progress,
                client,
                paths,
                &profile.loader,
                &profile.game_version,
                profile.loader_version.as_deref(),
                &vanilla_json,
                concurrency,
            )
            .await?
        }
        ModLoaderType::Neoforge | ModLoaderType::Forge => {
            // If pre-installed child profile JSON exists in shared/versions, merge it; otherwise boot base + mods metadata
            vanilla_json
        }
    };

    // Detect whether target Minecraft version expects LWJGL 3.4.x (MC 26.x+) or LWJGL 3.3.3 (MC <= 1.21.11)
    let uses_lwjgl34 = effective_json
        .get("libraries")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter().any(|lib| {
                lib.get("name")
                    .and_then(|n| n.as_str())
                    .map(|n| n.starts_with("org.lwjgl:lwjgl:3.4"))
                    .unwrap_or(false)
            })
        })
        .unwrap_or(java_major >= 25);

    let lwjgl_version = if uses_lwjgl34 {
        "3.4.1".to_string()
    } else {
        "3.3.3".to_string()
    };

    // Build Android ARM64 Classpath (`:` separator on Linux/Android!)
    // 1. Prepend bundled Android ARM64 LWJGL (3.3.3 or 3.4.1) + GLFW Bridge JARs first!
    let mut cp_entries = Vec::new();
    let mut seen = HashSet::new();
    if uses_lwjgl34 {
        for jar_name in [
            "lwjgl-3.4.1-merged-modules.jar",
            "lwjgl.jar",
            "lwjgl-stb.jar",
            "lwjgl-openal.jar",
            "lwjgl-tinyfd.jar",
            "lwjgl-freetype.jar",
            "lwjgl-nanovg.jar",
            "lwjgl-spng.jar",
            "lwjgl-sdl.jar",
            "lwjgl-lwjglx.jar",
        ] {
            let p = paths.lwjgl34_dir.join(jar_name);
            if p.is_file() {
                let s = p.to_string_lossy().to_string();
                if seen.insert(s.clone()) {
                    cp_entries.push(s);
                }
            }
        }
        // Include jsr305.jar from lwjgl3_dir
        let jsr = paths.lwjgl3_dir.join("jsr305.jar");
        if jsr.is_file() {
            let s = jsr.to_string_lossy().to_string();
            if seen.insert(s.clone()) {
                cp_entries.push(s);
            }
        }
    } else {
        for jar_name in [
            "lwjgl-3.3.3-merged-modules.jar",
            "lwjgl.jar",
            "lwjgl-stb.jar",
            "lwjgl-openal.jar",
            "lwjgl-tinyfd.jar",
            "lwjgl-freetype.jar",
            "lwjgl-nanovg.jar",
            "lwjgl-lwjglx.jar",
            "jsr305.jar",
        ] {
            let p = paths.lwjgl3_dir.join(jar_name);
            if p.is_file() {
                let s = p.to_string_lossy().to_string();
                if seen.insert(s.clone()) {
                    cp_entries.push(s);
                }
            }
        }
    }

    // 2. Append all non-desktop-LWJGL pure-Java game & modloader libraries
    if let Some(libs) = effective_json.get("libraries").and_then(|v| v.as_array()) {
        for lib in libs {
            if !evaluate_mobile_rules(lib.get("rules")) {
                continue;
            }
            let name = lib.get("name").and_then(|v| v.as_str()).unwrap_or_default();
            if is_desktop_native_artifact(name) || is_desktop_lwjgl_artifact(name) {
                continue;
            }
            if name.starts_with("net.java.dev.jna:jna:") {
                let unified_jna = paths
                    .shared_libraries
                    .join("net/java/dev/jna/jna/5.17.0/jna-5.17.0.jar");
                if unified_jna.exists() {
                    let s = unified_jna.to_string_lossy().to_string();
                    if seen.insert(s.clone()) {
                        cp_entries.push(s);
                    }
                    continue;
                }
            }
            let rel = lib
                .pointer("/downloads/artifact/path")
                .and_then(|v| v.as_str())
                .map(PathBuf::from)
                .or_else(|| maven_to_rel_path(name));
            if let Some(r) = rel {
                let full = paths.shared_libraries.join(r);
                let s = full.to_string_lossy().to_string();
                if full.exists() && seen.insert(s.clone()) {
                    cp_entries.push(s);
                }
            }
        }
    }
    let client_jar = paths
        .shared_versions
        .join(&profile.game_version)
        .join(format!("{}.jar", profile.game_version));
    cp_entries.push(client_jar.to_string_lossy().to_string());
    let classpath = cp_entries.join(":");

    let main_class = effective_json
        .get("mainClass")
        .and_then(|v| v.as_str())
        .unwrap_or("net.minecraft.client.main.Main")
        .to_string();

    let asset_index_id = effective_json
        .pointer("/assetIndex/id")
        .or_else(|| effective_json.get("assets"))
        .and_then(|v| v.as_str())
        .unwrap_or("legacy")
        .to_string();

    let res_scale = if profile.resolution_scale >= 50 {
        profile.resolution_scale
    } else {
        settings.default_resolution_scale
    };

    let chosen_renderer_pref = if profile.renderer_backend == "auto" {
        &settings.default_renderer
    } else {
        &profile.renderer_backend
    };

    let (effective_renderer, gl_lib_name, mut renderer_env) = build_renderer_environment(
        chosen_renderer_pref,
        gpu_renderer_hint,
        &profile.game_version,
        res_scale,
        paths,
    );
    renderer_env.push((
        "GOLAUNCHER_PIN_RENDER_THREAD".into(),
        if settings.pin_performance_cores { "1" } else { "0" }.into(),
    ));

    let mem_mb = if profile.memory_mb >= 1024 {
        profile.memory_mb
    } else {
        settings.default_memory_mb
    };

    let mut jvm_args =
        build_mobile_gc_and_perf_flags(java_major, mem_mb, &profile.gc_mode, &gl_lib_name);
    let extra_jvm = profile
        .jvm_args
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(&settings.custom_jvm_args);
    for token in extra_jvm.split_whitespace() {
        // Strip desktop/unsafe flags that abort HotSpot on 39-bit VA Android ARM64 kernels
        if token.contains("UseZGC")
            || token.contains("ZGenerational")
            || token.contains("AlwaysPreTouch")
            || token.contains("UseLargePages")
            || token.contains("UseTransparentHugePages")
            || token.starts_with("-Dorg.lwjgl.opengl.libname")
            || token.starts_with("-Xmx")
            || token.starts_with("-Xms")
        {
            continue;
        }
        if !jvm_args.iter().any(|x| x == token) {
            jvm_args.push(token.to_string());
        }
    }

    let uuid_nodash = account.uuid.replace('-', "");
    let token = account
        .access_token
        .clone()
        .filter(|t| !t.is_empty())
        .unwrap_or_else(|| "0".to_string());
    let user_type = if account.account_type == "microsoft" {
        "msa"
    } else {
        "legacy"
    };

    let mut vars: HashMap<String, String> = HashMap::new();
    vars.insert("auth_player_name".into(), account.username.clone());
    vars.insert("version_name".into(), profile.game_version.clone());
    vars.insert("game_directory".into(), game_dir.to_string_lossy().into());
    vars.insert(
        "assets_root".into(),
        paths.shared_assets.to_string_lossy().into(),
    );
    vars.insert(
        "game_assets".into(),
        paths.shared_assets.to_string_lossy().into(),
    );
    vars.insert("assets_index_name".into(), asset_index_id);
    vars.insert("auth_uuid".into(), uuid_nodash);
    vars.insert("auth_access_token".into(), token.clone());
    vars.insert("auth_session".into(), token);
    vars.insert("clientid".into(), "0".into());
    vars.insert("auth_xuid".into(), "0".into());
    vars.insert("user_type".into(), user_type.into());
    vars.insert("user_properties".into(), "{}".into());
    vars.insert(
        "version_type".into(),
        format!("GoLauncherMobile/{}", profile.loader.as_str()),
    );
    vars.insert("launcher_name".into(), "GoLauncherMobile".into());
    vars.insert("launcher_version".into(), env!("CARGO_PKG_VERSION").into());
    vars.insert("classpath".into(), classpath.clone());
    vars.insert(
        "library_directory".into(),
        paths.shared_libraries.to_string_lossy().into(),
    );
    vars.insert("classpath_separator".into(), ":".into());

    let mut game_args = Vec::new();
    if let Some(game_arr) = effective_json
        .pointer("/arguments/game")
        .and_then(|v| v.as_array())
    {
        for entry in game_arr {
            if let Some(s) = entry.as_str() {
                game_args.push(substitute_vars(s, &vars));
            }
        }
    } else if let Some(legacy_args) = effective_json
        .get("minecraftArguments")
        .and_then(|v| v.as_str())
    {
        for tok in legacy_args.split_whitespace() {
            game_args.push(substitute_vars(tok, &vars));
        }
    }

    if let Some(qp) = quick_play {
        let val = qp.value.trim();
        if !val.is_empty() {
            if qp.kind == "world" {
                game_args.push("--quickPlaySingleplayer".into());
                game_args.push(val.to_string());
            } else if qp.kind == "server" {
                game_args.push("--quickPlayMultiplayer".into());
                game_args.push(val.to_string());
            }
        }
    }

    let java_home_dir = installed_jre_dir.to_string_lossy().to_string();

    progress.emit(
        "mobile-launch-ready",
        &format!("Launching {}", profile.name),
        "Starting isolated ARM64 JVM & Renderer...",
        100,
        100,
        true,
        None,
    );

    Ok(MobileLaunchSpec {
        profile_id: profile.id.clone(),
        profile_name: profile.name.clone(),
        game_version: profile.game_version.clone(),
        loader: profile.loader.as_str().to_string(),
        game_dir: game_dir.to_string_lossy().to_string(),
        required_java_major: java_major,
        java_home_dir,
        lwjgl_version,
        renderer_backend: effective_renderer,
        renderer_env,
        resolution_scale: res_scale,
        pin_performance_cores: settings.pin_performance_cores,
        kill_launcher_on_boot: settings.kill_launcher_on_boot,
        main_class,
        classpath,
        jvm_args,
        game_args,
    })
}

fn substitute_vars(raw: &str, vars: &HashMap<String, String>) -> String {
    let mut s = raw.to_string();
    for (k, v) in vars {
        let pat = format!("${{{k}}}");
        if s.contains(&pat) {
            s = s.replace(&pat, v);
        }
    }
    s
}

pub fn analyze_mobile_crash_log(
    profile: &GameProfile,
    exit_code: i32,
    logs: &str,
) -> CrashReportAdvice {
    if logs.contains("Sodium") && (logs.contains("OpenGL 4.") || logs.contains("GL_ARB_buffer_storage")) {
        return CrashReportAdvice {
            profile_id: profile.id.clone(),
            exit_code,
            summary: "Renderer OpenGL Version Too Low for Sodium 0.6+".into(),
            detail: "Sodium 0.6+ requires OpenGL 4.5 / MultiDraw Indirect. Switch this installation's Renderer to 'MobileGlues' or 'Turnip + Zink (Vulkan)'.".into(),
            suggested_mod_query: None,
            suggested_action: Some("Switch Renderer to MobileGlues in Installation Settings".into()),
        };
    }

    if let Ok(re) = Regex::new(r"requires .*? of ([a-zA-Z0-9_\- ]+).*?which is missing") {
        if let Some(caps) = re.captures(logs) {
            let missing_mod = caps[1].trim().to_string();
            let clean_query = if missing_mod == "fabric" || missing_mod == "fabric-api" {
                "Fabric API".to_string()
            } else {
                missing_mod.clone()
            };
            return CrashReportAdvice {
                profile_id: profile.id.clone(),
                exit_code,
                summary: format!("Missing Required Dependency: '{clean_query}'"),
                detail: format!("A mod in '{}' requires '{}'.", profile.name, missing_mod),
                suggested_mod_query: Some(clean_query.clone()),
                suggested_action: Some(format!("Tap to install {clean_query}")),
            };
        }
    }

    if logs.contains("java.lang.OutOfMemoryError") {
        return CrashReportAdvice {
            profile_id: profile.id.clone(),
            exit_code,
            summary: "Java Out of Memory (OutOfMemoryError)".into(),
            detail: format!(
                "Allocated {} MB RAM was exhausted. Enable 'Terminate Launcher UI on Boot' and raise RAM or tap '1-Tap Mobile FPS Optimizer' to install FerriteCore.",
                profile.memory_mb
            ),
            suggested_mod_query: Some("FerriteCore".into()),
            suggested_action: Some("Install FerriteCore & Increase RAM Allocation".into()),
        };
    }

    CrashReportAdvice {
        profile_id: profile.id.clone(),
        exit_code,
        summary: format!("Minecraft Exited Unexpectedly (Code {exit_code})"),
        detail: logs
            .lines()
            .rev()
            .take(10)
            .collect::<Vec<_>>()
            .into_iter()
            .rev()
            .collect::<Vec<_>>()
            .join("\n"),
        suggested_mod_query: None,
        suggested_action: Some("Check Renderer & Mods compatibility".into()),
    }
}
