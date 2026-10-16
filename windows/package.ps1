# Builds the installer:  windows\package.ps1  →  windows\build\installer\LimCore-Setup-<version>.exe
# Release build, then a folder with LimCore.exe, Qt (windeployqt), the MSVC runtime, resources\
# (limcore-core.exe, wintun.dll, geo data) and Uninstall.exe, appended to the setup stub by
# limcore-pack (setup\: the stub unpacks it and runs LimCore.exe --setup, the installer's window).
param([switch]$NoBuild)
$ErrorActionPreference = "Stop"

$here = $PSScriptRoot
$qt = if ($env:LIMCORE_QT) { $env:LIMCORE_QT } else { "$env:USERPROFILE\.limcore-tools\qt\6.8.3\msvc2022_64" }
$version = (Select-String -Path "$here\CMakeLists.txt" -Pattern 'project\(LimCore VERSION ([0-9.]+)').Matches[0].Groups[1].Value

if (-not $NoBuild) {
    & "$here\build.ps1" -Config Release -NoTests
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
}
$release = "$here\build\Release"
$stage = "$here\build\package\LimCore"
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
New-Item -ItemType Directory -Force "$stage\resources" | Out-Null

Copy-Item "$release\LimCore.exe" $stage
# The stub without an app is the uninstaller.
Copy-Item "$release\LimCore-Setup-stub.exe" "$stage\Uninstall.exe"
foreach ($f in "limcore-core.exe", "wintun.dll", "ciadpi.exe", "sing-box.exe", "tun2proxy-bin.exe", "mullvad-split-tunnel.sys", "geoip.dat", "geosite.dat") { Copy-Item "$release\resources\$f" "$stage\resources" }

# Qt's libraries, plugins and the QML modules the interface imports. Its warnings go to stderr,
# which Windows PowerShell would turn into errors.
$ErrorActionPreference = "Continue"
& "$qt\bin\windeployqt.exe" --release --qmldir "$here\qml" --no-translations --no-opengl-sw --no-compiler-runtime "$stage\LimCore.exe"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
$ErrorActionPreference = "Stop"

# The MSVC runtime next to the exe, so no separate redistributable is needed.
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -property installationPath
$crt = Get-ChildItem "$vs\VC\Redist\MSVC" -Directory | Sort-Object Name -Descending |
    ForEach-Object { Get-ChildItem "$($_.FullName)\x64" -Directory -Filter "Microsoft.VC*.CRT" -ErrorAction SilentlyContinue } |
    Select-Object -First 1
if (-not $crt) { throw "MSVC runtime (VC\Redist) not found" }
Copy-Item "$($crt.FullName)\*.dll" $stage

$out = "$here\build\installer"
New-Item -ItemType Directory -Force $out | Out-Null
& "$release\limcore-pack.exe" "$release\LimCore-Setup-stub.exe" $stage "$out\LimCore-Setup-$version.exe"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Write-Host "$out\LimCore-Setup-$version.exe"
