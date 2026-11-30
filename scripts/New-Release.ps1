[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$KeyStore,
    [Parameter(Mandatory)][string]$PublicCertificate,
    [string]$KeyAlias = 'akula-fm',
    [string]$NativeSources,
    [string]$SourceRoot
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'ReleaseFiles.ps1')

$toolRoot = Split-Path $PSScriptRoot -Parent
$root = if ($SourceRoot) { (Get-Item -LiteralPath $SourceRoot).FullName } else { $toolRoot }
$prefix = git -C $root rev-parse --show-prefix
if ($LASTEXITCODE -ne 0 -or $prefix) { throw 'SourceRoot must be the top level of its own Git worktree.' }
$store = (Get-Item -LiteralPath $KeyStore).FullName
foreach ($checkout in @($root, $toolRoot)) {
    if ($store.StartsWith($checkout + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Keep the release keystore outside the repository.'
    }
}
$certPath = (Get-Item -LiteralPath $PublicCertificate).FullName
if ([Security.Cryptography.X509Certificates.X509Certificate2]::GetCertContentType($certPath) -ne 'Cert') {
    throw 'Supply the public certificate exported by keytool, not a keystore.'
}
$cert = [Security.Cryptography.X509Certificates.X509Certificate2]::new($certPath)
if ($cert.Subject -match 'CN=Android Debug(?:,|$)' -or $cert.NotAfter -le (Get-Date) -or $cert.NotBefore -gt (Get-Date)) {
    throw 'A current, non-debug Android release certificate is required.'
}
if (!$env:ANDROID_HOME) { throw 'Set ANDROID_HOME to the Android SDK directory.' }
$signer = (Get-Item -LiteralPath (Join-Path $env:ANDROID_HOME 'build-tools\35.0.0\apksigner.bat')).FullName
$nativeZip = if ($NativeSources) { (Get-Item -LiteralPath $NativeSources).FullName }

Push-Location -LiteralPath $root
try {
    $changes = git status --porcelain --untracked-files=all
    if ($LASTEXITCODE -ne 0 -or $changes) { throw 'Release builds require a clean source tree. Use -SourceRoot for a separate checkout of the release tag.' }
    $head = git rev-parse --verify HEAD
    if ($LASTEXITCODE -ne 0) { throw 'Could not identify the source commit.' }
    & .\gradlew.bat --no-daemon :app:assembleRelease :app:releaseDependencySources
    if ($LASTEXITCODE -ne 0) { throw 'Release build or matching dependency source resolution failed.' }
    $changes = git status --porcelain --untracked-files=all
    if ($LASTEXITCODE -ne 0 -or $changes -or (git rev-parse HEAD) -ne $head) {
        throw 'Source changed during the release build.'
    }

    $apkDir = Join-Path $root 'app\build\outputs\apk\release'
    $meta = Get-Content -LiteralPath (Join-Path $apkDir 'output-metadata.json') -Raw | ConvertFrom-Json
    if ($meta.variantName -ne 'release' -or $meta.elements.Count -ne 1) { throw 'Expected one release APK.' }
    $version = $meta.elements[0].versionName
    if ($version -notmatch '^[0-9]+[.][0-9]+[.][0-9]+(?:[-+][A-Za-z0-9.-]+)?$') { throw "Unexpected release version: $version" }
    $tagCommit = git rev-parse --verify "refs/tags/v${version}^{commit}"
    if ($LASTEXITCODE -ne 0 -or $tagCommit -ne $head) { throw "Tag v$version must point to the release commit." }
    $unsigned = Join-Path $apkDir $meta.elements[0].outputFile
    & (Join-Path $root 'scripts\Test-ReleaseSources.ps1') -Apk $unsigned -NativeSources $nativeZip

    $out = Join-Path $toolRoot 'build\distributions'
    $dest = Join-Path $out "v$version"
    if (Test-Path -LiteralPath $dest) { throw "Refusing to overwrite $dest." }
    $stage = (New-Item -Type Directory -Path (Join-Path $out ('.staging-' + [guid]::NewGuid())) -Force).FullName
    $signedAndVerified = $false
    $delivered = $false
    try {
        $apk = Join-Path $stage "akula.fm-$version.apk"
        & $signer sign --ks $store --ks-key-alias $KeyAlias --v4-signing-enabled false --out $apk $unsigned
        if ($LASTEXITCODE -ne 0) { throw 'APK signing failed.' }
        $verified = & $signer verify --verbose --print-certs $apk
        if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
        $public = Join-Path $stage 'akula.fm-release.cer'
        [IO.File]::WriteAllBytes($public, $cert.RawData)
        $pin = Get-Sha256 $public
        $signers = @($verified | Select-String '^Signer #\d+ certificate SHA-256 digest: ([a-f0-9]{64})$')
        if ($signers.Count -ne 1 -or $signers[0].Matches[0].Groups[1].Value -ne $pin) {
            throw 'APK signer does not match the expected public release certificate.'
        }
        $signedAndVerified = $true

        $source = Join-Path $stage "akula.fm-$version-source.zip"
        git archive --format=zip "--output=$source" $head
        if ($LASTEXITCODE -ne 0) { throw 'Could not archive the exact release source.' }
        Copy-Item -LiteralPath 'app\build\distributions\dependency-sources.zip', 'LICENSE' -Destination $stage
        if ($NativeSources) { Copy-Item -LiteralPath $nativeZip -Destination (Join-Path $stage 'native-sources.zip') }
        $hashes = [ordered]@{}
        $sums = Get-ChildItem -LiteralPath $stage -File | Sort-Object Name | ForEach-Object {
            $hashes[$_.Name] = Get-Sha256 $_.FullName
            '{0}  {1}' -f $hashes[$_.Name], $_.Name
        }
        $manifest = Join-Path $stage 'SHA256SUMS'
        [IO.File]::WriteAllLines($manifest, [string[]]$sums, [Text.Encoding]::ASCII)
        $hashes['SHA256SUMS'] = Get-Sha256 $manifest
        Copy-VerifiedReleaseFiles $stage $dest $hashes
        $delivered = $true
        Write-Host "Verified release: $dest`nSigner SHA-256: $pin"
    } finally {
        if ($signedAndVerified -and !$delivered) {
            Write-Warning "Release staging did not finish. The verified signed APK was retained at $apk. Do not publish the incomplete release."
        } elseif (Test-Path -LiteralPath $stage) {
            try { Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction Stop }
            catch [UnauthorizedAccessException], [IO.IOException] {
                Write-Warning "Could not clean temporary directory ${stage}: $($_.Exception.Message)"
            }
        }
    }
} finally { Pop-Location; $cert.Dispose() }
