use crate::downloader::{download_single_file_with_progress, DownloadTaskItem};
use crate::models::JavaRuntimeStatus;
use crate::paths::LauncherPaths;
use crate::progress::ProgressHub;
use lzma_rust2::XzReader;
use std::fs;
use std::io::BufReader;
use std::path::{Path, PathBuf};

struct RuntimeDescriptor {
    major: u32,
    label: &'static str,
    subtitle: &'static str,
    archive_size_mb: u32,
    primary_url: &'static str,
    fallback_url: &'static str,
}

const SUPPORTED_RUNTIMES: &[RuntimeDescriptor] = &[
    RuntimeDescriptor {
        major: 8,
        label: "ARM64 OpenJDK 8",
        subtitle: "Minecraft 1.7.10 – 1.16.5 • Legacy & Modded Forge/Fabric",
        archive_size_mb: 27,
        primary_url: "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download_jre8/jre8-android-arm64.tar.xz",
        fallback_url: "https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch/releases/download/jre8-40df388/jre8-arm64-20220811-release.tar.xz",
    },
    RuntimeDescriptor {
        major: 17,
        label: "ARM64 OpenJDK 17",
        subtitle: "Minecraft 1.17 – 1.20.4 • Mobile G1GC Tuned",
        archive_size_mb: 26,
        primary_url: "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download_jre17/jre17-android-arm64.tar.xz",
        fallback_url: "https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch/releases/download/jre17-ca01427/jre17-arm64-20220817-release.tar.xz",
    },
    RuntimeDescriptor {
        major: 21,
        label: "ARM64 OpenJDK 21",
        subtitle: "Minecraft 1.20.5 – 1.21.11 • Generational ZGC (<1ms)",
        archive_size_mb: 28,
        primary_url: "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download_jre21/jre21-android-arm64.tar.xz",
        fallback_url: "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download/jre21-android-arm64.tar.xz",
    },
    RuntimeDescriptor {
        major: 25,
        label: "ARM64 OpenJDK 25",
        subtitle: "Minecraft 26.x+ Latest • Next-Gen ARM64 ZGC",
        archive_size_mb: 37,
        primary_url: "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download_jre25/jre25-android-arm64.tar.xz",
        fallback_url: "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download/jre25-android-arm64.tar.xz",
    },
];

/// Normalizes any Mojang `javaVersion.majorVersion` (such as 8, 16, 17, 21, 25)
/// to one of our 4 Android Bionic ARM64 OpenJDK distributions (`8`, `17`, `21`, `25`).
pub fn normalize_supported_java_major(major: u32) -> u32 {
    if major <= 8 {
        8
    } else if major <= 17 {
        17
    } else if major <= 21 {
        21
    } else {
        25
    }
}

pub fn has_libjvm(jre_dir: &Path) -> bool {
    jre_dir.join("lib/server/libjvm.so").is_file()
        || jre_dir.join("jre/lib/aarch64/server/libjvm.so").is_file()
        || jre_dir.join("lib/aarch64/server/libjvm.so").is_file()
}

pub fn list_java_runtimes(paths: &LauncherPaths) -> Vec<JavaRuntimeStatus> {
    SUPPORTED_RUNTIMES
        .iter()
        .map(|desc| {
            let dir = paths.runtimes_arm64.join(format!("jre-{}", desc.major));
            JavaRuntimeStatus {
                major: desc.major,
                label: desc.label.to_string(),
                subtitle: desc.subtitle.to_string(),
                installed: has_libjvm(&dir),
                archive_size_mb: desc.archive_size_mb,
                install_dir: dir.to_string_lossy().to_string(),
            }
        })
        .collect()
}

pub fn remove_mobile_java_runtime(paths: &LauncherPaths, major: u32) -> anyhow::Result<bool> {
    let norm = normalize_supported_java_major(major);
    let target_dir = paths.runtimes_arm64.join(format!("jre-{norm}"));
    if target_dir.exists() {
        fs::remove_dir_all(&target_dir)?;
    }
    Ok(true)
}

