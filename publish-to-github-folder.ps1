$ErrorActionPreference = "Stop"
$SourceDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$GithubDir = "D:\Tonnam Studio\GoLauncher\Mobile\Github\GoLauncher Mobile"

if (-not (Test-Path "$GithubDir\.git")) {
    throw "Git repository not found at $GithubDir"
}

# Read versionName from app/build.gradle.kts
$gradleText = Get-Content "$SourceDir\app\build.gradle.kts" -Raw
if ($gradleText -match 'versionName\s*=\s*"([^"]+)"') {
    $ver = $Matches[1]
} else {
    $ver = "1.0.0"
}

$apkName = "GoLauncher-Mobile_${ver}_arm64-v8a.apk"
$apkSrc = "$SourceDir\release-apk\$apkName"

$manifest = [ordered]@{
    version     = $ver
    title       = "GoLauncher Mobile $ver"
    notes       = "GoLauncher Mobile ${ver}: Major Mobile FPS Overhaul - Zero-Skia Native SurfaceView, Android ADPF 120Hz CPU/GPU Boost, EGL NO_ERROR/ES3, MobileGlues v2.0.1.1 (ignoreError=2 + 128MB shader cache + TimerQuery OFF), bundled LTW renderer, uncapped VSync, 120Hz unlock, Render-Thread-only core pinning, buffered stdio logger, Zero-Barrier ParallelGC + C2 JIT + LWJGL NoChecks."
    publishedAt = (Get-Date -Format "yyyy-MM-dd")
    assetName   = $apkName
    apkUrl      = "https://github.com/TonnamStudio/GoLauncher-Mobile/raw/main/apk/$apkName"
}
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText("$SourceDir\version.json", ($manifest | ConvertTo-Json -Depth 4), $utf8NoBom)

$readmePath = "$SourceDir\README.md"
if (Test-Path $readmePath) {
    $readme = [System.IO.File]::ReadAllText($readmePath)
    $readme = $readme -replace "version-[0-9]+\.[0-9]+\.[0-9]+-10b981", "version-$ver-10b981"
    $readme = $readme -replace "GoLauncher-Mobile_[0-9]+\.[0-9]+\.[0-9]+_arm64-v8a\.apk", $apkName
    $readme = $readme -replace "Download GoLauncher Mobile [0-9]+\.[0-9]+\.[0-9]+", "Download GoLauncher Mobile $ver"
    [System.IO.File]::WriteAllText($readmePath, $readme, $utf8NoBom)
}

# Clean destination except .git, LICENSE, .gitattributes
Get-ChildItem -Force $GithubDir | Where-Object {
    $_.Name -notin @(".git", "LICENSE", ".gitattributes")
} | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue

# Sync source project (excluding heavy build caches and compiled .so binaries)
robocopy $SourceDir $GithubDir /E /XD .gradle build .cxx target .git release-apk jniLibs /XF local.properties *.log /NFL /NDL /NJH /NJS | Out-Null

if (Test-Path $apkSrc) {
    New-Item -ItemType Directory -Force -Path "$GithubDir\apk" | Out-Null
    Copy-Item $apkSrc "$GithubDir\apk\$apkName" -Force
}

Write-Host "Synced GoLauncher Mobile v$ver + apk/$apkName to $GithubDir"
