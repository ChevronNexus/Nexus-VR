<#
.SYNOPSIS
Compiles NexusMediaPipeline.dll (D3D11 VideoProcessor + Media Foundation NVENC/MFT + WASAPI Loopback)
and runs MediaPipelineTest.exe to verify live hardware encoding and audio capture.
#>
param(
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"

$root = $PSScriptRoot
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

$outDir = "$root\bin\win64"
$buildDir = "$root\build"
New-Item -ItemType Directory -Force -Path $outDir, $buildDir | Out-Null

$srcs = @(
    "$root\src\VideoPipeline.cpp",
    "$root\src\AudioPipeline.cpp"
)

Write-Host "Building NexusMediaPipeline.dll (x86_64-pc-windows-msvc)..."
& "$llvmBin\clang.exe" --driver-mode=cl --target=x86_64-pc-windows-msvc -fuse-ld=lld `
    /std:c++17 /O2 /EHsc /MT /W4 /DUNICODE /D_UNICODE /DNOMINMAX /DWIN32_LEAN_AND_MEAN /DNEXUS_MEDIA_EXPORTS `
    /I"$root\include" `
    /vctoolsdir "$msvc" /winsdkdir "$xwin\Windows Kits\10" /winsdkversion $sdkVer `
    $srcs /LD /Fe:"$outDir\NexusMediaPipeline.dll" /Fo:"$buildDir\\" `
    /link /LIBPATH:"$msvc\lib\x64" /LIBPATH:"$sdkLib\ucrt\x64" /LIBPATH:"$sdkLib\um\x64" `
    kernel32.lib user32.lib ole32.lib oleaut32.lib uuid.lib strmiids.lib d3d11.lib dxgi.lib mfplat.lib mfuuid.lib mf.lib wmcodecdspuuid.lib
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if (-not $SkipTests) {
    Write-Host "Building MediaPipelineTest.exe..."
    & "$llvmBin\clang.exe" --driver-mode=cl --target=x86_64-pc-windows-msvc -fuse-ld=lld `
        /std:c++17 /O2 /EHsc /MT /W4 /DUNICODE /D_UNICODE /DNOMINMAX /DWIN32_LEAN_AND_MEAN `
        /I"$root\include" `
        /vctoolsdir "$msvc" /winsdkdir "$xwin\Windows Kits\10" /winsdkversion $sdkVer `
        "$root\tests\MediaPipelineTest.cpp" "$outDir\NexusMediaPipeline.lib" `
        /Fe:"$buildDir\MediaPipelineTest.exe" /Fo:"$buildDir\\" `
        /link /LIBPATH:"$msvc\lib\x64" /LIBPATH:"$sdkLib\ucrt\x64" /LIBPATH:"$sdkLib\um\x64" `
        kernel32.lib ole32.lib d3d11.lib dxgi.lib
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Copy-Item "$outDir\NexusMediaPipeline.dll" "$buildDir\NexusMediaPipeline.dll" -Force
    Write-Host "Running MediaPipelineTest.exe..."
    & "$buildDir\MediaPipelineTest.exe"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

Write-Host "NexusMediaPipeline built cleanly: $outDir\NexusMediaPipeline.dll"
