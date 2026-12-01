<#
.SYNOPSIS
Looks up YouTube video titles with akula.fm's real song matcher and lyrics search.

.DESCRIPTION
Give one YouTube link or video title per line: from a file (-Path), as arguments, or by pasting when
prompted. A typed title can start with the video's length and end with the artist your Library shows:

    https://youtu.be/kJQP7kiw5Fk
    [3:48] Samajavaragamana Full Video Song || Ala Vaikunthapurramuloo Songs
    [4:28] Kesariya - Brahmastra artist=Arijit Singh

Links are resolved on this computer to their title, channel and length. Include the length for typed
titles: without it, the app only accepts a match that the title's artist or film confirms, and a title that
runs on past the song's name ("Kabhi Kabhi Aditi Zindagi") needs both.

The app's own matcher runs inside the debug build on a running emulator, starts one if needed, or uses the
device given by -Serial. It makes the same Apple catalog requests as the app, spaced 3.1 seconds apart,
then looks up LRCLIB lyrics for each match. Results print as they arrive and are saved as a CSV report.
Running the probe restarts akula.fm Preview on that device.

.EXAMPLE
.\scripts\Test-SongLookup.ps1

.EXAMPLE
.\scripts\Test-SongLookup.ps1 -Path .\scripts\song-lookup-sample.txt

.EXAMPLE
.\scripts\Test-SongLookup.ps1 "[4:35] Naatu Naatu Full Video Song (Telugu) | RRR" -SkipBuild
#>
param(
    [Parameter(Position = 0, ValueFromRemainingArguments = $true)][string[]]$Title,
    [string]$Path,
    [string]$Serial,
    [string]$Avd,
    [string]$Report,
    [switch]$NoLyrics,
    [switch]$SkipBuild,
    [switch]$KeepEmulator
)
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12

$root = Split-Path -Parent $PSScriptRoot
$dev = Join-Path $env:LOCALAPPDATA 'akula-fm-dev'
$app = 'fm.akula.player.preview'
$runner = "$app.test/androidx.test.runner.AndroidJUnitRunner"
$batchSize = 20

function Find-Directory([string[]]$candidates, [string]$child) {
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath (Join-Path $candidate $child))) { return $candidate }
    }
}

function Invoke-Native([string]$exe, [string[]]$arguments) {
    # Windows PowerShell turns redirected native stderr into errors under 'Stop'; keep it as text.
    $saved = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { & $exe @arguments 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $saved }
}

function Get-Devices {
    Invoke-Native $adb @('devices') | ForEach-Object { if ($_ -match '^(\S+)\s+device$') { $Matches[1] } }
}

function Start-Emulator {
    $emulator = Join-Path $env:ANDROID_HOME 'emulator\emulator.exe'
    if (!(Test-Path -LiteralPath $emulator)) { throw 'No emulator is running and none is installed. Connect a device and pass -Serial.' }
    $names = @(Invoke-Native $emulator @('-list-avds') | Where-Object { $_ -match '^[\w.-]+$' })
    $name = if ($Avd) { $Avd } elseif ($names -contains 'akula-api36') { 'akula-api36' } else { $names | Select-Object -First 1 }
    if (!$name) { throw 'Create an Android emulator (AVD) first, or connect a device and pass -Serial.' }
    Write-Host "Starting emulator $name (about a minute)..." -ForegroundColor Cyan
    $process = Start-Process -FilePath $emulator -WindowStyle Hidden -PassThru -ArgumentList @('-avd', $name,
        '-no-window', '-no-audio', '-no-boot-anim', '-no-snapshot', '-gpu', 'swiftshader_indirect', '-port', '5580')
    $deadline = (Get-Date).AddMinutes(6)
    while (((Invoke-Native $adb @('-s', 'emulator-5580', 'shell', 'getprop', 'sys.boot_completed')) -join '').Trim() -ne '1') {
        if ($process.HasExited) { throw "The emulator stopped while starting (exit code $($process.ExitCode))." }
        if ((Get-Date) -gt $deadline) { throw "The emulator didn't finish starting within 6 minutes." }
        Start-Sleep -Seconds 3
    }
    'emulator-5580'
}

function Get-Text([string]$uri) {
    # Other user agents can be redirected to m.youtube.com, whose pages lay out results differently.
    $browser = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
    $response = Invoke-WebRequest -Uri $uri -UseBasicParsing -TimeoutSec 30 -UserAgent $browser -Headers @{ 'Accept-Language' = 'en-US,en;q=0.8' }
    [Text.Encoding]::UTF8.GetString($response.RawContentStream.ToArray())
}

