# Builds DoniaLink POS. Output: release\DoniaLinkPOS-arm64.apk (most devices) and
# release\DoniaLinkPOS-armv7.apk (older 32-bit devices), plus the same two as DoniaLinkPOS-offline-*.apk.
# Uses the portable JDK 17 and Android SDK in F:\dlbuild or C:\dlbuild if they are there
# (tools\setup-tools.ps1 sets them up).
# The signing key is read from ..\signing\ (outside this repo): KEEP IT and back it up,
# or future versions can't be installed over the current one.
$ErrorActionPreference = "Stop"
$tools = @("F:\dlbuild", "C:\dlbuild") | Where-Object { Test-Path $_ } | Select-Object -First 1
if ($tools) {
    $env:JAVA_HOME = (Get-ChildItem $tools -Directory -Filter "jdk*")[0].FullName
    $env:Path = "$env:JAVA_HOME\bin;$env:Path"
    $env:ANDROID_HOME = "$tools\sdk"
    $env:GRADLE_USER_HOME = "$tools\gradle-home"
}
$src = $PSScriptRoot

$ErrorActionPreference = "Continue" # Gradle prints progress on stderr
& "$src\gradlew.bat" -p $src --no-daemon assembleRelease 2>&1 | ForEach-Object { "$_" }
if ($LASTEXITCODE) { throw "gradle build failed" }
$ErrorActionPreference = "Stop"

# Two editions: online (DoniaLinkPOS-*.apk) and offline (DoniaLinkPOS-offline-*.apk).
$out = "$src\build\outputs\apk"
New-Item -ItemType Directory -Force "$src\release" | Out-Null
foreach ($e in @(@("online", "DoniaLinkPOS"), @("offline", "DoniaLinkPOS-offline"))) {
    Copy-Item "$out\$($e[0])\release\donialink-pos-$($e[0])-arm64-v8a-release.apk" "$src\release\$($e[1])-arm64.apk" -Force
    Copy-Item "$out\$($e[0])\release\donialink-pos-$($e[0])-armeabi-v7a-release.apk" "$src\release\$($e[1])-armv7.apk" -Force
}
Get-ChildItem "$src\release\*.apk" | ForEach-Object { "{0}  {1:N1} MB" -f $_.Name, ($_.Length / 1MB) }
