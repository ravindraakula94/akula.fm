param([Parameter(Mandatory)][string]$Apk, [string]$NativeSources)

$ErrorActionPreference = 'Stop'
if (!$NativeSources) { throw 'The downloader APK requires its matching native-sources.zip.' }
& (Join-Path $PSScriptRoot 'Get-DownloaderSources.ps1') -VerifyBundle $NativeSources -Apk $Apk
