# Dong goi app thanh file cai dat Windows (.exe) va ban portable (.zip).
# (Viet khong dau vi PowerShell 5.1 doc sai tieng Viet trong file khong BOM)
#
# Chay:  powershell -ExecutionPolicy Bypass -File packaging\build-exe.ps1 [-Version 1.0.3]
# Can:   JDK 21 (co jpackage), Maven, Node.js, mang Internet.
# Ra:    dist\VideoDownloader-Setup-<version>.exe, dist\VideoDownloader-<version>-portable.zip
param([string]$Version = "1.0.2")

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$AppName = "VideoDownloader"
# KHONG doi ma nay: Windows dua vao no de biet day la ban nang cap cua cung 1 app
$UpgradeUuid = "6f0c7c0e-5c1b-4d0e-9a53-2d1f6f3b8a71"

$Root  = Split-Path $PSScriptRoot -Parent
$Cache = Join-Path $PSScriptRoot ".cache"
$Build = Join-Path $PSScriptRoot "build"
$Dist  = Join-Path $Root "dist"
$InputDir = Join-Path $Build "input"
$Tools = Join-Path $InputDir "tools"

function Assert-Ok([string]$Step) {
    if ($LASTEXITCODE -ne 0) { throw "$Step that bai (exit $LASTEXITCODE)" }
}

if (Test-Path $Build) { Remove-Item $Build -Recurse -Force }
New-Item -ItemType Directory -Force $Cache, $Build, $Dist | Out-Null

Write-Host "[1/6] Build giao dien Angular"
Push-Location (Join-Path $Root "frontend")
try {
    if (-not (Test-Path "node_modules")) { npm ci; Assert-Ok "npm ci" }
    npm run build:prod; Assert-Ok "ng build"
} finally { Pop-Location }

Write-Host "[2/6] Build backend"
$Target = Join-Path $Build "maven"
mvn -q -f (Join-Path $Root "backend\pom.xml") package -DskipTests -Pdesktop "-DbuildDirectory=$Target"
Assert-Ok "mvn package"
$Jar = Join-Path $Target "youtube-playlist-downloader-1.0.0.jar"
# Tach thu vien ra ngoai de app khoi dong nhanh hon
java "-Djarmode=tools" -jar $Jar extract --destination $InputDir
Assert-Ok "Giai nen jar"
$MainJar = Split-Path $Jar -Leaf

Write-Host "[3/6] Chuan bi yt-dlp, ffmpeg, Playwright driver (kem node.exe)"
New-Item -ItemType Directory -Force $Tools | Out-Null
Copy-Item (Join-Path $Root "backend\ffmpeg.exe") $Tools

$YtBase = "https://github.com/yt-dlp/yt-dlp/releases/latest/download"
$YtDlp = Join-Path $Tools "yt-dlp.exe"
$Sums = Join-Path $Build "SHA2-256SUMS"
Invoke-WebRequest "$YtBase/SHA2-256SUMS" -OutFile $Sums -UseBasicParsing
Invoke-WebRequest "$YtBase/yt-dlp.exe" -OutFile $YtDlp -UseBasicParsing
$Expected = ((Get-Content $Sums | Where-Object { $_ -match '\syt-dlp\.exe$' }) -split '\s+')[0]
if (-not $Expected -or (Get-FileHash $YtDlp -Algorithm SHA256).Hash -ne $Expected) { throw "yt-dlp.exe sai ma SHA256" }

# driver-bundle chua driver cho moi he dieu hanh (~190MB), chi lay phan Windows
$Bundle = Get-Item (Join-Path $InputDir "lib\driver-bundle-*.jar")
$DriverTmp = Join-Path $Build "driver"
New-Item -ItemType Directory -Force $DriverTmp | Out-Null
Push-Location $DriverTmp
try { jar xf $Bundle.FullName driver/win32_x64; Assert-Ok "Giai nen driver" } finally { Pop-Location }
Move-Item (Join-Path $DriverTmp "driver\win32_x64") (Join-Path $Tools "playwright-driver")
Remove-Item $Bundle.FullName

# Chot an toan: khong bao gio dong goi file dang nhap Google
foreach ($f in Get-ChildItem $InputDir -Recurse -Filter "client_secret*") { throw "Lo file bi mat: $($f.FullName)" }
$Entries = jar tf (Join-Path $InputDir $MainJar)
if ($Entries -match 'client_secret') { throw "Trong jar co client_secret" }

Write-Host "[4/6] Tao ban chay (app-image)"
$Image = Join-Path $Build "image"
$JavaModules = "java.se,jdk.unsupported,jdk.crypto.ec,jdk.crypto.mscapi,jdk.charsets,jdk.localedata,jdk.zipfs,jdk.management,jdk.httpserver"
jpackage --type app-image --name $AppName --app-version $Version --vendor "khnguyendinh" `
    --description "Video Downloader" --icon (Join-Path $PSScriptRoot "app.ico") `
    --input $InputDir --main-jar $MainJar --main-class com.downloader.DownloaderApplication `
    --add-modules $JavaModules `
    --java-options "-Dapp.desktop=true" --java-options '-Dapp.tools=$APPDIR\tools' `
    --java-options "-Xmx512m" --dest $Image
Assert-Ok "jpackage app-image"

Write-Host "[5/6] Nen ban portable"
$Zip = Join-Path $Dist "$AppName-$Version-portable.zip"
if (Test-Path $Zip) { Remove-Item $Zip }
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::CreateFromDirectory((Join-Path $Image $AppName), $Zip, "Optimal", $true)

Write-Host "[6/6] Tao file cai dat"
# jpackage cua JDK 21 can WiX 3; tai ban zip, khong cai vao may
$Wix = Join-Path $Cache "wix314"
if (-not (Test-Path (Join-Path $Wix "candle.exe"))) {
    $WixZip = Join-Path $Cache "wix314.zip"
    Invoke-WebRequest "https://github.com/wixtoolset/wix3/releases/download/wix3141rtm/wix314-binaries.zip" -OutFile $WixZip -UseBasicParsing
    # Ma SHA256 trung voi ma Tauri va Scoop cong bo cho cung file nay
    $WixHash = "6AC824E1642D6F7277D0ED7EA09411A508F6116BA6FAE0AA5F2C7DAA2FF43D31"
    if ((Get-FileHash $WixZip -Algorithm SHA256).Hash -ne $WixHash) { throw "wix314.zip sai ma SHA256" }
    Expand-Archive $WixZip $Wix -Force
}
$env:PATH = "$Wix;$env:PATH"
# Cai vao Program Files (can quyen admin), khong cho chon thu muc khac: Java khong chay duoc
# khi duong dan cai co dau tieng Viet, vd C:\Users\<ten co dau>\AppData\Local
$Out = Join-Path $Build "installer"
jpackage --type exe --name $AppName --app-version $Version --vendor "khnguyendinh" `
    --description "Video Downloader" --icon (Join-Path $PSScriptRoot "app.ico") `
    --app-image (Join-Path $Image $AppName) `
    --win-menu --win-shortcut `
    --win-upgrade-uuid $UpgradeUuid --dest $Out
Assert-Ok "jpackage exe"
$Setup = Join-Path $Dist "$AppName-Setup-$Version.exe"
Move-Item (Join-Path $Out "$AppName-$Version.exe") $Setup -Force

Write-Host ""
Write-Host "XONG:"
Get-Item $Setup, $Zip | ForEach-Object { "  {0}  ({1:N0} MB)" -f $_.FullName, ($_.Length / 1MB) }
