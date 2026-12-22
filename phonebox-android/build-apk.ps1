param(
    [string]$SdkPath = "",
    [string]$BuildToolsVersion = "",
    [string]$PlatformVersion = "",
    [string]$JdkBin = "",
    [string]$KeystorePath = "",
    [string]$KeyAlias = "phonebox",
    [string]$StorePass = "phonebox",
    [string]$KeyPass = "phonebox",
    [string]$ExpectedCertSha256 = "",
    [switch]$RequireReleaseKey,
    [string]$OutputApk = ""
)

$ErrorActionPreference = "Stop"
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $proj

if (-not $JdkBin) { $JdkBin = $env:PHONEBOX_JDK_BIN }
$jdk = $JdkBin
if (-not $jdk -or -not (Test-Path $jdk)) {
    $candidates = @(
        "C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot\bin",
        $(if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin" })
    ) | Where-Object { $_ -and (Test-Path $_) }
    if ($candidates.Count -gt 0) {
        $jdk = $candidates[0]
    } else {
        $javaExe = (Get-Command java -ErrorAction Stop).Source
        $jdk = Split-Path -Parent $javaExe
    }
}
$env:JAVA_HOME = Split-Path -Parent $jdk
$env:PATH = "$jdk;$env:PATH"

if (-not $SdkPath) { $SdkPath = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk")) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1 }
if (-not $SdkPath -or -not (Test-Path $SdkPath)) { throw "Android SDK not found. Pass -SdkPath or set ANDROID_HOME." }

if (-not $BuildToolsVersion) {
    $btDir = Join-Path $SdkPath "build-tools"
    if (Test-Path (Join-Path $btDir "33.0.2")) {
        $BuildToolsVersion = "33.0.2"
    } else {
        $BuildToolsVersion = (Get-ChildItem $btDir -Directory | Sort-Object Name -Descending | Select-Object -First 1).Name
    }
}
if (-not $PlatformVersion) {
    $platDir = Join-Path $SdkPath "platforms"
    if (Test-Path (Join-Path $platDir "android-33")) {
        $PlatformVersion = "android-33"
    } else {
        $PlatformVersion = (Get-ChildItem $platDir -Directory -Filter "android-*" | Sort-Object Name -Descending | Select-Object -First 1).Name
    }
}

$bt = Join-Path $SdkPath "build-tools\$BuildToolsVersion"
$androidJar = Join-Path $SdkPath "platforms\$PlatformVersion\android.jar"
$aapt2 = Join-Path $bt "aapt2.exe"
$d8Jar = Join-Path $bt "lib\d8.jar"
$zipalign = Join-Path $bt "zipalign.exe"
$apksignerJar = Join-Path $bt "lib\apksigner.jar"

foreach ($req in @($androidJar, $aapt2, $d8Jar, $zipalign, $apksignerJar)) {
    if (-not (Test-Path $req)) { throw "Missing build tool: $req" }
}

if (-not $KeystorePath) { $KeystorePath = $env:PHONEBOX_KEYSTORE }
if ($env:PHONEBOX_KEY_ALIAS) { $KeyAlias = $env:PHONEBOX_KEY_ALIAS }
if ($env:PHONEBOX_STORE_PASS) { $StorePass = $env:PHONEBOX_STORE_PASS }
if ($env:PHONEBOX_KEY_PASS) { $KeyPass = $env:PHONEBOX_KEY_PASS }
if (-not $ExpectedCertSha256) { $ExpectedCertSha256 = $env:PHONEBOX_EXPECTED_CERT_SHA256 }

$previousInstalledCertSha256 = "8f2d6e5a1db2c6773bce09b59ca3c610b0ef5fed0f28d7ff854891ef6eb34acb"
$requireRelease = $RequireReleaseKey.IsPresent -or ($env:PHONEBOX_REQUIRE_RELEASE_KEY -eq "1")
if ($requireRelease -and -not $ExpectedCertSha256) {
    $ExpectedCertSha256 = $previousInstalledCertSha256
}
$expectedNorm = ($ExpectedCertSha256 -replace "[^a-fA-F0-9]", "").ToLowerInvariant()
if ($expectedNorm -and $expectedNorm.Length -ne 64) {
    throw "Invalid ExpectedCertSha256 (expected 64 hex characters): $ExpectedCertSha256"
}

$pyCmd = $null
$pyArgsPrefix = @()
if (Get-Command python -ErrorAction SilentlyContinue) {
    $pyCmd = "python"
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
    $pyCmd = "py"
    $pyArgsPrefix = @("-3")
}

function Get-KeystoreCertSha256 {
    param([string]$KsFile, [string]$AliasName, [string]$Pass)
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $rfc = & "$jdk\keytool.exe" -exportcert -rfc -keystore $KsFile -alias $AliasName -storepass $Pass 2>$null
        $rc = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPref
    }
    if ($rc -ne 0 -or -not $rfc -or -not $pyCmd) { return "" }
    $pem = ($rfc -join "`n")
    $pyPrev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $sha = ($pem | & $pyCmd @pyArgsPrefix -c "import base64,hashlib,re,sys; d=sys.stdin.read(); m=re.search(r'-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----', d, re.S); print(hashlib.sha256(base64.b64decode(m.group(1))).hexdigest().lower() if m else '')" 2>$null)
    } finally {
        $ErrorActionPreference = $pyPrev
    }
    if (-not $sha) { return "" }
    return ($sha -join "").Trim().ToLowerInvariant()
}

