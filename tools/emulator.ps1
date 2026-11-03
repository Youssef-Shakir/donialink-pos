# Builds the app (debug, x86_64), starts the "DoniaLink" Android emulator, installs the app and
# opens it. Run tools\setup-tools.ps1 once first.
#   .\tools\emulator.ps1            build + install + open
#   .\tools\emulator.ps1 -NoBuild   install the last build again
#   .\tools\emulator.ps1 -Wipe      start the emulator with a fresh, empty phone
#   .\tools\emulator.ps1 -Edition online   the online APK instead of the offline one
param([string]$Tools = "C:\dlbuild", [switch]$NoBuild, [switch]$Wipe, [ValidateSet("offline", "online")][string]$Edition = "offline")
$ErrorActionPreference = "Stop"

$env:JAVA_HOME = (Get-ChildItem $Tools -Directory -Filter "jdk*")[0].FullName
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:ANDROID_HOME = "$Tools\sdk"
$env:ANDROID_AVD_HOME = "$Tools\avd"
$env:GRADLE_USER_HOME = "$Tools\gradle-home"
$adb = "$Tools\sdk\platform-tools\adb.exe"
$src = Split-Path $PSScriptRoot

# Start the emulator first: it boots while the app builds.
if (-not (& $adb devices | Select-String "^emulator-")) {
    $emuArgs = @("-avd", "DoniaLink", "-gpu", "auto")
    if ($Wipe) { $emuArgs += "-wipe-data" }
    Start-Process "$Tools\sdk\emulator\emulator.exe" -ArgumentList $emuArgs
}

if (-not $NoBuild) {
    $ErrorActionPreference = "Continue" # Gradle prints progress on stderr
    & "$src\gradlew.bat" -p $src "assemble$($Edition.Substring(0,1).ToUpper() + $Edition.Substring(1))Debug" 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE) { throw "gradle build failed" }
    $ErrorActionPreference = "Stop"
}

"Waiting for the emulator to start..."
& $adb wait-for-device
while ((& $adb shell getprop sys.boot_completed 2>$null) -notmatch "1") { Start-Sleep 2 }

$apk = "$src\build\outputs\apk\$Edition\debug\donialink-pos-$Edition-x86_64-debug.apk"
& $adb install -r $apk
if ($LASTEXITCODE) { throw "install failed (a copy signed with another key? uninstall it in the emulator)" }
& $adb shell am start -n com.donialink.pos/.MainActivity | Out-Null
"Opened DoniaLink POS in the emulator."
"Odoo on this PC: use http://10.0.2.2:8069 as the address. A VPS: its normal address."
