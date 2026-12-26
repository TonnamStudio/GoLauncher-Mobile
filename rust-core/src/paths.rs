use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone)]
pub struct LauncherPaths {
    pub root: PathBuf,
    pub db_file: PathBuf,
    pub profiles_dir: PathBuf,
    pub shared_assets: PathBuf,
    pub shared_libraries: PathBuf,
    pub shared_versions: PathBuf,
    pub runtimes_arm64: PathBuf,
    pub renderers_arm64: PathBuf,
    pub cache_downloads: PathBuf,
    pub gosync_dir: PathBuf,
}

impl LauncherPaths {
    pub fn from_root(base: &Path) -> anyhow::Result<Self> {
        let root = base.to_path_buf();
        let db_file = root.join("golauncher_mobile.db");
        let profiles_dir = root.join("instances");
        let shared = root.join("shared");
        let shared_assets = shared.join("assets");
        let shared_libraries = shared.join("libraries");
        let shared_versions = shared.join("versions");
        let runtimes_arm64 = root.join("runtimes").join("arm64-v8a");
        let renderers_arm64 = root.join("renderers").join("arm64-v8a");
        let cache_downloads = root.join("cache").join("downloads");
        let gosync_dir = root.join("gosync");

        for d in [
            &root,
            &profiles_dir,
            &shared_assets,
            &shared_libraries,
            &shared_versions,
            &runtimes_arm64,
            &renderers_arm64,
            &cache_downloads,
            &gosync_dir,
        ] {
            fs::create_dir_all(d)?;
        }

        Ok(Self {
            root,
            db_file,
            profiles_dir,
            shared_assets,
            shared_libraries,
            shared_versions,
            runtimes_arm64,
            renderers_arm64,
            cache_downloads,
            gosync_dir,
        })
    }

    pub fn profile_dir(&self, slug: &str) -> PathBuf {
        self.profiles_dir.join(slug)
    }

    pub fn ensure_profile_dirs(&self, slug: &str) -> anyhow::Result<PathBuf> {
        let p = self.profile_dir(slug);
        for sub in [
            "mods",
            "resourcepacks",
            "shaderpacks",
            "saves",
            "datapacks",
            "config",
            "screenshots",
            "logs",
        ] {
            fs::create_dir_all(p.join(sub))?;
        }
        Ok(p)
    }
}