$externalDir = Join-Path $env:LOCALAPPDATA "PhoneBox"
$candidates = @(
    (Join-Path $externalDir "phonebox-release.jks"),
    "$proj\phonebox-release.jks",
    "$proj\phonebox-debug.jks",
    (Join-Path $externalDir "phonebox-debug.jks")
)

$ks = $KeystorePath
$selectedSha = ""
if ($ks) {
    if (-not (Test-Path $ks)) {
        if ($expectedNorm -or $requireRelease) {
            throw "Release keystore not found at '$ks'. In-place upgrade is BLOCKED until the signing keystore is supplied."
        }
        New-Item -ItemType Directory -Force (Split-Path -Parent $ks) | Out-Null
        & "$jdk\keytool.exe" -genkeypair -keystore $ks -storepass $StorePass -keypass $KeyPass -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=PhoneBox,O=PhoneBox,C=US" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
    }
    $selectedSha = Get-KeystoreCertSha256 -KsFile $ks -AliasName $KeyAlias -Pass $StorePass
} else {
    $inspected = @()
    foreach ($cand in $candidates) {
        if (Test-Path $cand) {
            $sha = Get-KeystoreCertSha256 -KsFile $cand -AliasName $KeyAlias -Pass $StorePass
            $inspected += "$cand => $sha"
            if ($expectedNorm -and $sha -eq $expectedNorm) {
                $ks = $cand
                $selectedSha = $sha
                break
            }
            if (-not $expectedNorm -and -not $ks) {
                $ks = $cand
                $selectedSha = $sha
            }
        }
    }
    if (-not $ks) {
        if ($expectedNorm -or $requireRelease) {
            $summary = if ($inspected.Count -gt 0) { ($inspected -join "; ") } else { "none found" }
            throw "Release signing certificate SHA-256 '$expectedNorm' was not found in persistent keystores ($summary). Pass -KeystorePath <path> or set PHONEBOX_KEYSTORE. In-place upgrade is BLOCKED until signing continuity is proven."
        }
        New-Item -ItemType Directory -Force $externalDir | Out-Null
        $ks = Join-Path $externalDir "phonebox-debug.jks"
        & "$jdk\keytool.exe" -genkeypair -keystore $ks -storepass $StorePass -keypass $KeyPass -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=PhoneBox,O=PhoneBox,C=US" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
        $selectedSha = Get-KeystoreCertSha256 -KsFile $ks -AliasName $KeyAlias -Pass $StorePass
    }
}

if (-not $selectedSha) {
    throw "Could not read certificate fingerprint for alias '$KeyAlias' from keystore '$ks'."
}
if ($expectedNorm -and $selectedSha -ne $expectedNorm) {
    throw "Signing certificate mismatch! Expected SHA-256 '$expectedNorm' for upgrade continuity, but keystore '$ks' has '$selectedSha'. In-place upgrade is BLOCKED."
}

Remove-Item -Recurse -Force "$proj\build" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$proj\build\gen", "$proj\build\classes", "$proj\build\dex", "$proj\dist" | Out-Null

