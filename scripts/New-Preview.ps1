[CmdletBinding()]
param(
    [switch]$Upload,
    [string]$Notes = 'Private test build.'
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'ReleaseFiles.ps1')

$root = Split-Path $PSScriptRoot -Parent
$apkDir = Join-Path $root 'app\build\outputs\apk\debug'
$meta = Get-Content -LiteralPath (Join-Path $apkDir 'output-metadata.json') -Raw | ConvertFrom-Json
if ($meta.variantName -cne 'debug' -or $meta.applicationId -cne 'fm.akula.player.preview' -or $meta.elements.Count -ne 1) {
    throw 'Expected one debug APK for fm.akula.player.preview.'
}
$version = $meta.elements[0].versionName
$file = $meta.elements[0].outputFile
if ($version -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+-preview\.[0-9]+$' -or $file -notmatch '^[A-Za-z0-9_.-]+\.apk$') {
    throw 'Expected a preview version and a local APK filename.'
}
$source = Get-Item -LiteralPath (Join-Path $apkDir $file)
if ($source.PSIsContainer -or !$source.Length) { throw 'Expected a non-empty debug APK.' }

$dest = Join-Path $root "build\distributions\v$version"
$apk = Join-Path $dest "akula.fm-$version.apk"
if (!(Test-Path -LiteralPath $apk)) {
    $null = [IO.Directory]::CreateDirectory($dest)
    [IO.File]::Copy($source.FullName, $apk)
}
if ((Get-Sha256 $source.FullName) -ne (Get-Sha256 $apk)) {
    throw "Preview does not match the debug APK. Refusing to overwrite or upload $apk."
}
Write-Host "Verified preview: $apk"

if ($Upload) {
    Push-Location -LiteralPath $root
    try {
        # Preview numbers start again at 1 with each new release line, such as 0.8 to 0.9.
        $line, $number = [regex]::Match($version, '^([0-9]+\.[0-9]+)\.[0-9]+-preview\.([0-9]+)$').Groups[1, 2].Value
        $tags = gh release list --limit 100 --json tagName --jq '.[].tagName'
        if ($LASTEXITCODE -ne 0) { throw 'Could not read the existing previews.' }
        $last = $tags | ForEach-Object { [regex]::Match($_, "^v$([regex]::Escape($line))\.[0-9]+-preview\.([0-9]+)$") } |
            Where-Object Success | ForEach-Object { [int]$_.Groups[1].Value } | Measure-Object -Maximum
        $next = [int]$last.Maximum + 1
        if ([int]$number -ne $next) { throw "The next $line preview is -preview.$next, not -preview.$number. Set it in app\build.gradle." }
        gh release create "v$version" $apk --draft --prerelease --latest=false --title "akula.fm $version" --notes $Notes
        if ($LASTEXITCODE -ne 0) { throw 'Could not create the private preview draft.' }
    } finally { Pop-Location }
}
