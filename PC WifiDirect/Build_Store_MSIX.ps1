param (
    [string]$PackageName = "Phynex.TARGETPC",
    [string]$Publisher = "CN=0F313C17-6678-4C41-A490-8F9F49F9BB9A",
    [string]$PublisherDisplayName = "Phynex",
    [string]$Version = "2.0.0.0",
    [string]$VersionTag = "v2.0"
)

$ErrorActionPreference = "Stop"

$workspaceRoot = "f:\Webs and Apps\Finl yr Project\WiFiDirectFileTransfer-Kotlin-main"
$projectDir = Join-Path $workspaceRoot "PC WifiDirect"
$csprojPath = Join-Path $projectDir "TargetPC.csproj"
$publishDir = Join-Path $projectDir "Publish\TargetPC_Standalone"
$msixLayout = Join-Path $projectDir "msix_layout"
$manifestPath = Join-Path $msixLayout "AppxManifest.xml"
$exeSource = Join-Path $publishDir "TargetPC.exe"
$exeDest = Join-Path $msixLayout "TargetPC.exe"
$outputMsix = Join-Path $workspaceRoot "TargetPC_Store_${VersionTag}.msix"
$makeAppx = "C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\makeappx.exe"

Write-Host "==========================================" -ForegroundColor Cyan
Write-Host "  Building Microsoft Store MSIX Package   " -ForegroundColor Cyan
Write-Host "==========================================" -ForegroundColor Cyan
Write-Host "Package Name: $PackageName"
Write-Host "Publisher:    $Publisher"
Write-Host "Publisher Display Name: $PublisherDisplayName"
Write-Host "Version:      $Version"
Write-Host ""

# 1. Update AppxManifest.xml
$manifestContent = @"
<?xml version="1.0" encoding="utf-8"?>
<Package
  xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"
  xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10"
  xmlns:rescap="http://schemas.microsoft.com/appx/manifest/foundation/windows10/restrictedcapabilities"
  xmlns:desktop="http://schemas.microsoft.com/appx/manifest/desktop/windows10"
  IgnorableNamespaces="uap rescap desktop">

  <Identity
    Name="$PackageName"
    Publisher="$Publisher"
    Version="$Version"
    ProcessorArchitecture="x64" />

  <Properties>
    <DisplayName>TARGET PC</DisplayName>
    <PublisherDisplayName>$PublisherDisplayName</PublisherDisplayName>
    <Logo>Assets\StoreLogo.png</Logo>
    <Description>TARGET PC - Ultra-fast Wi-Fi Direct file sharing and messaging between PC and Android.</Description>
  </Properties>

  <Dependencies>
    <TargetDeviceFamily Name="Windows.Desktop" MinVersion="10.0.17763.0" MaxVersionTested="10.0.26100.0" />
  </Dependencies>

  <Resources>
    <Resource Language="en-us" />
  </Resources>

  <Applications>
    <Application Id="App"
      Executable="TargetPC.exe"
      EntryPoint="Windows.FullTrustApplication">
      <uap:VisualElements
        DisplayName="TARGET PC"
        Description="TARGET PC - Ultra-fast Wi-Fi Direct file sharing"
        BackgroundColor="#0B0F19"
        Square150x150Logo="Assets\Square150x150Logo.png"
        Square44x44Logo="Assets\Square44x44Logo.png">
        <uap:DefaultTile Wide310x150Logo="Assets\Wide310x150Logo.png">
          <uap:ShowNameOnTiles>
            <uap:ShowOn Tile="square150x150Logo" />
            <uap:ShowOn Tile="wide310x150Logo" />
          </uap:ShowNameOnTiles>
        </uap:DefaultTile>
        <uap:SplashScreen Image="Assets\SplashScreen.png" BackgroundColor="#0B0F19" />
      </uap:VisualElements>
    </Application>
  </Applications>

  <Capabilities>
    <Capability Name="internetClient" />
    <Capability Name="privateNetworkClientServer" />
    <rescap:Capability Name="runFullTrust" />
  </Capabilities>
</Package>
"@

Set-Content -Path $manifestPath -Value $manifestContent -Encoding UTF8
Write-Host "[1/4] Updated AppxManifest.xml with Partner Center Identity ($Version)." -ForegroundColor Green

# 2. Publish fresh self-contained TargetPC.exe
Write-Host "[2/4] Publishing latest TargetPC.exe..." -ForegroundColor Yellow
dotnet publish $csprojPath -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -o $publishDir
if ($LASTEXITCODE -ne 0) {
    throw "dotnet publish failed with exit code $LASTEXITCODE"
}

# 3. Refresh TargetPC.exe payload
Copy-Item $exeSource $exeDest -Force
Write-Host "[3/4] Synced latest TargetPC.exe payload." -ForegroundColor Green

# 4. Pack MSIX
Write-Host "[4/4] Packing TargetPC_Store_${VersionTag}.msix with makeappx.exe..." -ForegroundColor Yellow
& $makeAppx pack /d $msixLayout /p $outputMsix /o

if ($LASTEXITCODE -eq 0) {
    Write-Host ""
    Write-Host "SUCCESS! Your Microsoft Store package is ready:" -ForegroundColor Green
    Write-Host "$outputMsix" -ForegroundColor Cyan
} else {
    throw "Error packing MSIX (exit code $LASTEXITCODE)."
}