/// Ensures the requested Android Bionic ARM64 OpenJDK runtime (`jre-8`, `jre-17`, `jre-21`, `jre-25`)
/// is downloaded and extracted inside executable internal storage (`paths.runtimes_arm64`).
pub async fn ensure_mobile_java_runtime(
    progress: &ProgressHub,
    client: &reqwest::Client,
    paths: &LauncherPaths,
    requested_major: u32,
    force_reinstall: bool,
) -> anyhow::Result<PathBuf> {
    let major = normalize_supported_java_major(requested_major);
    let desc = SUPPORTED_RUNTIMES
        .iter()
        .find(|d| d.major == major)
        .ok_or_else(|| anyhow::anyhow!("Unsupported Java major version: {major}"))?;

    fs::create_dir_all(&paths.runtimes_arm64)?;
    let final_dir = paths.runtimes_arm64.join(format!("jre-{major}"));

    if !force_reinstall && has_libjvm(&final_dir) {
        return Ok(final_dir);
    }

    let archive_path = paths
        .cache_downloads
        .join(format!("jre{major}-android-arm64.tar.xz"));
    let _ = fs::remove_file(&archive_path);

    let task_id = format!("java-runtime-{major}");
    let title = format!("Installing {}", desc.label);

    // 1. Download .tar.xz (try primary CDN, then fallback CDN if needed)
    let dl_primary = download_single_file_with_progress(
        progress,
        client,
        &task_id,
        &title,
        &format!("Downloading ARM64 OpenJDK {major} (~{} MB)...", desc.archive_size_mb),
        &DownloadTaskItem {
            url: desc.primary_url.to_string(),
            dest: archive_path.clone(),
            sha1: None,
            sha512: None,
            expected_size: None,
            fast_exist_check: false,
        },
    )
    .await;

    if let Err(primary_err) = dl_primary {
        let _ = fs::remove_file(&archive_path);
        download_single_file_with_progress(
            progress,
            client,
            &task_id,
            &title,
            &format!("Downloading ARM64 OpenJDK {major} (mirror)..."),
            &DownloadTaskItem {
                url: desc.fallback_url.to_string(),
                dest: archive_path.clone(),
                sha1: None,
                sha512: None,
                expected_size: None,
                fast_exist_check: false,
            },
        )
        .await
        .map_err(|fb_err| {
            anyhow::anyhow!(
                "Failed to download ARM64 OpenJDK {major}: {primary_err} (fallback: {fb_err})"
            )
        })?;
    }

    // 2. Extract .tar.xz on a blocking worker thread so async runtime stays responsive
    progress.emit(
        &task_id,
        &title,
        &format!("Extracting ARM64 OpenJDK {major} native libraries..."),
        92,
        100,
        false,
        None,
    );

    let archive_clone = archive_path.clone();
    let runtimes_root = paths.runtimes_arm64.clone();
    let extracted_dir = tokio::task::spawn_blocking(move || -> anyhow::Result<PathBuf> {
        install_tar_xz_into_runtime_dir(&archive_clone, &runtimes_root, major)
    })
    .await
    .map_err(|e| anyhow::anyhow!("Java extraction task panicked: {e}"))??;

    let _ = fs::remove_file(&archive_path);

    progress.emit(
        &task_id,
        &title,
        &format!("ARM64 OpenJDK {major} installed & ready!"),
        100,
        100,
        true,
        None,
    );

    Ok(extracted_dir)
}

pub fn unpack_tar_xz_file(archive_path: &Path, dest_dir: &Path) -> anyhow::Result<()> {
    fs::create_dir_all(dest_dir)?;
    let file = fs::File::open(archive_path)?;
    let buf_reader = BufReader::with_capacity(128 * 1024, file);
    let xz_reader = XzReader::new(buf_reader, true);
    let mut tar_archive = tar::Archive::new(xz_reader);
    tar_archive.set_preserve_permissions(true);
    tar_archive.set_overwrite(true);
    tar_archive.unpack(dest_dir)?;
    Ok(())
}

