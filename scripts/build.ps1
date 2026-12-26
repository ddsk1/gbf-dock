param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Platform = "$env:ANDROID_HOME\platforms\android-35",
    [string]$Tools = "$env:ANDROID_HOME\build-tools\35.0.0",
    [string]$Deps = "",
    [string[]]$Live = @()
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $root
if (!$Deps) { $Deps = "$root\build\deps" }
$android = "$Platform\android.jar"
$bin = "$JavaHome\bin"
foreach ($f in @($android, "$Tools\aapt2.exe", "$Tools\lib\d8.jar", "$bin\javac.exe")) {
    if (!(Test-Path -LiteralPath $f -PathType Leaf)) { throw "Missing build tool $f" }
}
function Invoke-BuildTool([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Executable failed (exit $LASTEXITCODE)" }
}
$artifacts = [ordered]@{
    'com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0'='B1050081B14BB7A3A7E55A4D3EF01B5DCFABC453B4573A4FC019767191D5F4E0'
    'com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0'='67543F0736FC422AE927ED0E504B98BC5E269FDA0D3500579337CB713DA28412'
    'org/jetbrains/kotlin/kotlin-stdlib/1.9.10/kotlin-stdlib-1.9.10'='55E989C512B80907799F854309F3BC7782C5B3D13932442D0379D5C472711504'
    'org/jetbrains/annotations/13.0/annotations-13.0'='ACE2A10DC8E2D5FD34925ECAC03E4988B2C0F851650C94B8CEF49BA1BD111478'
}
$work = "$root\build\run-$([guid]::NewGuid().ToString('N'))"
$null = New-Item -ItemType Directory -Force -Path $Deps,"$work\gen","$work\classes","$work\dex","$work\resources","$root\.keys"
$jars = @(foreach ($path in $artifacts.Keys) {
    $jar = "$Deps\$(Split-Path $path -Leaf).jar"
    if (!(Test-Path -LiteralPath $jar)) {
        Invoke-BuildTool curl.exe @('-fsSL','--retry','2',"https://repo.maven.apache.org/maven2/$path.jar",'-o',$jar)
    }
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne $artifacts[$path]) {
        throw "Unexpected jar checksum $jar"
    }
    (Resolve-Path -LiteralPath $jar).Path
})
$cp = $jars -join ';'
$main = "$root\app\src\main"
$source = "$main\java\local\gbf\browser"
$tests = "$root\app\src\test\java\local\gbf\browser"
Invoke-BuildTool "$bin\javac.exe" @('-encoding','UTF-8','-cp',$cp,'-d',"$work\tests",
    "$source\AssetPolicy.java","$source\AssetCache.java","$source\ImagePool.java","$tests\CacheTest.java")
Invoke-BuildTool "$bin\java.exe" (@('-cp',"$work\tests;$cp",'local.gbf.browser.CacheTest') + $Live)

Invoke-BuildTool "$Tools\aapt2.exe" @('compile','--dir',"$main\res",'-o',"$work\res.zip")
Invoke-BuildTool "$Tools\aapt2.exe" @('link','-o',"$work\app.apk",'-I',$android,
    '--manifest',"$main\AndroidManifest.xml",'--java',"$work\gen",'-A',"$main\assets","$work\res.zip")
$sources = @(Get-ChildItem -Recurse -Path "$main\java","$work\gen" -Filter '*.java' | ForEach-Object FullName)
Invoke-BuildTool "$bin\javac.exe" (@('-encoding','UTF-8','--release','8','-cp',"$android;$cp",'-d',"$work\classes") + $sources)
Invoke-BuildTool "$bin\jar.exe" @('cf',"$work\classes.jar",'-C',"$work\classes",'.')
Invoke-BuildTool "$bin\java.exe" (@('-cp',"$Tools\lib\d8.jar",'com.android.tools.r8.D8','--release',
    '--min-api','26','--lib',$android,'--output',"$work\dex","$work\classes.jar") + $jars)
Push-Location "$work\resources"
try {
    Invoke-BuildTool "$bin\jar.exe" @('xf',$jars[0],'okhttp3/internal/publicsuffix/publicsuffixes.gz','okhttp3/internal/publicsuffix/NOTICE')
    Invoke-BuildTool "$bin\jar.exe" @('uf',"$work\app.apk",'-C',"$work\dex",'classes.dex','okhttp3')
} finally { Pop-Location }
Invoke-BuildTool "$Tools\zipalign.exe" @('-p','-f','4',"$work\app.apk","$work\aligned.apk")

# Sign with a persistent personal test key. Keep key material out of the source archive.
$ks = "$root\.keys\gbf-cache.p12"
$secret = "$root\.keys\pass.dpapi"
$apk = "$root\build\GBF-Dock-0.3.5.apk"
$signer = "$Tools\lib\apksigner.jar"
if (!(Test-Path -LiteralPath $secret)) {
    if (Test-Path -LiteralPath $ks) { throw 'Signing key exists without its saved password.' }
    $random = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($random) } finally { $rng.Dispose() }
    ConvertTo-SecureString ([Convert]::ToBase64String($random)) -AsPlainText -Force |
        ConvertFrom-SecureString | Set-Content -Encoding Ascii -LiteralPath $secret
}
$secure = ConvertTo-SecureString (Get-Content -LiteralPath $secret)
$env:GBF_BUILD_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
try {
    if (!(Test-Path -LiteralPath $ks)) {
        Invoke-BuildTool "$bin\keytool.exe" @('-genkeypair','-keystore',$ks,'-storetype','PKCS12',
            '-storepass:env','GBF_BUILD_PASSWORD','-alias','browser','-keyalg','RSA','-keysize','3072',
            '-validity','9000','-dname','CN=Local GBF Browser Test')
    }
    Invoke-BuildTool "$bin\java.exe" @('-jar',$signer,'sign','--ks',$ks,'--ks-pass','env:GBF_BUILD_PASSWORD',
        '--v4-signing-enabled','false','--out',"$work\signed.apk","$work\aligned.apk")
} finally { Remove-Item Env:GBF_BUILD_PASSWORD }
Invoke-BuildTool "$bin\java.exe" @('-jar',$signer,'verify','--verbose','--print-certs',"$work\signed.apk")
Invoke-BuildTool "$Tools\zipalign.exe" @('-c','-p','4',"$work\signed.apk")
$manifest = (Invoke-BuildTool "$Tools\aapt2.exe" @('dump','xmltree',"$work\signed.apk",'--file','AndroidManifest.xml')) -join [Environment]::NewLine
if ($manifest -notmatch 'package="local\.gbf\.browser"' -or
    $manifest -match 'skyleap|BROWSABLE|android.intent.action.VIEW|sharedUserId|E: (provider|receiver|service)' -or
    $manifest -notmatch 'android.intent.category.LAUNCHER' -or
    $manifest -notmatch 'android.permission.INTERNET' -or
    ([regex]::Matches($manifest,'E: uses-permission')).Count -ne 1) {
    throw "Unexpected permissions or app identity in APK. Inspect $work\signed.apk."
}
$manifest | Set-Content -Encoding utf8 "$root\build\manifest.txt"
Copy-Item -LiteralPath "$work\signed.apk" -Destination $apk -Force
Get-FileHash -LiteralPath $apk -Algorithm SHA256 | Format-List
