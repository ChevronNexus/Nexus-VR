<#
.SYNOPSIS
Compiles NexusVR's native OpenVR C++ driver (driver_nexusvr.dll) with MSVC x64 ABI
and runs the OpenVrMockHostTest verification suite.
#>
param(
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"

$drvRoot = $PSScriptRoot
$llvmPkg = Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\MartinStorsjo.LLVM-MinGW.UCRT*\llvm-mingw-*\bin" | Select-Object -First 1
if (-not $llvmPkg) { throw "LLVM toolchain not found under AppData\Local\Microsoft\WinGet\Packages" }
$llvmBin = $llvmPkg.FullName

$xwin = "$env:LOCALAPPDATA\NexusToolchain\xwin-sdk"
$msvcDir = Get-ChildItem "$xwin\VC\Tools\MSVC" | Select-Object -First 1
$sdkDir = Get-ChildItem "$xwin\Windows Kits\10\Include" | Select-Object -First 1
if (-not $msvcDir -or -not $sdkDir) { throw "xwin MSVC/Windows SDK not found at $xwin" }

$msvc = $msvcDir.FullName
$sdkVer = $sdkDir.Name
$sdkLib = "$xwin\Windows Kits\10\Lib\$sdkVer"

$env:Path = "$llvmBin;$env:Path"
if (-not (Test-Path "$llvmBin\lld-link.exe")) {
    Copy-Item "$llvmBin\ld.lld.exe" "$llvmBin\lld-link.exe"
}

$outDir = "$drvRoot\driver_pkg\nexusvr\bin\win64"
$buildDir = "$drvRoot\build"
New-Item -ItemType Directory -Force -Path $outDir, $buildDir | Out-Null

$srcs = @(
    "$drvRoot\src\DllMain.cpp",
    "$drvRoot\src\IpcBridge.cpp",
    "$drvRoot\src\NexusHmdDevice.cpp",
    "$drvRoot\src\NexusControllerDevice.cpp",
    "$drvRoot\src\NexusServerDriver.cpp"
)

Write-Host "Building driver_nexusvr.dll (x86_64-pc-windows-msvc)..."
& "$llvmBin\clang.exe" --driver-mode=cl --target=x86_64-pc-windows-msvc -fuse-ld=lld `
    /std:c++17 /O2 /EHsc /MT /W4 /DUNICODE /D_UNICODE /DNOMINMAX /DWIN32_LEAN_AND_MEAN `
    /I"$drvRoot\src" /imsvc "$drvRoot\third_party\openvr" `
    /vctoolsdir "$msvc" /winsdkdir "$xwin\Windows Kits\10" /winsdkversion $sdkVer `
    $srcs /LD /Fe:"$outDir\driver_nexusvr.dll" /Fo:"$buildDir\\" `
    /link /LIBPATH:"$msvc\lib\x64" /LIBPATH:"$sdkLib\ucrt\x64" /LIBPATH:"$sdkLib\um\x64" `
    kernel32.lib user32.lib d3d11.lib dxgi.lib
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if (-not $SkipTests) {
    Write-Host "Building OpenVrMockHostTest.exe..."
    & "$llvmBin\clang.exe" --driver-mode=cl --target=x86_64-pc-windows-msvc -fuse-ld=lld `
        /std:c++17 /O2 /EHsc /MT /W4 /DUNICODE /D_UNICODE /DNOMINMAX /DWIN32_LEAN_AND_MEAN `
        /I"$drvRoot\src" /imsvc "$drvRoot\third_party\openvr" `
        /vctoolsdir "$msvc" /winsdkdir "$xwin\Windows Kits\10" /winsdkversion $sdkVer `
        "$drvRoot\tests\OpenVrMockHostTest.cpp" /Fe:"$buildDir\OpenVrMockHostTest.exe" /Fo:"$buildDir\\" `
        /link /LIBPATH:"$msvc\lib\x64" /LIBPATH:"$sdkLib\ucrt\x64" /LIBPATH:"$sdkLib\um\x64" `
        kernel32.lib d3d11.lib dxgi.lib
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host "Running OpenVrMockHostTest..."
    & "$buildDir\OpenVrMockHostTest.exe" "$outDir\driver_nexusvr.dll"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

Write-Host "OpenVR Driver built cleanly: $outDir\driver_nexusvr.dll"