fn install_tar_xz_into_runtime_dir(
    archive_path: &Path,
    runtimes_arm64_dir: &Path,
    major: u32,
) -> anyhow::Result<PathBuf> {
    let staging_dir = runtimes_arm64_dir.join(format!("jre-{major}.staging"));
    let final_dir = runtimes_arm64_dir.join(format!("jre-{major}"));

    if staging_dir.exists() {
        let _ = fs::remove_dir_all(&staging_dir);
    }
    fs::create_dir_all(&staging_dir)?;

    unpack_tar_xz_file(archive_path, &staging_dir)?;

    // Support legacy multi-archive bundles (`universal.tar.xz` + `bin-arm64.tar.xz`)
    let universal_xz = staging_dir.join("universal.tar.xz");
    let bin_arm64_xz = staging_dir.join("bin-arm64.tar.xz");
    if universal_xz.is_file() {
        unpack_tar_xz_file(&universal_xz, &staging_dir)?;
        let _ = fs::remove_file(&universal_xz);
    }
    if bin_arm64_xz.is_file() {
        unpack_tar_xz_file(&bin_arm64_xz, &staging_dir)?;
        let _ = fs::remove_file(&bin_arm64_xz);
    }

    // Normalize nested top-level directory if the archive wrapped files inside e.g. `jre21/...`
    let effective_root = locate_jre_home_inside(&staging_dir).unwrap_or_else(|| staging_dir.clone());
    if effective_root != staging_dir {
        let lifted_dir = runtimes_arm64_dir.join(format!("jre-{major}.lifted"));
        if lifted_dir.exists() {
            let _ = fs::remove_dir_all(&lifted_dir);
        }
        fs::rename(&effective_root, &lifted_dir)?;
        let _ = fs::remove_dir_all(&staging_dir);
        fs::rename(&lifted_dir, &staging_dir)?;
    }

    ensure_unix_executable_permissions(&staging_dir);

    if !has_libjvm(&staging_dir) {
        let _ = fs::remove_dir_all(&staging_dir);
        anyhow::bail!(
            "Extracted OpenJDK {major} archive did not contain libjvm.so for arm64-v8a."
        );
    }

    if final_dir.exists() {
        fs::remove_dir_all(&final_dir)?;
    }
    fs::rename(&staging_dir, &final_dir)?;
    Ok(final_dir)
}

fn locate_jre_home_inside(dir: &Path) -> Option<PathBuf> {
    if has_libjvm(dir) {
        return Some(dir.to_path_buf());
    }
    let entries = fs::read_dir(dir).ok()?;
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_dir() && has_libjvm(&p) {
            return Some(p);
        }
    }
    None
}

#[cfg(unix)]
fn ensure_unix_executable_permissions(dir: &Path) {
    use std::os::unix::fs::PermissionsExt;

    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        let path = entry.path();
        if ft.is_dir() {
            let _ = fs::set_permissions(&path, fs::Permissions::from_mode(0o755));
            ensure_unix_executable_permissions(&path);
        } else if ft.is_file() {
            let name = path
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or_default();
            let parent_name = path
                .parent()
                .and_then(|p| p.file_name())
                .and_then(|s| s.to_str())
                .unwrap_or_default();
            if parent_name == "bin"
                || name.ends_with(".so")
                || name.contains(".so.")
                || name == "jspawnhelper"
            {
                let _ = fs::set_permissions(&path, fs::Permissions::from_mode(0o755));
            }
        }
    }
}

#[cfg(not(unix))]
fn ensure_unix_executable_permissions(_dir: &Path) {}

#[cfg(test)]
mod tests {
    use super::*;
    use lzma_rust2::{XzOptions, XzWriter};

    #[test]
    fn test_normalize_java_major() {
        assert_eq!(normalize_supported_java_major(8), 8);
        assert_eq!(normalize_supported_java_major(16), 17);
        assert_eq!(normalize_supported_java_major(17), 17);
        assert_eq!(normalize_supported_java_major(21), 21);
        assert_eq!(normalize_supported_java_major(25), 25);
    }

    #[test]
    fn test_tar_xz_runtime_extraction() {
        let tmp = std::env::temp_dir().join(format!(
            "golauncher_jre_test_{}",
            uuid::Uuid::new_v4()
        ));
        fs::create_dir_all(&tmp).unwrap();
        let archive_file = tmp.join("mock_jre21.tar.xz");

        // Build an in-memory .tar.xz containing `lib/server/libjvm.so` and `bin/java`
        {
            let out = fs::File::create(&archive_file).unwrap();
            let xz_enc = XzWriter::new(out, XzOptions::with_preset(1)).unwrap();
            let mut tar_builder = tar::Builder::new(xz_enc);

            let jvm_bytes = b"\x7fELF_MOCK_ARM64_LIBJVM";
            let mut header = tar::Header::new_gnu();
            header.set_size(jvm_bytes.len() as u64);
            header.set_mode(0o755);
            header.set_cksum();
            tar_builder
                .append_data(&mut header, "lib/server/libjvm.so", &jvm_bytes[..])
                .unwrap();

            let xz_enc = tar_builder.into_inner().unwrap();
            xz_enc.finish().unwrap();
        }

        let runtimes_dir = tmp.join("runtimes").join("arm64-v8a");
        let installed =
            install_tar_xz_into_runtime_dir(&archive_file, &runtimes_dir, 21).unwrap();
        assert!(has_libjvm(&installed));
        assert_eq!(installed, runtimes_dir.join("jre-21"));

        let _ = fs::remove_dir_all(&tmp);
    }
}
