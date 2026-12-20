$ErrorActionPreference = "Stop"
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $proj

$jdk = "C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot\bin"
if (-not (Test-Path $jdk)) {
    $javaExe = (Get-Command java -ErrorAction Stop).Source
    $jdk = Split-Path -Parent $javaExe
}
$env:JAVA_HOME = Split-Path -Parent $jdk
$env:PATH = "$jdk;$env:PATH"

$sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk"
$bt = Join-Path $sdk "build-tools\33.0.2"
$androidJar = Join-Path $sdk "platforms\android-33\android.jar"
$aapt2 = Join-Path $bt "aapt2.exe"
$d8Jar = Join-Path $bt "lib\d8.jar"
$zipalign = Join-Path $bt "zipalign.exe"
$apksignerJar = Join-Path $bt "lib\apksigner.jar"

foreach ($req in @($androidJar, $aapt2, $d8Jar, $zipalign, $apksignerJar)) {
    if (-not (Test-Path $req)) { throw "Missing build tool: $req" }
}

Remove-Item -Recurse -Force "$proj\build" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$proj\build\gen", "$proj\build\classes", "$proj\build\dex", "$proj\dist" | Out-Null

Write-Host "[1/6] Compiling resources with aapt2..."
& $aapt2 compile --dir "$proj\res" -o "$proj\build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/6] Linking resources & generating R.java..."
& $aapt2 link -o "$proj\build\unaligned.apk" -I $androidJar --manifest "$proj\AndroidManifest.xml" --java "$proj\build\gen" --auto-add-overlay "$proj\build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] Compiling Java sources (target Java 8)..."
$javaFiles = @()
$javaFiles += (Get-ChildItem -Recurse "$proj\build\gen" -Filter *.java | ForEach-Object { $_.FullName })
$javaFiles += (Get-ChildItem -Recurse "$proj\src\main\java" -Filter *.java | ForEach-Object { $_.FullName })
& "$jdk\javac.exe" --release 8 -encoding UTF-8 -cp $androidJar -d "$proj\build\classes" @javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] Dexing bytecode with d8 (--min-api 17)..."
& "$jdk\jar.exe" cf "$proj\build\classes.jar" -C "$proj\build\classes" .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
& "$jdk\java.exe" -Xmx1024M -cp $d8Jar com.android.tools.r8.D8 --min-api 17 --lib $androidJar --output "$proj\build\dex" "$proj\build\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] Packaging classes.dex & assets cleanly & aligning APK..."
python -c "
import os, zipfile
apk = r'$proj\build\unaligned.apk'
assets = r'$proj\assets'
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(r'$proj\build\dex\classes.dex', 'classes.dex')
    if os.path.isdir(assets):
        for root, _, files in os.walk(assets):
            for fn in sorted(files):
                full = os.path.join(root, fn)
                rel = os.path.relpath(full, r'$proj').replace(os.sep, '/')
                comp = zipfile.ZIP_STORED if fn.lower().endswith(('.jpg', '.jpeg', '.png')) else zipfile.ZIP_DEFLATED
                z.write(full, rel, compress_type=comp)
with zipfile.ZipFile(apk, 'r') as z:
    bad = z.testzip()
    if bad is not None:
        raise RuntimeError('Corrupt zip entry: ' + str(bad))
"
if ($LASTEXITCODE -ne 0) { throw "Failed to pack classes.dex/assets into APK" }

& $zipalign -f 4 "$proj\build\unaligned.apk" "$proj\build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] Signing & verifying APK (minSdkVersion 17)..."
$ks = "$proj\phonebox-debug.jks"
if (-not (Test-Path $ks)) {
    & "$jdk\keytool.exe" -genkeypair -v -keystore $ks -storepass phonebox -keypass phonebox -alias phonebox -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=PhoneBox,O=PhoneBox,C=US"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

$outApk = "$proj\dist\PhoneBox.apk"
& "$jdk\java.exe" -Xmx1024M -jar $apksignerJar sign --ks $ks --ks-key-alias phonebox --ks-pass pass:phonebox --key-pass pass:phonebox --min-sdk-version 17 --out $outApk "$proj\build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$jdk\java.exe" -Xmx1024M -jar $apksignerJar verify --verbose $outApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "`nAPK built & verified: $outApk ($((Get-Item $outApk).Length) bytes)"
