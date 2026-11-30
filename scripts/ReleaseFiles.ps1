function Get-Sha256([string]$File) {
    $hash = [Security.Cryptography.SHA256]::Create()
    $stream = [IO.File]::OpenRead($File)
    try { [BitConverter]::ToString($hash.ComputeHash($stream)).Replace('-', '').ToLowerInvariant() }
    finally { $stream.Dispose(); $hash.Dispose() }
}

function Copy-VerifiedReleaseFiles([string]$Stage, [string]$Destination, [System.Collections.IDictionary]$Hashes) {
    if (!$Hashes.Contains('SHA256SUMS')) { throw 'Missing release checksum manifest.' }
    $null = New-Item -ItemType Directory -Path $Destination -ErrorAction Stop
    $created = [System.Collections.Generic.List[string]]::new()
    $complete = $false
    try {
        # On Windows a reader can allow copying files but deny renaming their parent directory.
        $names = @($Hashes.Keys | Where-Object { $_ -ne 'SHA256SUMS' }) + 'SHA256SUMS'
        foreach ($name in $names) {
            $path = Join-Path $Destination $name
            $src = [IO.File]::OpenRead((Join-Path $Stage $name))
            try {
                $dst = [IO.File]::Open($path, 'CreateNew', 'Write', 'None')
                try { $created.Add($path); $src.CopyTo($dst) }
                finally { $dst.Dispose() }
            } finally { $src.Dispose() }
            if ((Get-Sha256 $path) -ne $Hashes[$name]) { throw "Release copy failed verification: $name" }
        }
        $complete = $true
    } finally {
        if (!$complete) {
            foreach ($path in $created) { [IO.File]::Delete($path) }
            if (!(Get-ChildItem -LiteralPath $Destination -Force)) { [IO.Directory]::Delete($Destination) }
        }
    }
}