function Find-Length([string]$page, [string]$renderer, [string]$id) {
    $marker = '"' + $renderer + '":{'
    $at = $page.IndexOf($marker)
    while ($at -ge 0) {
        $next = $page.IndexOf($marker, $at + $marker.Length)
        $block = $page.Substring($at, $(if ($next -lt 0) { $page.Length } else { $next }) - $at)
        if ($block.Contains('"videoId":"' + $id + '"')) {
            $length = [regex]::Match($block, '"lengthText":\{.*?"simpleText":"(?:(\d+):)?(\d+):(\d\d)"')
            if ($length.Success) {
                return ([int]('0' + $length.Groups[1].Value) * 60 + [int]$length.Groups[2].Value) * 60 + [int]$length.Groups[3].Value
            }
        }
        $at = $next
    }
    0
}

function Get-Seconds([string]$id) {
    # When YouTube asks to confirm you're not a bot, the watch page omits the player, but the video's mix still lists its length.
    $page = Get-Text "https://www.youtube.com/watch?v=$id&list=RD$id"
    if ($page -match '"lengthSeconds":"(\d+)"') { return [int]$Matches[1] }
    $seconds = Find-Length $page 'playlistPanelVideoRenderer' $id
    if (!$seconds) { $seconds = Find-Length (Get-Text "https://www.youtube.com/results?search_query=$id") 'videoRenderer' $id }
    $seconds
}

function Get-Video([string]$id) {
    $watch = "https://www.youtube.com/watch?v=$id"
    $info = Get-Text ('https://www.youtube.com/oembed?format=json&url=' + [uri]::EscapeDataString($watch)) | ConvertFrom-Json
    $seconds = 0
    try { $seconds = Get-Seconds $id } catch { }
    [pscustomobject]@{ Title = "$($info.title)"; Channel = "$($info.author_name)"; Seconds = $seconds }
}

function Format-Length($ms) {
    if (!$ms -or $ms -le 0) { return '?' }
    $s = [long][Math]::Round($ms / 1000.0)
    '{0}:{1:00}' -f [long][Math]::Floor($s / 60), ($s % 60)
}

function Format-Seconds($ms) { '{0:0.0} s' -f ($ms / 1000.0) }

function Get-Median($values) {
    $sorted = @($values | Sort-Object)
    if (!$sorted.Count) { return 0 }
    $sorted[[int][Math]::Floor(($sorted.Count - 1) / 2)]
}

function Show-Start($item) {
    $details = @(if ($item.Ms) { Format-Length $item.Ms } else { 'length unknown' })
    if ($item.Channel) { $details += "channel $($item.Channel)" }
    if ($item.Artist) { $details += "artist $($item.Artist)" }
    Write-Host ''
    Write-Host ('[{0}/{1}] {2}' -f $item.N, $all.Count, $item.Title) -NoNewline
    Write-Host ('  ({0})' -f ($details -join ', ')) -ForegroundColor DarkGray
}

function Show-Result($r) {
    $apple = @($r.requests)
    switch ($r.outcome) {
        'match' {
            Write-Host '  MATCH     ' -ForegroundColor Green -NoNewline
            Write-Host ('"{0}" by {1}, album {2} (Apple {3})' -f $r.match.title, $r.match.artist, $r.match.album, (Format-Length $r.match.ms))
        }
        'no-match' {
            Write-Host '  NO MATCH  ' -ForegroundColor Yellow -NoNewline
            if ($r.listed) { Write-Host "Apple returned a song with this name, but the matcher wasn't confident enough." }
            else { Write-Host 'Apple returned no song whose name appears in the title.' }
        }
        'not-searched' {
            Write-Host '  SKIPPED   ' -ForegroundColor DarkYellow -NoNewline
            Write-Host 'Not searched: no usable song name, or the title names more than one language or film.'
        }
        default {
            Write-Host '  ERROR     ' -ForegroundColor Red -NoNewline
            Write-Host $r.error
        }
    }
    if ($apple.Count) {
        $searched = ($apple | Where-Object { $_.kind -eq 'song search' } | ForEach-Object { '"' + $_.term + '"' }) -join ', '
        Write-Host ("            {0} Apple request(s): {1} of responses, {2} including the app's spacing. Searched {3}" -f $apple.Count,
            (Format-Seconds ($apple | Measure-Object ms -Sum).Sum), (Format-Seconds $r.totalMs), $searched) -ForegroundColor DarkGray
    }
    if ($r.outcome -ne 'match' -and @($r.candidates).Count) {
        Write-Host "            Apple's top results:" -ForegroundColor DarkGray
        foreach ($c in $r.candidates) {
            Write-Host ('              {0} | {1} | {2} | {3}' -f $c.title, $c.artist, $c.album, (Format-Length $c.ms)) -ForegroundColor DarkGray
        }
    }
    if ($r.lyrics) {
        switch ($r.lyrics.outcome) {
            'found' { Write-Host ('  LYRICS    {0} in {1}: {2}' -f $r.lyrics.source, (Format-Seconds $r.lyrics.ms), $r.lyrics.preview) -ForegroundColor Green }
            'none' { Write-Host ('  LYRICS    none on LRCLIB for this title, artist, album and length ({0})' -f (Format-Seconds $r.lyrics.ms)) -ForegroundColor Yellow }
            default { Write-Host ('  LYRICS    error: {0}' -f $r.lyrics.error) -ForegroundColor Red }
        }
    }
}

