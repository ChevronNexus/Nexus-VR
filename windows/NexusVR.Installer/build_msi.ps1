<#
.SYNOPSIS
Packages the prebuilt self-contained NexusVR.Desktop win-x64 output into a signed-ready
Per-User Windows Installer (.msi) package using WiX Toolset v3.14.
#>
param(
    [string]$SourceDir = (Join-Path $PSScriptRoot "..\NexusVR.Desktop\bin\x64\Debug\net8.0-windows10.0.19041.0\win-x64"),
    [string]$OutputMsi = (Join-Path $PSScriptRoot "out\NexusVR-Desktop-v0.5.6-beta-x64.msi"),
    [string]$ProductVersion = "0.5.6.0",
    [string]$WixBinDir = "$env:LOCALAPPDATA\NexusToolchain\wix314"
)

$ErrorActionPreference = "Stop"

if ($ProductVersion -notmatch '^\d+\.\d+\.\d+(\.\d+)?$') {
    throw "ProductVersion '$ProductVersion' must be numeric A.B.C or A.B.C.D for Windows Installer."
}

$installerRoot = $PSScriptRoot
$sourceFull = [System.IO.Path]::GetFullPath($SourceDir)
$mainExe = Join-Path $sourceFull "NexusVR.Desktop.exe"
if (-not (Test-Path $mainExe)) {
    throw "NexusVR.Desktop.exe not found at: $mainExe"
}

$heatExe = Join-Path $WixBinDir "heat.exe"
$candleExe = Join-Path $WixBinDir "candle.exe"
$lightExe = Join-Path $WixBinDir "light.exe"
foreach ($tool in @($heatExe, $candleExe, $lightExe)) {
    if (-not (Test-Path $tool)) {
        throw "Required WiX tool not found: $tool"
    }
}

$buildDir = Join-Path $installerRoot "build"
$stagingDir = Join-Path $buildDir "staging"
$outFull = [System.IO.Path]::GetFullPath($OutputMsi)
$outDir = Split-Path -Parent $outFull
New-Item -ItemType Directory -Force -Path $buildDir, $outDir | Out-Null

# 1. Clean staging copy excluding runtime WebView2 user cache, PDB symbols, and NexusVR.Desktop.exe (authored directly in Product.wxs)
if (Test-Path $stagingDir) {
    Remove-Item -Recurse -Force $stagingDir
}
New-Item -ItemType Directory -Force -Path $stagingDir | Out-Null

Write-Host "Staging runtime files from: $sourceFull"
$robocopyArgs = @(
    $sourceFull,
    $stagingDir,
    "/E",
    "/R:2", "/W:1",
    "/NFL", "/NDL", "/NJH", "/NJS", "/NP",
    "/XD", "NexusVR.Desktop.exe.WebView2",
    "/XF", "NexusVR.Desktop.exe", "*.pdb", "*.wixpdb", "*.msi", "*.cab"
)
& robocopy @robocopyArgs | Out-Null
if ($LASTEXITCODE -gt 7) {
    throw "robocopy staging failed with exit code $LASTEXITCODE"
}

$stagedFileCount = (Get-ChildItem -Path $stagingDir -Recurse -File | Measure-Object).Count
if ($stagedFileCount -eq 0) {
    throw "No dependency files found under: $sourceFull"
}
Write-Host "Staged dependency files: $stagedFileCount (excluding NexusVR.Desktop.exe)"

# 2. Generate branding assets (.ico, WiX UI BMPs, License.rtf)
$logoPath = Join-Path $sourceFull "Assets\NVR_Logo.jpg"
if (-not (Test-Path $logoPath)) {
    $logoPath = Join-Path $installerRoot "..\NexusVR.Desktop\Assets\NVR_Logo.jpg"
}
if (-not (Test-Path $logoPath)) {
    throw "Nexus VR logo image not found at: $logoPath"
}
$licenseTxt = Join-Path $installerRoot "..\..\LICENSE"
if (-not (Test-Path $licenseTxt)) {
    throw "LICENSE file not found at: $licenseTxt"
}
$genScript = Join-Path $installerRoot "generate_assets.py"

Write-Host "Generating MSI branding assets..."
& python $genScript --logo $logoPath --license $licenseTxt --out-dir $buildDir
if ($LASTEXITCODE -ne 0) {
    throw "generate_assets.py failed with exit code $LASTEXITCODE"
}

# 3. Harvest staged directory tree with WiX heat.exe
$harvestedWxs = Join-Path $buildDir "HarvestedFiles.wxs"
Write-Host "Harvesting staged tree with heat.exe..."
& $heatExe dir $stagingDir -nologo -gg -scom -sreg -sfrag -srd -dr INSTALLFOLDER -cg HarvestedRuntimeFiles -var var.StagingDir -out $harvestedWxs
if ($LASTEXITCODE -ne 0) {
    throw "heat.exe failed with exit code $LASTEXITCODE"
}

# 4. Patch harvested components for Per-User ICE38/ICE64 compliance (HKCU KeyPath + RemoveFolder on every subdirectory)
Write-Host "Applying Per-User HKCU KeyPath & RemoveFolder rules to harvested tree..."
[xml]$xml = Get-Content -Path $harvestedWxs -Encoding UTF8
$wixNs = "http://schemas.microsoft.com/wix/2006/wi"
$nsMgr = New-Object System.Xml.XmlNamespaceManager($xml.NameTable)
$nsMgr.AddNamespace("w", $wixNs)

$compGroup = $xml.SelectSingleNode("//w:ComponentGroup[@Id='HarvestedRuntimeFiles']", $nsMgr)
if (-not $compGroup) {
    throw "HarvestedRuntimeFiles ComponentGroup not found in $harvestedWxs"
}

