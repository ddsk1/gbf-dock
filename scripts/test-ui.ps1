param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Platform = "$env:ANDROID_HOME\platforms\android-35",
    [string]$Deps = "",
    [string]$Robo = "",
    [switch]$Live
)
$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest
$root = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $root
if (!$Deps) { $Deps = "$root\build\deps" }
if (!$Robo) { $Robo = "$root\build\robo-deps" }
$work = (Get-ChildItem build\run-* -Directory | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
$bin = "$JavaHome\bin"
$source = $root.Replace('\','/')
$suite = "$work\robo"
$null = New-Item -ItemType Directory -Force -Path "$suite\com\android\tools",$Robo
Add-Type -AssemblyName System.IO.Compression.FileSystem
$classpath = @(foreach ($entry in Get-Content -LiteralPath "$PSScriptRoot\ui-deps.txt") {
    $hash, $url = $entry.Split(' ')
    $file = Join-Path $Robo ([IO.Path]::GetFileName($url))
    if (!(Test-Path -LiteralPath $file)) {
        curl.exe -fsSL --retry 2 $url -o $file
        if ($LASTEXITCODE -ne 0) { throw "Cannot retrieve $url" }
    }
    if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $hash) {
        throw "Unexpected UI test dependency checksum $file"
    }
    if ($file.EndsWith('.aar')) {
        $zip = [IO.Compression.ZipFile]::OpenRead($file)
        try {
            $file = [IO.Path]::ChangeExtension($file, 'jar')
            [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry("classes.jar"), $file, $true)
        } finally { $zip.Dispose() }
    }
    $file
})
@"
android_merged_manifest=$source/app/src/main/AndroidManifest.xml
android_merged_resources=$source/app/src/main/res
android_merged_assets=$source/app/src/main/assets
android_resource_apk=$source/build/GBF-Dock-0.3.2.apk
android_custom_package=local.gbf.browser
"@ | Set-Content -Encoding Ascii "$suite\com\android\tools\test_config.properties"
$cp = "$suite;$work\classes;$Deps\*;$Platform\android.jar;" + ($classpath -join ';')
& "$bin\javac.exe" -encoding UTF-8 -cp $cp -d $suite app\src\test\java\local\gbf\browser\BrowserTest.java
if ($LASTEXITCODE -ne 0) { throw "UI test compilation failed" }
$options = @("-Drobolectric.dependency.dir=$Robo",'-Drobolectric.offline=true')
if ($Live) {
    $options += '-Dgbf.live=https://prd-game-a-granbluefantasy.akamaized.net/assets/img/sp/touch_icon.png'
}
& "$bin\java.exe" @options -cp $cp org.junit.runner.JUnitCore local.gbf.browser.BrowserTest
if ($LASTEXITCODE -ne 0) { throw "UI tests failed" }
