$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Runtime.WindowsRuntime
Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @"
using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
public class ArtNorm {
    public static string Normalize(byte[] raw) {
        if (raw == null || raw.Length < 64) return "";
        string mime = (raw.Length > 4 && raw[0] == 137 && raw[1] == 80) ? "image/png" : "image/jpeg";
        try {
            using (MemoryStream ms = new MemoryStream(raw))
            using (Image img = Image.FromStream(ms)) {
                int w = img.Width, h = img.Height;
                if (w > 420 || h > 420 || raw.Length > 180000) {
                    int maxSide = Math.Max(w, h);
                    double scale = maxSide > 420 ? (420.0 / maxSide) : 1.0;
                    int nw = Math.Max(1, (int)Math.Round(w * scale));
                    int nh = Math.Max(1, (int)Math.Round(h * scale));
                    using (Bitmap bmp = new Bitmap(nw, nh))
                    using (Graphics g = Graphics.FromImage(bmp)) {
                        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                        g.SmoothingMode = SmoothingMode.HighQuality;
                        g.DrawImage(img, 0, 0, nw, nh);
                        ImageCodecInfo jpg = null;
                        foreach (ImageCodecInfo c in ImageCodecInfo.GetImageEncoders()) {
                            if (c.MimeType == "image/jpeg") { jpg = c; break; }
                        }
                        using (MemoryStream outMs = new MemoryStream()) {
                            if (jpg != null) {
                                EncoderParameters ep = new EncoderParameters(1);
                                ep.Param[0] = new EncoderParameter(Encoder.Quality, 84L);
                                bmp.Save(outMs, jpg, ep);
                            } else {
                                bmp.Save(outMs, ImageFormat.Jpeg);
                            }
                            return "data:image/jpeg;base64," + Convert.ToBase64String(outMs.ToArray());
                        }
                    }
                }
            }
        } catch {}
        return "data:" + mime + ";base64," + Convert.ToBase64String(raw);
    }
}
public class AudioVol {
    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator { int NotImpl1(); [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppDevice); }
    [Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice { [PreserveSig] int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface); }
    [Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioEndpointVolume {
        int RegisterControlChangeNotify(IntPtr pNotify); int UnregisterControlChangeNotify(IntPtr pNotify);
        int GetChannelCount(out uint pnChannelCount); int SetMasterVolumeLevel(float fLevelDB, ref Guid pguidEventContext);
        int SetMasterVolumeLevelScalar(float fLevel, ref Guid pguidEventContext); int GetMasterVolumeLevel(out float pfLevelDB);
        int GetMasterVolumeLevelScalar(out float pfLevel); int SetChannelVolumeLevel(uint nChannel, float fLevelDB, ref Guid pguidEventContext);
        int SetChannelVolumeLevelScalar(uint nChannel, float fLevel, ref Guid pguidEventContext); int GetChannelVolumeLevel(uint nChannel, out float pfLevelDB);
        int GetChannelVolumeLevelScalar(uint nChannel, out float pfLevel); int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, ref Guid pguidEventContext);
        int GetMute(out bool pbMute);
    }
    static IAudioEndpointVolume _cachedEp;
    static IAudioEndpointVolume Ep() {
        if (_cachedEp != null) return _cachedEp;
        var t = Type.GetTypeFromCLSID(new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E"));
        IMMDeviceEnumerator en = null;
        IMMDevice dev = null;
        try {
            en = (IMMDeviceEnumerator)Activator.CreateInstance(t);
            en.GetDefaultAudioEndpoint(0, 1, out dev);
            if (dev == null) throw new COMException("No audio endpoint");
            var iid = typeof(IAudioEndpointVolume).GUID; object o;
            dev.Activate(ref iid, 23, IntPtr.Zero, out o);
            _cachedEp = (IAudioEndpointVolume)o;
            return _cachedEp;
        } finally {
            if (dev != null) try { Marshal.ReleaseComObject(dev); } catch {}
            if (en != null) try { Marshal.ReleaseComObject(en); } catch {}
        }
    }
    static void ResetEp() {
        if (_cachedEp != null) { try { Marshal.ReleaseComObject(_cachedEp); } catch {} _cachedEp = null; }
    }
    public static int Level() {
        try { float v; Ep().GetMasterVolumeLevelScalar(out v); return (int)Math.Round(v * 100); }
        catch { ResetEp(); float v; Ep().GetMasterVolumeLevelScalar(out v); return (int)Math.Round(v * 100); }
    }
    public static bool Muted() {
        try { bool m; Ep().GetMute(out m); return m; }
        catch { ResetEp(); bool m; Ep().GetMute(out m); return m; }
    }
    public static void Set(int pct) {
        var g = Guid.Empty;
        try { Ep().SetMasterVolumeLevelScalar(Math.Max(0f, Math.Min(1f, pct / 100f)), ref g); }
        catch { ResetEp(); Ep().SetMasterVolumeLevelScalar(Math.Max(0f, Math.Min(1f, pct / 100f)), ref g); }
    }
    public static void Mute(bool m) {
        var g = Guid.Empty;
        try { Ep().SetMute(m, ref g); }
        catch { ResetEp(); Ep().SetMute(m, ref g); }
    }
}
"@
$managerType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType=WindowsRuntime]
$propertiesType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties, Windows.Media.Control, ContentType=WindowsRuntime]
$streamType = [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType=WindowsRuntime]
$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1
$asStream = [System.IO.WindowsRuntimeStreamExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsStream' -and $_.GetParameters().Count -eq 1
} | Select-Object -First 1
function Await-Result($operation, $resultType) {
    $task = $asTask.MakeGenericMethod($resultType).Invoke($null, @($operation))
    if (-not $task.Wait(4000)) { throw 'Media app did not respond.' }
    return $task.Result
}
$manager = $null
try { $manager = Await-Result ($managerType::RequestAsync()) $managerType } catch {}
$artId = ''
$artwork = ''
$artRetries = 0
while ($null -ne ($line = [Console]::ReadLine())) {
    try {
        $command = $line | ConvertFrom-Json
        $vol = $null; $muted = $false
        try { $vol = [AudioVol]::Level(); $muted = [AudioVol]::Muted() } catch {}
        if ($command.action -eq 'vol_up') {
            [AudioVol]::Mute($false); [AudioVol]::Set(([AudioVol]::Level()) + 6)
            @{ ok = $true; volume = [AudioVol]::Level(); muted = [AudioVol]::Muted() } | ConvertTo-Json -Compress
            continue
        } elseif ($command.action -eq 'vol_down') {
            [AudioVol]::Set(([AudioVol]::Level()) - 6)
            @{ ok = $true; volume = [AudioVol]::Level(); muted = [AudioVol]::Muted() } | ConvertTo-Json -Compress
            continue
        } elseif ($command.action -eq 'vol_mute') {
            [AudioVol]::Mute(-not ([AudioVol]::Muted()))
            @{ ok = $true; volume = [AudioVol]::Level(); muted = [AudioVol]::Muted() } | ConvertTo-Json -Compress
            continue
        }
        if ($null -eq $manager) {
            try { $manager = Await-Result ($managerType::RequestAsync()) $managerType } catch {}
        }
        $session = if ($null -ne $manager) { $manager.GetCurrentSession() } else { $null }
        try {
            $allSessions = if ($null -ne $manager) { $manager.GetSessions() } else { $null }
            if ($allSessions -and $allSessions.Count -gt 0) {
                $playingSession = $null
                foreach ($s in $allSessions) {
                    try {
                        if ($s.GetPlaybackInfo().PlaybackStatus.ToString() -eq 'Playing') {
                            $playingSession = $s
                            break
                        }
                    } catch {}
                }
                if ($null -ne $playingSession) { $session = $playingSession }
                elseif ($null -eq $session) { $session = $allSessions[0] }
            }
        } catch {}
        if ($command.action -eq 'state') {
            if ($null -eq $session) {
                $artId = ''; $artwork = ''; $artRetries = 0
                @{ available = $false; title = ''; artist = ''; status = 'Stopped'; source = ''; volume = $vol; muted = $muted } | ConvertTo-Json -Compress
            } else {
                $props = Await-Result ($session.TryGetMediaPropertiesAsync()) $propertiesType
                $playback = $session.GetPlaybackInfo()
                $tTitle = [string]$props.Title
                $nextArtId = $session.SourceAppUserModelId + '|' + $tTitle + '|' + [string]$props.Artist
                if ($tTitle -eq '' -or $tTitle -eq 'Not Playing') {
                    $artId = ''; $artwork = ''; $artRetries = 0
                } elseif ($nextArtId -ne $artId) {
                    $artId = $nextArtId
                    $artwork = ''
                    $artRetries = 0
                }
                if ($artwork -eq '' -and $artId -ne '' -and $artRetries -lt 40) {
                    $artRetries++
                    if ($artRetries -le 12 -or ($artRetries % 3 -eq 0)) {
                        try {
                            if ($null -ne $props.Thumbnail) {
                                $stream = Await-Result ($props.Thumbnail.OpenReadAsync()) $streamType
                                try {
                                    if ($null -ne $stream) {
                                        $readStream = $asStream.Invoke($null, @($stream))
                                        $memory = [IO.MemoryStream]::new()
                                        try {
                                            $buffer = New-Object byte[] 8192
                                            while (($count = $readStream.Read($buffer, 0, $buffer.Length)) -gt 0) {
                                                if ($memory.Length + $count -gt 6291456) { throw 'Thumbnail too large.' }
                                                $memory.Write($buffer, 0, $count)
                                            }
                                            $bytes = $memory.ToArray()
                                            $normalized = [ArtNorm]::Normalize($bytes)
                                            if ($normalized -ne '') { $artwork = $normalized }
                                        } finally { $memory.Dispose(); $readStream.Dispose() }
                                    }
                                } finally { if ($null -ne $stream) { try { $stream.Dispose() } catch {} } }
                            }
                        } catch { $artwork = '' }
                    }
                }
                $timeline = $session.GetTimelineProperties()
                $statusStr = $playback.PlaybackStatus.ToString()
                $pos = ($timeline.Position - $timeline.StartTime).TotalSeconds
                if ($pos -lt 0) { $pos = 0 }
                $dur = ($timeline.EndTime - $timeline.StartTime).TotalSeconds
                if ($statusStr -eq 'Playing' -and $timeline.LastUpdatedTime.Year -gt 2000) {
                    $delta = ([DateTimeOffset]::UtcNow - $timeline.LastUpdatedTime).TotalSeconds
                    if ($delta -gt 0 -and $delta -lt 7200) {
                        $pos = $pos + $delta
                        if ($dur -gt 0 -and $pos -gt $dur) { $pos = $dur }
                    }
                }
                $albumTitle = ''
                try { $albumTitle = $props.AlbumTitle } catch {}
                $canSeek = $false; $canShuffle = $false; $canRepeat = $false
                $shuffleOn = $false; $repeatMode = 'None'
                try { $canSeek = [bool]$playback.Controls.IsPlaybackPositionEnabled } catch {}
                try { $canShuffle = [bool]$playback.Controls.IsShuffleEnabled; $shuffleOn = [bool]$playback.IsShuffleActive } catch {}
                try { $canRepeat = [bool]$playback.Controls.IsRepeatEnabled; $repeatMode = $playback.AutoRepeatMode.ToString() } catch {}
                @{ available = $true; title = $props.Title; artist = $props.Artist; album = $albumTitle;
                   artwork = $artwork; position = $pos; duration = $dur;
                   sampledAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds();
                   status = $statusStr; source = $session.SourceAppUserModelId;
                   volume = $vol; muted = $muted;
                   canToggle = $playback.Controls.IsPlayPauseToggleEnabled;
                   canNext = $playback.Controls.IsNextEnabled; canPrevious = $playback.Controls.IsPreviousEnabled;
                   canSeek = $canSeek; canShuffle = $canShuffle; shuffle = $shuffleOn;
                   canRepeat = $canRepeat; repeat = $repeatMode
                } | ConvertTo-Json -Compress
            }
        } elseif ($null -eq $session) {
            @{ ok = $false; error = 'Open a music player on your PC first.' } | ConvertTo-Json -Compress
        } elseif ($command.action -eq 'seek') {
            $secs = [double]$command.position
            if ($secs -lt 0) { $secs = 0 }
            $result = Await-Result ($session.TryChangePlaybackPositionAsync([TimeSpan]::FromSeconds($secs).Ticks)) ([bool])
            @{ ok = [bool]$result; error = $(if (-not $result) { 'The player declined seeking.' } else { '' }) } | ConvertTo-Json -Compress
        } elseif ($command.action -eq 'shuffle') {
            $pb = $session.GetPlaybackInfo()
            $next = -not ([bool]$pb.IsShuffleActive)
            $result = Await-Result ($session.TryChangeShuffleActiveAsync($next)) ([bool])
            @{ ok = [bool]$result; shuffle = $next; error = $(if (-not $result) { 'The player declined shuffle.' } else { '' }) } | ConvertTo-Json -Compress
        } elseif ($command.action -eq 'repeat') {
            $pb = $session.GetPlaybackInfo()
            $cur = $pb.AutoRepeatMode.ToString()
            $nextMode = if ($cur -eq 'None') { [Windows.Media.MediaPlaybackAutoRepeatMode]::List } elseif ($cur -eq 'List') { [Windows.Media.MediaPlaybackAutoRepeatMode]::Track } else { [Windows.Media.MediaPlaybackAutoRepeatMode]::None }
            $result = Await-Result ($session.TryChangeAutoRepeatModeAsync($nextMode)) ([bool])
            @{ ok = [bool]$result; repeat = $nextMode.ToString(); error = $(if (-not $result) { 'The player declined repeat.' } else { '' }) } | ConvertTo-Json -Compress
        } else {
            $operation = switch ($command.action) {
                'toggle' { $session.TryTogglePlayPauseAsync() }
                'next' { $session.TrySkipNextAsync() }
                'previous' { $session.TrySkipPreviousAsync() }
                default { throw 'Unknown media action.' }
            }
            $result = Await-Result $operation ([bool])
            @{ ok = [bool]$result; error = $(if (-not $result) { 'The player declined this control.' } else { '' }) } | ConvertTo-Json -Compress
        }
    } catch {
        @{ ok = $false; available = $false; error = 'Windows media session is unavailable.' } | ConvertTo-Json -Compress
    }
}