Write-Host "[1/6] Compiling resources with aapt2 ($BuildToolsVersion)..."
& $aapt2 compile --dir "$proj\res" -o "$proj\build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/6] Linking resources & generating R.java ($PlatformVersion)..."
& $aapt2 link -o "$proj\build\unaligned.apk" -I $androidJar --manifest "$proj\AndroidManifest.xml" --java "$proj\build\gen" --auto-add-overlay "$proj\build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] Compiling Java sources (target Java 8, minSdk 17)..."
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
if (-not $pyCmd) { throw "Python 3 was not found on PATH (needed for APK zip packaging)." }
$env:PHONEBOX_PROJ_DIR = $proj
& $pyCmd @pyArgsPrefix -c "
import glob, os, zipfile
proj = os.environ['PHONEBOX_PROJ_DIR']
apk = os.path.join(proj, 'build', 'unaligned.apk')
assets = os.path.join(proj, 'assets')
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    for dex in sorted(glob.glob(os.path.join(proj, 'build', 'dex', 'classes*.dex'))):
        z.write(dex, os.path.basename(dex))
    if os.path.isdir(assets):
        for root, _, files in os.walk(assets):
            for fn in sorted(files):
                full = os.path.join(root, fn)
                rel = os.path.relpath(full, proj).replace(os.sep, '/')
                comp = zipfile.ZIP_STORED if fn.lower().endswith(('.jpg', '.jpeg', '.png')) else zipfile.ZIP_DEFLATED
                z.write(full, rel, compress_type=comp)
with zipfile.ZipFile(apk, 'r') as z:
    bad = z.testzip()
    if bad is not None:
        raise RuntimeError('Corrupt zip entry: ' + str(bad))
"
Remove-Item Env:\PHONEBOX_PROJ_DIR -ErrorAction SilentlyContinue
if ($LASTEXITCODE -ne 0) { throw "Failed to pack classes.dex/assets into APK" }

& $zipalign -f 4 "$proj\build\unaligned.apk" "$proj\build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] Signing & verifying v1+v2+v3 APK (minSdkVersion 17)..."
Write-Host "Using keystore: $ks (cert SHA-256: $selectedSha)"
if ($selectedSha -eq $previousInstalledCertSha256) {
    Write-Host "Certificate matches prior installed APK ($previousInstalledCertSha256): in-place upgrade compatible."
} else {
    Write-Warning "Certificate ($selectedSha) differs from prior installed APK ($previousInstalledCertSha256). Do NOT use 'adb install -r' over that build without exporting data (/api/migrate/export) first."
}

$outApk = if ($OutputApk) { $OutputApk } else { "$proj\dist\PhoneBox.apk" }
$tmpSignedApk = "$proj\build\PhoneBox-signed-tmp.apk"
& "$jdk\java.exe" -Xmx1024M -jar $apksignerJar sign --ks $ks --ks-key-alias $KeyAlias --ks-pass "pass:$StorePass" --key-pass "pass:$KeyPass" --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --min-sdk-version 17 --out $tmpSignedApk "$proj\build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

$vPrev = $ErrorActionPreference
$ErrorActionPreference = "Continue"
try {
    $verifyOut = & "$jdk\java.exe" -Xmx1024M -jar $apksignerJar verify --verbose --min-sdk-version 17 --print-certs $tmpSignedApk 2>&1
    $verifyRc = $LASTEXITCODE
} finally {
    $ErrorActionPreference = $vPrev
}
if ($verifyRc -ne 0) { throw "apksigner verify failed:`n$($verifyOut -join "`n")" }
$verifyOut | ForEach-Object { Write-Host $_ }

if ($expectedNorm) {
    $verifiedSha = (($verifyOut | Select-String -Pattern 'Signer #1 certificate SHA-256 digest:\s*([a-fA-F0-9]{64})').Matches | Select-Object -First 1).Groups[1].Value.ToLowerInvariant()
    if ($verifiedSha -ne $expectedNorm) {
        Remove-Item -Force $tmpSignedApk -ErrorAction SilentlyContinue
        throw "Verified APK certificate '$verifiedSha' does not match expected '$expectedNorm'."
    }
}

Move-Item -Force $tmpSignedApk $outApk
Write-Host "`nAPK built & verified: $outApk ($((Get-Item $outApk).Length) bytes)"
