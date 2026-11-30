$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'ReleaseFiles.ps1')

$test = Join-Path (Split-Path $PSScriptRoot -Parent) ('build\release-files-test-' + [guid]::NewGuid())
$stage = (New-Item -ItemType Directory -Path (Join-Path $test 'stage') -Force).FullName
$dest = Join-Path $test 'v1.0.0'
try {
    $apk = Join-Path $stage 'sample.apk'
    $manifest = Join-Path $stage 'SHA256SUMS'
    [IO.File]::WriteAllBytes($apk, [byte[]](1, 2, 3))
    $digest = Get-Sha256 $apk
    [IO.File]::WriteAllText($manifest, "$digest  sample.apk`n")
    $hashes = [ordered]@{'sample.apk' = $digest; SHA256SUMS = (Get-Sha256 $manifest)}

    $cwd = [Environment]::CurrentDirectory
    $reader = [IO.File]::Open($apk, 'Open', 'Read', 'Read')
    try {
        [Environment]::CurrentDirectory = $stage
        if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) {
            $blocked = $false
            try { [IO.Directory]::Move($stage, (Join-Path $test 'old-promotion')) }
            catch [IO.IOException], [UnauthorizedAccessException] { $blocked = $true }
            if (!$blocked) { throw 'The test did not reproduce the Windows directory lock.' }
        }
        Copy-VerifiedReleaseFiles $stage $dest $hashes
    } finally { $reader.Dispose(); [Environment]::CurrentDirectory = $cwd }
    if ((Get-Sha256 (Join-Path $dest 'sample.apk')) -ne $digest -or
        (Get-Sha256 (Join-Path $dest 'SHA256SUMS')) -ne $hashes['SHA256SUMS']) {
        throw 'Verified delivery did not preserve the APK and manifest.'
    }

    [IO.File]::WriteAllBytes($apk, [byte[]](4, 5, 6))
    try { Copy-VerifiedReleaseFiles $stage $dest $hashes; throw 'Existing release was overwritten.' }
    catch [IO.IOException] {}
    if ((Get-Sha256 (Join-Path $dest 'sample.apk')) -ne $digest) { throw 'Existing release contents changed.' }

    $failedDest = Join-Path $test 'mismatched'
    try { Copy-VerifiedReleaseFiles $stage $failedDest $hashes; throw 'Mismatched copy accepted.' }
    catch { if ($_.Exception.Message -ne 'Release copy failed verification: sample.apk') { throw } }
    if ((Test-Path -LiteralPath $failedDest) -or !(Test-Path -LiteralPath $apk)) {
        throw 'Failed delivery left partial output or deleted its source.'
    }
    Write-Host 'Release delivery tests passed: locked directory, no overwrite, checksum failure and cleanup.'
} finally { Remove-Item -LiteralPath $test -Recurse -Force }
