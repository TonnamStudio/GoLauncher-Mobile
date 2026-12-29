<div align="center">

<img src="public/golauncher-icon.png" alt="GoLauncher Mobile Logo" width="112" height="112" />

# GoLauncher Mobile

**High-Performance Minecraft: Java Edition Launcher for Android (ARM64)**  
*Built by Tonnam Studio*

[![Version](https://img.shields.io/badge/version-1.1.0-10b981?style=for-the-badge)](https://github.com/TonnamStudio/GoLauncher-Mobile)
[![Platform](https://img.shields.io/badge/platform-Android%20ARM64-0ea5e9?style=for-the-badge)](apk/GoLauncher-Mobile_1.1.0_arm64-v8a.apk)
[![Engine](https://img.shields.io/badge/Core-Rust%20ARM64%20%2B%20NDK%20C%2B%2B17%20%2B%20Compose-f59e0b?style=for-the-badge)](https://github.com/TonnamStudio/GoLauncher-Mobile)
[![Support](https://img.shields.io/badge/Support-Donate%20%E2%9D%A4-ec4899?style=for-the-badge)](https://ezdn.link/tonnamlnwza007)

[**⬇ Download GoLauncher Mobile 1.1.0 (.apk)**](https://github.com/TonnamStudio/GoLauncher-Mobile/raw/main/apk/GoLauncher-Mobile_1.1.0_arm64-v8a.apk) · [**GitHub Releases**](https://github.com/TonnamStudio/GoLauncher-Mobile/releases) · [**GoLauncher PC**](https://github.com/TonnamStudio/GoLauncher) · [**💖 Support / Donate THB Only**](https://ezdn.link/tonnamlnwza007)

</div>

---

## ✨ Overview

**GoLauncher Mobile** brings the complete **GoLauncher PC** experience to Android (`arm64-v8a`) with an ultra-lean 3-tier native architecture (**120Hz Jetpack Compose UI + Native ARM64 Rust Core + Isolated `:game` C++17 NDK Execution Engine**) engineered for higher sustained FPS, faster modpack downloads, and lower memory overhead than conventional mobile Java launchers.

---

## ⚡ Performance Architecture

| Subsystem | Engineering Highlight |
| :--- | :--- |
| **🧠 Zero-UI-RAM `:game` Process** | Minecraft boots inside an isolated `:game` Linux process while terminating the Launcher UI heap, freeing **300–450 MB of extra RAM** exclusively for heavy modpacks. |
| **🦀 Native ARM64 Rust Core** | `libgolauncher_core.so` executes 64-thread async downloads (`tokio` + `rustls`), `SHA-1`/`SHA-512` & CurseForge `Murmur2` hashing, `.mrpack`/`.zip` extraction, and WAL SQLite queries with **zero Android JVM GC pauses**. |
| **🚀 Big.LITTLE Core Affinity & ZGC** | Native C++ scheduler pins critical render/JVM threads to high-clock ARM64 **Performance & Prime cores** (`sched_setaffinity`) and enables **Generational ZGC** (`-XX:+UseZGC -XX:+ZGenerational`) on Java 21/25 for sub-1ms GC pauses. |
| **🎨 Smart Multi-Renderer Pipeline** | Automatic SoC GPU detection (Snapdragon Adreno, ARM Mali/Immortalis, Samsung Xclipse) supporting **MobileGlues (GLES 3.2 + MultiDraw Indirect)**, **Turnip + Zink (Vulkan 1.3)**, **LTW**, and **HolyGL4ES**, paired with zero-cost hardware **Dynamic Resolution Scaling (`50%–100%`)**. |
| **🎮 `<2ms` Lock-Free Native Input** | Atomic C++ input ring buffer supporting customizable 120Hz Touch HUD, Gyroscope aiming, physical USB/Bluetooth Mouse & Keyboard, and Bluetooth Gamepads. |
| **⚡ 1-Tap Mobile FPS Booster** | Installs compatible *Sodium + Lithium + FerriteCore + ImmediatelyFast + EntityCulling + ModernFix* matched to your installation's exact Minecraft version and modloader in one tap. |

---

## 🌐 Feature Parity with GoLauncher PC & `GoSync`

- **Auto & 1-Tap ARM64 OpenJDK Installer**: Automatically downloads and extracts Android Bionic ARM64 **Java 8, Java 17, Java 21, and Java 25** runtimes into executable internal storage when you tap **Play** (plus 1-tap manual install/reinstall/remove in **Options → ARM64 Java Runtimes**).
- **Mobile-First Touchscreen English UI**: Full-width Portrait layout with Bottom Navigation Bar + `+ New` FAB and Notch-Safe Landscape/Tablet `NavigationRail`.
- **Unified Content Hub**: Simultaneous search across **Modrinth + CurseForge + GitHub Releases** with Cross-Platform Deduplication, Modpack Version Picker, and Cross-Source Dependency Resolver.
- **All Modloaders & Versions**: Full support for **Vanilla, Fabric, Quilt, NeoForge, and Forge** across legacy `1.8.9` / `1.12.2` up to `1.21.x` and **Minecraft `26.x+`**.
- **1-Click Microsoft & Offline Auth**: Sign in with Microsoft via embedded OAuth2 popup (zero Client ID setup required) or create deterministic UUID v3 Offline accounts.
- **`GoSync` Cross-Device Sync (PC ↔ Mobile & Mobile ↔ Mobile)**: Synchronize installations over local Wi-Fi (`http://<ip>:25588/gosync`) or portable `.gosync.json` manifests (~15 KB metadata delta) while keeping device-specific RAM and Renderer settings isolated.
- **1-Click In-App `.apk` Self-Updater**: Automatically checks `TonnamStudio/GoLauncher-Mobile` on startup and installs updates in one tap.

---

## 📥 Installation

1. Download [**`GoLauncher-Mobile_1.1.0_arm64-v8a.apk`**](https://github.com/TonnamStudio/GoLauncher-Mobile/raw/main/apk/GoLauncher-Mobile_1.1.0_arm64-v8a.apk) onto your Android device (`Android 8.0+`, `64-bit ARM`).
2. Open the `.apk` to install **GoLauncher**.
3. Future updates can be downloaded and installed directly inside GoLauncher via the **Update** button in the bottom-left sidebar.

---

## 💻 Building from Source

```powershell
# 1. Compile ARM64 Rust Core (libgolauncher_core.so)
cargo build --manifest-path rust-core/Cargo.toml --target aarch64-linux-android --release

# 2. Build Android Release APK
./gradlew assembleRelease
```

---

## 💖 Support the Developer

If you enjoy using **GoLauncher Mobile** and want to support ongoing development, FPS optimizations, and cross-platform updates:

[![Support Tonnam Studio](https://img.shields.io/badge/Support%20on%20EZDonate-tonnamlnwza007-ec4899?style=for-the-badge&logo=heart)](https://ezdn.link/tonnamlnwza007)

👉 **Donate / Support here:** https://ezdn.link/tonnamlnwza007

---

## 📄 License

Distributed under the license specified in [`LICENSE`](LICENSE).  
Crafted by **Tonnam Studio**.
