# Builds the installer:  windows\package.ps1  →  windows\build\installer\LimCore-Setup-<version>.exe
# Release build, then a folder with LimCore.exe, Qt (windeployqt), the MSVC runtime and resources\
# (limcore-core.exe, wintun.dll, geo data), packed by Inno Setup (installer\limcore.iss; ISCC from
# LIMCORE_ISCC or ~\.limcore-tools\innosetup).
param([switch]$NoBuild)
$ErrorActionPreference = "Stop"

$here = $PSScriptRoot
$qt = if ($env:LIMCORE_QT) { $env:LIMCORE_QT } else { "$env:USERPROFILE\.limcore-tools\qt\6.8.3\msvc2022_64" }
$iscc = if ($env:LIMCORE_ISCC) { $env:LIMCORE_ISCC } else { "$env:USERPROFILE\.limcore-tools\innosetup\ISCC.exe" }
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
foreach ($f in "limcore-core.exe", "wintun.dll", "geoip.dat", "geosite.dat") { Copy-Item "$release\resources\$f" "$stage\resources" }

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
& $iscc /Q "/DAppVersion=$version" "/DSourceDir=$stage" "/DOutputDir=$out" "/DIconFile=$here\resources\limcore.ico" "$here\installer\limcore.iss"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Write-Host "$out\LimCore-Setup-$version.exe"