function Save-Results($results) {
    $rows = foreach ($r in $results) {
        $item = $all[$r.n - 1]
        $apple = @($r.requests)
        [pscustomobject]@{
            Number = $item.N; VideoTitle = $item.Title; Link = $item.Link; Channel = $item.Channel; ArtistGiven = $item.Artist
            Length = Format-Length $item.Ms; Result = $r.outcome
            AppleTitle = $r.match.title; AppleArtist = $r.match.artist; AppleAlbum = $r.match.album
            AppleLength = $(if ($r.match) { Format-Length $r.match.ms } else { '' }); AppleId = $r.match.id
            AppleRequests = $apple.Count; AppleResponseSeconds = [Math]::Round(($apple | Measure-Object ms -Sum).Sum / 1000.0, 2)
            SecondsWithSpacing = [Math]::Round($r.totalMs / 1000.0, 2)
            Searched = ($apple | Where-Object { $_.kind -eq 'song search' } | ForEach-Object { $_.term }) -join ' ; '
            AppleHadSongName = $r.listed
            AppleTopResults = (@($r.candidates) | ForEach-Object { '{0} | {1} | {2} | {3}' -f $_.title, $_.artist, $_.album, (Format-Length $_.ms) }) -join ' ;; '
            Lyrics = $r.lyrics.outcome; LyricsSource = $r.lyrics.source
            LyricsSeconds = $(if ($r.lyrics) { [Math]::Round($r.lyrics.ms / 1000.0, 2) } else { '' }); LyricsFirstLine = $r.lyrics.preview
            Error = $r.error
        }
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Report) | Out-Null
    $rows | Export-Csv -LiteralPath $Report -NoTypeInformation -Encoding UTF8
}

function Show-Summary($results) {
    $count = $results.Count
    $matched = @($results | Where-Object { $_.outcome -eq 'match' })
    $missed = @($results | Where-Object { $_.outcome -eq 'no-match' })
    $calls = @($results | ForEach-Object { @($_.requests) })
    $searched = @($results | Where-Object { @($_.requests).Count })
    $responses = @($calls | Where-Object { !$_.error } | ForEach-Object { [double]$_.ms })
    $lyrics = @($matched | Where-Object { $_.lyrics })
    $found = @($lyrics | Where-Object { $_.lyrics.outcome -eq 'found' })
    $perTitle = if ($searched.Count) { $calls.Count / $searched.Count } else { 0 }
    Write-Host ''
    Write-Host "Summary of $count title(s)" -ForegroundColor Cyan
    Write-Host ('  Matched        {0,3}  ({1:0}%)' -f $matched.Count, (100.0 * $matched.Count / $count))
    Write-Host ('  No match       {0,3}  (Apple returned a song with the name for {1} of them)' -f $missed.Count, @($missed | Where-Object { $_.listed }).Count)
    Write-Host ('  Not searched   {0,3}' -f @($results | Where-Object { $_.outcome -eq 'not-searched' }).Count)
    Write-Host ('  Errors         {0,3}' -f @($results | Where-Object { $_.outcome -eq 'error' }).Count)
    if ($responses.Count) {
        Write-Host ('  Apple          {0} requests, {1:0.0} per searched title; response median {2}, slowest {3}' -f $calls.Count, $perTitle,
            (Format-Seconds (Get-Median $responses)), (Format-Seconds ($responses | Measure-Object -Maximum).Maximum))
        Write-Host ("  Per title      median {0}, longest {1}, including the app's 3.1 s spacing between Apple requests" -f
            (Format-Seconds (Get-Median @($searched | ForEach-Object { [double]$_.totalMs }))), (Format-Seconds ($searched | Measure-Object totalMs -Maximum).Maximum))
        Write-Host ('  Estimate       about {0:0} min to look up 100 similar new songs in the background' -f ($perTitle * 100 * 3.1 / 60))
    }
    if ($lyrics.Count) {
        Write-Host ('  Lyrics         found for {0} of {1} matches; median {2}' -f $found.Count, $lyrics.Count,
            (Format-Seconds (Get-Median @($lyrics | ForEach-Object { [double]$_.lyrics.ms }))))
    }
    Write-Host "  Report         $Report"
}

