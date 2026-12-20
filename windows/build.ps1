# Builds the Qt app and runs its tests:  windows\build.ps1 [-Config Release|Debug] [-NoTests] [-SelfTest]
# -SelfTest also runs the interface self-test (7 minutes, opens windows and needs the focus).
# Needs the MSVC build tools, Qt 6.8 for msvc2022_64 ($env:LIMCORE_QT or
# ~\.limcore-tools\qt\6.8.3\msvc2022_64), CMake and Ninja (on PATH or from Python's cmake/ninja packages).
param([string]$Config = "Release", [switch]$NoTests, [switch]$SelfTest, [switch]$Clean)
$ErrorActionPreference = "Stop"

$qt = if ($env:LIMCORE_QT) { $env:LIMCORE_QT } else { "$env:USERPROFILE\.limcore-tools\qt\6.8.3\msvc2022_64" }
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -property installationPath
# The compiler's environment, set here directly: vcvars64.bat (and the DevShell module, which
# runs it) breaks on some PATH values with parentheses.
$msvc = Get-ChildItem "$vs\VC\Tools\MSVC" -Directory | Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
$kits = "${env:ProgramFiles(x86)}\Windows Kits\10"
$sdk = Get-ChildItem "$kits\Include" -Directory | Where-Object { Test-Path "$($_.FullName)\um\windows.h" } |
    Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty Name
$env:INCLUDE = (@("$msvc\include") + ("ucrt", "shared", "um", "winrt", "cppwinrt" | ForEach-Object { "$kits\Include\$sdk\$_" })) -join ";"
$env:LIB = "$msvc\lib\x64;$kits\Lib\$sdk\ucrt\x64;$kits\Lib\$sdk\um\x64"
$env:PATH = "$msvc\bin\Hostx64\x64;$kits\bin\$sdk\x64;$env:PATH"

# CMake and Ninja from pip ("py -m pip install --user cmake ninja") live in Python's Scripts folder.
foreach ($tool in "cmake", "ninja") {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        $scripts = Get-ChildItem "$env:APPDATA\Python" -Directory -Filter "Python3*" -ErrorAction SilentlyContinue |
            ForEach-Object { Join-Path $_.FullName "Scripts" } |
            Where-Object { Test-Path (Join-Path $_ "$tool.exe") } | Select-Object -First 1
        if ($scripts) { $env:PATH = "$scripts;$env:PATH" }
    }
}

$here = $PSScriptRoot
$build = Join-Path $here "build\$Config"
cmake -S $here -B $build -G Ninja "-DCMAKE_BUILD_TYPE=$Config" "-DCMAKE_PREFIX_PATH=$qt"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
if ($Clean) { cmake --build $build --clean-first } else { cmake --build $build }
if ($LASTEXITCODE) { exit $LASTEXITCODE }
if (-not $NoTests) {
    $env:PATH = "$qt\bin;$env:PATH"
    $skip = if ($SelfTest) { @() } else { @("-E", "selftest") }
    ctest --test-dir $build --output-on-failure @skip
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
}
