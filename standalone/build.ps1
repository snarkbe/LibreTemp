# Builds LibreTemp without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Needs a JDK (javac/keytool on PATH) and an Android SDK with build-tools and platforms/android-36.
param(
    [string]$Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { 'D:\Tapo\android-sdk' }),
    [string]$BuildTools = '36.0.0',
    [string]$Platform = 'android-36'
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$bt = Join-Path $Sdk "build-tools\$BuildTools"
$androidJar = Join-Path $Sdk "platforms\$Platform\android.jar"
$out = Join-Path $here 'build'
$apk = Join-Path $here 'LibreTemp.apk'
$keystore = Join-Path $here 'libretemp.jks'

function Invoke-Tool { & $args[0] $args[1..($args.Length - 1)]; if ($LASTEXITCODE) { throw "$($args[0]) failed ($LASTEXITCODE)" } }

Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\gen", "$out\classes", "$out\dex" | Out-Null

Invoke-Tool "$bt\aapt2.exe" compile --dir "$here\res" -o "$out\res.zip"
Invoke-Tool "$bt\aapt2.exe" link -o "$out\unsigned.apk" -I $androidJar --manifest "$here\AndroidManifest.xml" -A "$here\assets" -0 ttf --java "$out\gen" "$out\res.zip"

$sources = @(Get-ChildItem -Recurse "$here\src", "$out\gen" -Filter *.java | ForEach-Object FullName)
Invoke-Tool javac --release 11 -nowarn -encoding UTF-8 -classpath $androidJar -d "$out\classes" @sources

$classes = @(Get-ChildItem -Recurse "$out\classes" -Filter *.class | ForEach-Object FullName)
Invoke-Tool "$bt\d8.bat" --release --min-api 23 --lib $androidJar --output "$out\dex" @classes

# Add classes.dex at the root of the APK.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$out\unsigned.apk", 'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$out\dex\classes.dex", 'classes.dex') | Out-Null
$zip.Dispose()

Invoke-Tool "$bt\zipalign.exe" -f -p 4 "$out\unsigned.apk" "$out\aligned.apk"

if (-not (Test-Path $keystore)) {
    Invoke-Tool keytool -genkeypair -keystore $keystore -storepass beuno-libre -keypass beuno-libre -alias beuno `
        -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=LibreUno'
}
Invoke-Tool "$bt\apksigner.bat" sign --ks $keystore --ks-pass pass:beuno-libre --out $apk "$out\aligned.apk"
Invoke-Tool "$bt\apksigner.bat" verify $apk
Write-Host "OK -> $apk"