if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = Find-Directory @($env:ANDROID_SDK_ROOT, "$dev\sdk", "$env:LOCALAPPDATA\Android\Sdk") 'platform-tools\adb.exe' }
if (!$env:ANDROID_HOME) { throw 'Set ANDROID_HOME to the Android SDK directory.' }
foreach ($pair in @(@('GRADLE_USER_HOME', 'gradle-cache'), @('ANDROID_USER_HOME', 'android-user'), @('ANDROID_AVD_HOME', 'avds'))) {
    if (![Environment]::GetEnvironmentVariable($pair[0]) -and (Test-Path -LiteralPath "$dev\$($pair[1])")) { Set-Item "env:$($pair[0])" "$dev\$($pair[1])" }
}
if (!$SkipBuild -and !$env:JAVA_HOME) {
    $jdks = @(Get-ChildItem -Directory -Path "${env:ProgramFiles(x86)}\Android\openjdk", "$env:ProgramFiles\Android\openjdk" -Filter 'jdk-17*' -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
    $env:JAVA_HOME = Find-Directory ($jdks + "$env:ProgramFiles\Android\Android Studio\jbr") 'bin\java.exe'
    if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to a JDK 17 installation.' }
}
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
if (!$Report) { $Report = Join-Path $root ('build\song-lookup\song-lookup-{0:yyyyMMdd-HHmmss}.csv' -f (Get-Date)) }

$lines = @()
if ($Path) { $lines += @(Get-Content -LiteralPath $Path -Encoding UTF8) }
if ($Title) { $lines += $Title }
if (!$lines) {
    Write-Host 'Paste YouTube links or video titles, one per line. Press Enter on an empty line to start.' -ForegroundColor Cyan
    while ($true) {
        $line = Read-Host
        if ([string]::IsNullOrWhiteSpace($line)) { if ($lines) { break } else { continue } }
        $lines += $line
    }
}

$items = New-Object System.Collections.Generic.List[object]
foreach ($line in $lines) {
    $text = ($line -replace '\s+', ' ').Trim()
    if (!$text -or $text.StartsWith('#')) { continue }
    $artist = ''; $ms = 0; $link = ''; $channel = ''
    if ($text -match '^(.*?)\s+artist=(.*)$') { $text = $Matches[1].Trim(); $artist = $Matches[2].Trim() }
    if ($text -match '^\[(?:(\d+):)?(\d{1,2}):(\d{2})\]\s*(.*)$') {
        $ms = (([int]('0' + $Matches[1]) * 60 + [int]$Matches[2]) * 60 + [int]$Matches[3]) * 1000
        $text = $Matches[4].Trim()
    }
    if ($text -match '^(?:https?://)?(?:www\.|m\.|music\.)?(?:youtube\.com/(?:watch\?(?:\S*?&)?v=|shorts/|live/|embed/)|youtu\.be/)([\w-]{11})') {
        $link = "https://www.youtube.com/watch?v=$($Matches[1])"
        try { $video = Get-Video $Matches[1] }
        catch { Write-Warning "Skipped $text because its title couldn't be read: $($_.Exception.Message)"; continue }
        $text = $video.Title; $channel = $video.Channel
        if (!$ms) { $ms = $video.Seconds * 1000 }
        if (!$ms) { Write-Warning "Couldn't read the length of $link; put it before the link as [m:ss]." }
    }
    if (!$text) { continue }
    $items.Add([pscustomobject]@{ N = $items.Count + 1; Title = $text; Artist = $artist; Ms = [long]$ms; Link = $link; Channel = $channel })
}
if (!$items.Count) { throw 'There are no titles to look up.' }
$all = $items.ToArray()

$startedEmulator = $false; $running = $false; $finished = $false
$savedEncoding = [Console]::OutputEncoding
try {
    [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
    if ($Serial) {
        if (@(Get-Devices) -notcontains $Serial) { throw "Device $Serial isn't connected; '$adb devices' lists connected devices." }
    } else {
        $Serial = @(Get-Devices | Where-Object { $_ -like 'emulator-*' }) | Select-Object -First 1
        if (!$Serial) { $Serial = Start-Emulator; $startedEmulator = $true }
    }

    if (!$SkipBuild) {
        Write-Host 'Building the debug app and the lookup probe...' -ForegroundColor Cyan
        Push-Location $root
        $saved = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        try { & .\gradlew.bat --console=plain --quiet :app:assembleDebug :app:assembleDebugAndroidTest 2>&1 | ForEach-Object { "$_" } | Out-Host }
        finally { $ErrorActionPreference = $saved; Pop-Location }
        if ($LASTEXITCODE) { throw 'The debug build failed.' }
        foreach ($apk in 'app\build\outputs\apk\debug\app-debug.apk', 'app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk') {
            $out = @(Invoke-Native $adb @('-s', $Serial, 'install', '-r', '-t', (Join-Path $root $apk)))
            if ($LASTEXITCODE -or !($out -match '^Success')) {
                $hint = if ($out -match 'UPDATE_INCOMPATIBLE') { ' A differently signed akula.fm Preview is installed: use an emulator, or uninstall akula.fm Preview from the device first (this erases its data).' } else { '' }
                throw "Couldn't install $apk on $Serial`: $($out -join ' ')$hint"
            }
        }
    }
    if (!(Invoke-Native $adb @('-s', $Serial, 'shell', 'pm', 'list', 'instrumentation') | Where-Object { $_ -like "*$runner*" })) {
        throw "The lookup probe isn't installed on $Serial. Run the script without -SkipBuild."
    }

    $results = New-Object System.Collections.Generic.List[object]
    $done = New-Object System.Collections.Generic.HashSet[int]
    $problem = ''
    Write-Host ('Looking up {0} title(s) on {1}. Apple requests are spaced 3.1 s apart, as in the app.' -f $all.Count, $Serial) -ForegroundColor Cyan
    for ($i = 0; $i -lt $all.Count -and !$problem; $i += $batchSize) {
        $batch = @($all[$i..([Math]::Min($i + $batchSize, $all.Count) - 1)])
        $payload = ($batch | ForEach-Object { "{0}`t{1}`t{2}`t{3}" -f $_.N, $_.Ms, $_.Artist, $_.Title }) -join "`n"
        $arguments = @('-s', $Serial, 'shell', 'am', 'instrument', '-w', '-e', 'class', 'fm.akula.player.SongLookupProbeTest',
            '-e', 'songLookupTitles', [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($payload)),
            '-e', 'songLookupLyrics', $(if ($NoLyrics) { 'false' } else { 'true' }), $runner)
        $log = New-Object System.Collections.Generic.List[string]
        $running = $true
        $saved = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        try {
            & $adb @arguments 2>&1 | ForEach-Object {
                $line = "$_"
                $at = $line.IndexOf('PROBE {')
                if ($at -lt 0) { if ($line.Trim()) { $log.Add($line.Trim()) }; return }
                $probe = $line.Substring($at + 6) | ConvertFrom-Json
                if ($probe.event -eq 'start') { Show-Start $all[$probe.n - 1] }
                else { Show-Result $probe; $results.Add($probe); [void]$done.Add([int]$probe.n) }
            }
        } finally { $ErrorActionPreference = $saved }
        $running = $false
        if (@($batch | Where-Object { !$done.Contains([int]$_.N) }).Count) {
            $problem = "The lookup probe stopped early on $Serial. Its output ended with:`n" + (($log | Select-Object -Last 25) -join "`n")
        }
    }
    if ($results.Count) { Save-Results $results; Show-Summary $results }
    if ($problem) { throw $problem }
    $finished = $true
} finally {
    if ($running) { Invoke-Native $adb @('-s', $Serial, 'shell', 'am', 'force-stop', $app) | Out-Null }
    if ($startedEmulator -and !$KeepEmulator) { Invoke-Native $adb @('-s', $Serial, 'emu', 'kill') | Out-Null }
    [Console]::OutputEncoding = $savedEncoding
}