# Move KeyPath from <File> to an HKCU <RegistryValue> on each harvested component
$components = $xml.SelectNodes("//w:Component", $nsMgr)
foreach ($comp in $components) {
    $compId = $comp.GetAttribute("Id")
    $files = $comp.SelectNodes("w:File", $nsMgr)
    foreach ($f in $files) {
        if ($f.HasAttribute("KeyPath")) {
            $f.RemoveAttribute("KeyPath")
        }
    }
    $reg = $xml.CreateElement("RegistryValue", $wixNs)
    $reg.SetAttribute("Root", "HKCU")
    $reg.SetAttribute("Key", "Software\ChevronNexus\NexusVR\Files")
    $reg.SetAttribute("Name", $compId)
    $reg.SetAttribute("Type", "integer")
    $reg.SetAttribute("Value", "1")
    $reg.SetAttribute("KeyPath", "yes")
    [void]$comp.AppendChild($reg)
}

# Add RemoveFolder cleanup component for every subdirectory created under INSTALLFOLDER
$dirRef = $xml.SelectSingleNode("//w:DirectoryRef[@Id='INSTALLFOLDER']", $nsMgr)
$subDirs = $xml.SelectNodes("//w:DirectoryRef[@Id='INSTALLFOLDER']//w:Directory", $nsMgr)
$dirIdx = 0
foreach ($dirNode in $subDirs) {
    $dirId = $dirNode.GetAttribute("Id")
    if (-not $dirId) { continue }
    $dirIdx++
    $cleanCompId = "DirCleanup_$dirIdx"
    $remId = "RemDir_$dirIdx"

    $cleanComp = $xml.CreateElement("Component", $wixNs)
    $cleanComp.SetAttribute("Id", $cleanCompId)
    $cleanComp.SetAttribute("Guid", "*")

    $rem = $xml.CreateElement("RemoveFolder", $wixNs)
    $rem.SetAttribute("Id", $remId)
    $rem.SetAttribute("Directory", $dirId)
    $rem.SetAttribute("On", "uninstall")
    [void]$cleanComp.AppendChild($rem)

    $reg = $xml.CreateElement("RegistryValue", $wixNs)
    $reg.SetAttribute("Root", "HKCU")
    $reg.SetAttribute("Key", "Software\ChevronNexus\NexusVR\Dirs")
    $reg.SetAttribute("Name", $dirId)
    $reg.SetAttribute("Type", "integer")
    $reg.SetAttribute("Value", "1")
    $reg.SetAttribute("KeyPath", "yes")
    [void]$cleanComp.AppendChild($reg)

    [void]$dirRef.AppendChild($cleanComp)

    $compRef = $xml.CreateElement("ComponentRef", $wixNs)
    $compRef.SetAttribute("Id", $cleanCompId)
    [void]$compGroup.AppendChild($compRef)
}

$xml.Save($harvestedWxs)

# 5. Compile WiX sources with candle.exe (explicit .wixobj outputs avoid trailing-backslash quote bugs)
$productWxs = Join-Path $installerRoot "Product.wxs"
$objDir = Join-Path $buildDir "obj"
New-Item -ItemType Directory -Force -Path $objDir | Out-Null
$productWixobj = Join-Path $objDir "Product.wixobj"
$harvestedWixobj = Join-Path $objDir "HarvestedFiles.wixobj"

Write-Host "Compiling WiX sources (candle.exe)..."
foreach ($srcWxs in @(
    @{ In = $productWxs; Out = $productWixobj },
    @{ In = $harvestedWxs; Out = $harvestedWixobj }
)) {
    & $candleExe -nologo -arch x64 `
        -ext WixUIExtension -ext WixUtilExtension `
        "-dProductVersion=$ProductVersion" `
        "-dMainExePath=$mainExe" `
        "-dStagingDir=$stagingDir" `
        "-dAssetsBuildDir=$buildDir" `
        -out $srcWxs.Out `
        $srcWxs.In
    if ($LASTEXITCODE -ne 0) {
        throw "candle.exe failed on $($srcWxs.In) with exit code $LASTEXITCODE"
    }
}

# 6. Link and validate MSI with light.exe
# Suppress ICE03 (WinUI 3 multi-language PE headers & modern Win10/11 LCIDs 1152/1153/1169),
# ICE61 (AllowSameVersionUpgrades="yes" so same-version beta rebuilds replace prior installs cleanly),
# and ICE91 (expected informational warning for strictly Per-User LocalAppDataFolder installs)
$wixPdb = Join-Path $buildDir ([System.IO.Path]::GetFileNameWithoutExtension($outFull) + ".wixpdb")
if (Test-Path (Join-Path $outDir "*.wixpdb")) {
    Remove-Item -Force (Join-Path $outDir "*.wixpdb")
}
Write-Host "Linking & validating MSI package (light.exe)..."
& $lightExe -nologo `
    -ext WixUIExtension -ext WixUtilExtension `
    -cultures:en-us `
    -sice:ICE03 -sice:ICE61 -sice:ICE91 `
    -b $stagingDir -b $buildDir `
    -pdbout $wixPdb `
    -out $outFull `
    $productWixobj $harvestedWixobj
if ($LASTEXITCODE -ne 0) {
    throw "light.exe failed with exit code $LASTEXITCODE"
}

$msiInfo = Get-Item $outFull
Write-Host ("MSI_BUILT_OK Path={0} SizeMB={1:N2}" -f $msiInfo.FullName, ($msiInfo.Length / 1MB))
