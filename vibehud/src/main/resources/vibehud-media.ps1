# VibeHUD media bridge: reads the Windows "now playing" session and prints one JSON line per second.
# Commands arrive on stdin: playpause | next | prev
$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$utf8 = New-Object System.Text.UTF8Encoding($false)
$out = New-Object System.IO.StreamWriter([Console]::OpenStandardOutput(), $utf8)
$out.AutoFlush = $true

$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]

function Await($op, $type) {
    $task = $asTaskGeneric.MakeGenericMethod($type).Invoke($null, @($op))
    [void]$task.Wait(-1)
    $task.Result
}

$MgrType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
$PropsType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties, Windows.Media.Control, ContentType = WindowsRuntime]
$StreamType = [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType = WindowsRuntime]

$mgr = Await ($MgrType::RequestAsync()) $MgrType
if (-not $mgr) {
    $out.WriteLine('{"type":"error","msg":"Windows media session API not available (needs Windows 10 1809+)."}')
    exit 1
}

function Pick-Session {
    foreach ($s in $mgr.GetSessions()) {
        if ([int]$s.GetPlaybackInfo().PlaybackStatus -eq 4) { return $s }
    }
    return $mgr.GetCurrentSession()
}

$DRType = [Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]

function Dbg($m) {
    $out.WriteLine((@{ type = 'dbg'; msg = [string]$m } | ConvertTo-Json -Compress))
}

function Get-Thumb($props) {
    $ref = $props.Thumbnail
    if (-not $ref) { Dbg 'app gives no thumbnail'; return $null }
    $stream = $null
    try { $stream = Await ($ref.OpenReadAsync()) $StreamType } catch { Dbg ('open failed: ' + $_.Exception.Message); return $null }
    if (-not $stream) { Dbg 'thumbnail stream is null'; return $null }
    try {
        $net = [System.IO.WindowsRuntimeStreamExtensions]::AsStreamForRead($stream)
        $ms = New-Object System.IO.MemoryStream
        $net.CopyTo($ms)
        if ($ms.Length -gt 0) { return [Convert]::ToBase64String($ms.ToArray()) }
    } catch { Dbg ('stream read failed: ' + $_.Exception.Message) }
    try {
        $size = [uint32]$stream.Size
        $dr = $DRType::new($stream)
        [void](Await ($dr.LoadAsync($size)) ([uint32]))
        $bytes = New-Object byte[] $size
        $dr.ReadBytes($bytes)
        if ($bytes.Length -gt 0) { return [Convert]::ToBase64String($bytes) }
    } catch { Dbg ('datareader failed: ' + $_.Exception.Message) }
    Dbg 'thumbnail empty'
    return $null
}

$stdin = New-Object System.IO.StreamReader([Console]::OpenStandardInput())
$readTask = $stdin.ReadLineAsync()
$artKey = ''; $artTries = 0; $artSent = $false

while ($true) {
    try {
        if ($readTask.IsCompleted) {
            $cmd = $readTask.Result
            if ($cmd -eq $null) { break }  # Minecraft closed the pipe
            $readTask = $stdin.ReadLineAsync()
            $s = Pick-Session
            if ($s) {
                switch ($cmd.Trim()) {
                    'playpause' { [void](Await ($s.TryTogglePlayPauseAsync()) ([bool])) }
                    'next'      { [void](Await ($s.TrySkipNextAsync()) ([bool])) }
                    'prev'      { [void](Await ($s.TrySkipPreviousAsync()) ([bool])) }
                }
            }
        }

        $s = Pick-Session
        if (-not $s) {
            $out.WriteLine('{"type":"state","has":false}')
        } else {
            $props = Await ($s.TryGetMediaPropertiesAsync()) $PropsType
            $pb = $s.GetPlaybackInfo()
            $tl = $s.GetTimelineProperties()
            $playing = ([int]$pb.PlaybackStatus -eq 4)
            $start = $tl.StartTime.TotalMilliseconds
            $dur = $tl.EndTime.TotalMilliseconds - $start
            $pos = $tl.Position.TotalMilliseconds - $start
            if ($playing -and $tl.LastUpdatedTime.Year -gt 2000) {
                $pos += ([DateTimeOffset]::UtcNow - $tl.LastUpdatedTime).TotalMilliseconds
            }
            if ($dur -gt 0 -and $pos -gt $dur) { $pos = $dur }
            if ($pos -lt 0) { $pos = 0 }
            if ($dur -lt 0) { $dur = 0 }

            $o = [ordered]@{
                type = 'state'; has = $true; playing = $playing
                title = [string]$props.Title; artist = [string]$props.Artist; album = [string]$props.AlbumTitle
                pos = [long]$pos; dur = [long]$dur; app = [string]$s.SourceAppUserModelId
            }
            $out.WriteLine(($o | ConvertTo-Json -Compress))

            $key = [string]$props.Title + '|' + [string]$props.Artist
            if ($key -ne $artKey) { $artKey = $key; $artTries = 0; $artSent = $false }
            if (-not $artSent -and $artTries -lt 15) {
                $artTries++
                $b64 = Get-Thumb $props
                if ($b64) {
                    $out.WriteLine((@{ type = 'art'; data = $b64 } | ConvertTo-Json -Compress))
                    $artSent = $true
                }
            }
        }
    } catch { }
    Start-Sleep -Milliseconds 700
}
