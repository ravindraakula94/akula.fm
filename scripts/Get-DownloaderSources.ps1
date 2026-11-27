[CmdletBinding(DefaultParameterSetName = 'Public')]
param(
    [Parameter(ParameterSetName = 'Public')][string]$VerifyBundle,
    [Parameter(ParameterSetName = 'Public')][string]$Apk,
    [Parameter(Mandatory, ParameterSetName = 'Evidence')][switch]$EvidenceOnly,
    [Parameter(ParameterSetName = 'Evidence')][string]$CacheDirectory,
    [Parameter(ParameterSetName = 'Evidence')][string]$OutputDirectory,
    [Parameter(ParameterSetName = 'Evidence')][switch]$Offline
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Get-Command python -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
if ($EvidenceOnly) {
    $helper = Join-Path $root 'third-party\downloader\collect.py'
    if (!$CacheDirectory) { $CacheDirectory = Join-Path $root 'build\downloader-cache-0.18.1' }
    if (!$OutputDirectory) { $OutputDirectory = Join-Path $root 'build\downloader-0.18.1-INCOMPLETE' }
    $arguments = @('-B', $helper, '--cache', $CacheDirectory, '--out', $OutputDirectory)
    if ($Offline) { $arguments += '--offline' }
} else {
    if (!$VerifyBundle) { throw 'Specify the matching native source ZIP with -VerifyBundle.' }
    $arguments = @('-B', (Join-Path $root 'native\bundle.py'), 'verify', '--bundle', $VerifyBundle)
    if ($Apk) { $arguments += @('--apk', $Apk) }
}
if (!$python) {
    $python = Get-Command py -CommandType Application -ErrorAction Stop | Select-Object -First 1
    $arguments = @('-3') + $arguments
}
& $python.Source @arguments
if ($LASTEXITCODE -ne 0) { throw "Downloader source check failed (exit $LASTEXITCODE)." }
