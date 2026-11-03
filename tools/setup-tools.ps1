# Sets up everything needed to build the app and try it in the Android emulator, in one folder
# (default C:\dlbuild, nothing installed system-wide): JDK 17, Android SDK (platform 36,
# platform-tools, emulator) and an Android 14 x86_64 virtual device "DoniaLink".
# Safe to run again: only missing parts are downloaded.
param([string]$Tools = "C:\dlbuild")
$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue" # Invoke-WebRequest is very slow with the progress bar

New-Item -ItemType Directory -Force $Tools | Out-Null

function Get-Zip($url, $dest) {
    $zip = Join-Path $Tools "download.zip"
    "Downloading $url"
    Invoke-WebRequest $url -OutFile $zip
    New-Item -ItemType Directory -Force $dest | Out-Null
    tar -xf $zip -C $dest
    Remove-Item $zip
}

# JDK 17
if (-not (Get-ChildItem $Tools -Directory -Filter "jdk*" -ErrorAction SilentlyContinue)) {
    Get-Zip "https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse" $Tools
}
$env:JAVA_HOME = (Get-ChildItem $Tools -Directory -Filter "jdk*")[0].FullName
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

# Android command-line tools (sdkmanager, avdmanager)
$sdk = "$Tools\sdk"
$env:ANDROID_HOME = $sdk
$latest = "$sdk\cmdline-tools\latest"
if (-not (Test-Path "$latest\bin\sdkmanager.bat")) {
    Get-Zip "https://dl.google.com/android/repository/commandlinetools-win-16111833_latest.zip" "$sdk\cmdline-tools"
    Rename-Item "$sdk\cmdline-tools\cmdline-tools" "latest"
}
$sdkmanager = "$latest\bin\sdkmanager.bat"
$avdmanager = "$latest\bin\avdmanager.bat"

$image = "system-images;android-34;default;x86_64"
# Quoted again: sdkmanager is a .bat, and cmd would split the names at the ";".
$q = { param($s) '"' + $s + '"' }
"y`n" * 20 | & $sdkmanager --licenses | Out-Null
& $sdkmanager --install "platform-tools" "emulator" (& $q "platforms;android-36") (& $q $image)
if ($LASTEXITCODE) { throw "sdkmanager failed" }

# Virtual device: 2 GB RAM (fits on an 8 GB PC), tablet-like screen in landscape like a POS
$env:ANDROID_AVD_HOME = "$Tools\avd"
New-Item -ItemType Directory -Force $env:ANDROID_AVD_HOME | Out-Null
if (-not (Test-Path "$env:ANDROID_AVD_HOME\DoniaLink.ini")) {
    "no" | & $avdmanager create avd -n DoniaLink -k (& $q $image) -d "pixel_tablet"
    if ($LASTEXITCODE) { throw "avdmanager failed" }
    $cfg = "$env:ANDROID_AVD_HOME\DoniaLink.avd\config.ini"
    $lines = Get-Content $cfg | Where-Object { $_ -notmatch '^(hw\.ramSize|hw\.keyboard|vm\.heapSize|disk\.dataPartition\.size)=' }
    $lines += "hw.ramSize=2048", "vm.heapSize=256", "hw.keyboard=yes", "disk.dataPartition.size=4G"
    Set-Content $cfg $lines
}

""
"Done. Tools in $Tools"
& "$sdk\emulator\emulator.exe" -accel-check
