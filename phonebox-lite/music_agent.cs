using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using Windows.Foundation;
using Windows.Media;
using Windows.Media.Control;
using Windows.Storage.Streams;

internal static class AudioVol {
    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDeviceEnumerator {
        int NotImpl1();
        [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppDevice);
    }

    [Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDevice {
        [PreserveSig] int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
    }

    [Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioEndpointVolume {
        int RegisterControlChangeNotify(IntPtr pNotify);
        int UnregisterControlChangeNotify(IntPtr pNotify);
        int GetChannelCount(out uint pnChannelCount);
        int SetMasterVolumeLevel(float fLevelDB, ref Guid pguidEventContext);
        int SetMasterVolumeLevelScalar(float fLevel, ref Guid pguidEventContext);
        int GetMasterVolumeLevel(out float pfLevelDB);
        int GetMasterVolumeLevelScalar(out float pfLevel);
        int SetChannelVolumeLevel(uint nChannel, float fLevelDB, ref Guid pguidEventContext);
        int SetChannelVolumeLevelScalar(uint nChannel, float fLevel, ref Guid pguidEventContext);
        int GetChannelVolumeLevel(uint nChannel, out float pfLevelDB);
        int GetChannelVolumeLevelScalar(uint nChannel, out float pfLevel);
        int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, ref Guid pguidEventContext);
        int GetMute(out bool pbMute);
    }

    private static IAudioEndpointVolume Ep() {
        var t = Type.GetTypeFromCLSID(new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E"));
        var en = (IMMDeviceEnumerator)Activator.CreateInstance(t);
        IMMDevice dev;
        en.GetDefaultAudioEndpoint(0, 1, out dev);
        var iid = typeof(IAudioEndpointVolume).GUID;
        object o;
        dev.Activate(ref iid, 23, IntPtr.Zero, out o);
        return (IAudioEndpointVolume)o;
    }

    public static int Level() {
        float v;
        Ep().GetMasterVolumeLevelScalar(out v);
        return (int)Math.Round(v * 100.0);
    }

    public static bool Muted() {
        bool m;
        Ep().GetMute(out m);
        return m;
    }

    public static void Set(int pct) {
        var g = Guid.Empty;
        Ep().SetMasterVolumeLevelScalar(Math.Max(0f, Math.Min(1f, pct / 100f)), ref g);
    }

    public static void Mute(bool m) {
        var g = Guid.Empty;
        Ep().SetMute(m, ref g);
    }
}

internal static class Program {
    private static T AwaitOp<T>(IAsyncOperation<T> op) {
        using (var ev = new ManualResetEventSlim(false)) {
            op.Completed = (info, status) => ev.Set();
            if (op.Status == AsyncStatus.Started && !ev.Wait(4000)) {
                throw new TimeoutException("Media app did not respond.");
            }
            return op.GetResults();
        }
    }

    private static GlobalSystemMediaTransportControlsSession PickSession(GlobalSystemMediaTransportControlsSessionManager mgr) {
        var cur = mgr.GetCurrentSession();
        try {
            var all = mgr.GetSessions();
            if (all != null && all.Count > 0) {
                foreach (var s in all) {
                    try {
                        if (s.GetPlaybackInfo().PlaybackStatus == GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing) {
                            return s;
                        }
                    } catch { }
                }
                if (cur == null) cur = all[0];
            }
        } catch { }
        return cur;
    }

    private static string NormalizeThumbDataUrl(byte[] raw) {
        if (raw == null || raw.Length < 64) return "";
        bool isPng = (raw[0] == 137 && raw[1] == 80 && raw[2] == 78 && raw[3] == 71);
        bool isJpg = (raw[0] == 255 && raw[1] == 216);
        if ((isPng || isJpg) && raw.Length <= 262144) {
            return "data:" + (isPng ? "image/png" : "image/jpeg") + ";base64," + Convert.ToBase64String(raw);
        }
        try {
            using (var msIn = new MemoryStream(raw))
            using (var src = Image.FromStream(msIn, false, true)) {
                int maxSide = Math.Max(1, Math.Max(src.Width, src.Height));
                int outW = src.Width > 420 || src.Height > 420 ? Math.Max(1, (int)Math.Round(src.Width * 420.0 / maxSide)) : src.Width;
                int outH = src.Width > 420 || src.Height > 420 ? Math.Max(1, (int)Math.Round(src.Height * 420.0 / maxSide)) : src.Height;
                using (var dst = new Bitmap(outW, outH))
                using (var g = Graphics.FromImage(dst)) {
                    g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                    g.DrawImage(src, 0, 0, outW, outH);
                    using (var msOut = new MemoryStream()) {
                        dst.Save(msOut, ImageFormat.Jpeg);
                        return "data:image/jpeg;base64," + Convert.ToBase64String(msOut.ToArray());
                    }
                }
            }
        } catch {
            if (isPng || isJpg) {
                return "data:" + (isPng ? "image/png" : "image/jpeg") + ";base64," + Convert.ToBase64String(raw);
            }
            return "";
        }
    }

    [STAThread]
    private static void Main() {
        Console.InputEncoding = new UTF8Encoding(false);
        Console.OutputEncoding = new UTF8Encoding(false);
        var ser = new JavaScriptSerializer { MaxJsonLength = 8 * 1024 * 1024 };
        var mgr = AwaitOp(GlobalSystemMediaTransportControlsSessionManager.RequestAsync());

        string cachedArtKey = "";
        string cachedArtwork = "";
        int artRetries = 0;

        string line;
        while ((line = Console.ReadLine()) != null) {
            try {
                var cmd = ser.Deserialize<Dictionary<string, object>>(line);
                string action = cmd != null && cmd.ContainsKey("action") ? Convert.ToString(cmd["action"]) : "state";

                int? vol = null;
                bool muted = false;
                try { vol = AudioVol.Level(); muted = AudioVol.Muted(); } catch { }

                if (action == "vol_up") {
                    AudioVol.Mute(false);
                    AudioVol.Set((vol ?? 50) + 6);
                    Console.WriteLine(ser.Serialize(new { ok = true, volume = AudioVol.Level(), muted = AudioVol.Muted() }));
                    continue;
                }
                if (action == "vol_down") {
                    AudioVol.Set((vol ?? 50) - 6);
                    Console.WriteLine(ser.Serialize(new { ok = true, volume = AudioVol.Level(), muted = AudioVol.Muted() }));
                    continue;
                }
                if (action == "vol_mute") {
                    AudioVol.Mute(!AudioVol.Muted());
                    Console.WriteLine(ser.Serialize(new { ok = true, volume = AudioVol.Level(), muted = AudioVol.Muted() }));
                    continue;
                }

                var session = PickSession(mgr);
                if (action == "state") {
                    if (session == null) {
                        cachedArtKey = ""; cachedArtwork = ""; artRetries = 0;
                        Console.WriteLine(ser.Serialize(new { available = false, title = "", artist = "", status = "Stopped", source = "", volume = vol, muted = muted }));
                        continue;
                    }

                    var props = AwaitOp(session.TryGetMediaPropertiesAsync());
                    var pb = session.GetPlaybackInfo();
                    string title = props.Title ?? "";
                    string artist = props.Artist ?? "";
                    string album = "";
                    try { album = props.AlbumTitle ?? ""; } catch { }

                    string nextKey = (session.SourceAppUserModelId ?? "") + "|" + title + "|" + artist;
                    if (string.IsNullOrEmpty(title) || title == "Not Playing") {
                        cachedArtKey = ""; cachedArtwork = ""; artRetries = 0;
                    } else if (nextKey != cachedArtKey) {
                        cachedArtKey = nextKey; cachedArtwork = ""; artRetries = 0;
                    }

                    if (cachedArtwork.Length == 0 && cachedArtKey.Length > 0 && artRetries < 40) {
                        artRetries++;
                        if (artRetries <= 12 || (artRetries % 3 == 0)) {
                            try {
                                if (props.Thumbnail != null) {
                                    using (var rStream = AwaitOp(props.Thumbnail.OpenReadAsync())) {
                                        ulong sz = rStream.Size;
                                        if (sz > 64 && sz <= 6291456) {
                                            using (var reader = new DataReader(rStream.GetInputStreamAt(0))) {
                                                uint loaded = AwaitOp(reader.LoadAsync((uint)sz));
                                                if (loaded > 64) {
                                                    byte[] bytes = new byte[loaded];
                                                    reader.ReadBytes(bytes);
                                                    string dataUrl = NormalizeThumbDataUrl(bytes);
                                                    if (dataUrl.Length > 0) cachedArtwork = dataUrl;
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch { }
                        }
                    }

                    var tl = session.GetTimelineProperties();
                    string statusStr = pb.PlaybackStatus.ToString();
                    double pos = Math.Max(0.0, (tl.Position - tl.StartTime).TotalSeconds);
                    double dur = Math.Max(0.0, (tl.EndTime - tl.StartTime).TotalSeconds);
                    if (statusStr == "Playing" && tl.LastUpdatedTime.Year > 2000) {
                        double delta = (DateTimeOffset.UtcNow - tl.LastUpdatedTime).TotalSeconds;
                        if (delta > 0 && delta < 7200) {
                            pos += delta;
                            if (dur > 0 && pos > dur) pos = dur;
                        }
                    }

                    bool canSeek = false, canShuffle = false, canRepeat = false, shuffleOn = false;
                    string repeatMode = "None";
                    try { canSeek = pb.Controls.IsPlaybackPositionEnabled; } catch { }
                    try { canShuffle = pb.Controls.IsShuffleEnabled; shuffleOn = pb.IsShuffleActive ?? false; } catch { }
                    try { canRepeat = pb.Controls.IsRepeatEnabled; repeatMode = pb.AutoRepeatMode.HasValue ? pb.AutoRepeatMode.Value.ToString() : "None"; } catch { }

                    Console.WriteLine(ser.Serialize(new {
                        available = true,
                        title = title,
                        artist = artist,
                        album = album,
                        artwork = cachedArtwork,
                        position = pos,
                        duration = dur,
                        sampledAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                        status = statusStr,
                        source = session.SourceAppUserModelId ?? "",
                        volume = vol,
                        muted = muted,
                        canToggle = pb.Controls.IsPlayPauseToggleEnabled,
                        canNext = pb.Controls.IsNextEnabled,
                        canPrevious = pb.Controls.IsPreviousEnabled,
                        canSeek = canSeek,
                        canShuffle = canShuffle,
                        shuffle = shuffleOn,
                        canRepeat = canRepeat,
                        repeat = repeatMode
                    }));
                } else if (session == null) {
                    Console.WriteLine(ser.Serialize(new { ok = false, error = "Open a music player on your PC first." }));
                } else if (action == "seek") {
                    double secs = cmd.ContainsKey("position") ? Math.Max(0.0, Convert.ToDouble(cmd["position"])) : 0.0;
                    bool ok = AwaitOp(session.TryChangePlaybackPositionAsync(TimeSpan.FromSeconds(secs).Ticks));
                    Console.WriteLine(ser.Serialize(new { ok = ok, error = ok ? "" : "The player declined seeking." }));
                } else if (action == "shuffle") {
                    bool next = !(session.GetPlaybackInfo().IsShuffleActive ?? false);
                    bool ok = AwaitOp(session.TryChangeShuffleActiveAsync(next));
                    Console.WriteLine(ser.Serialize(new { ok = ok, shuffle = next, error = ok ? "" : "The player declined shuffle." }));
                } else if (action == "repeat") {
                    var cur = session.GetPlaybackInfo().AutoRepeatMode ?? MediaPlaybackAutoRepeatMode.None;
                    var nxt = cur == MediaPlaybackAutoRepeatMode.None ? MediaPlaybackAutoRepeatMode.List
                            : (cur == MediaPlaybackAutoRepeatMode.List ? MediaPlaybackAutoRepeatMode.Track : MediaPlaybackAutoRepeatMode.None);
                    bool ok = AwaitOp(session.TryChangeAutoRepeatModeAsync(nxt));
                    Console.WriteLine(ser.Serialize(new { ok = ok, repeat = nxt.ToString(), error = ok ? "" : "The player declined repeat." }));
                } else {
                    IAsyncOperation<bool> op;
                    if (action == "toggle") op = session.TryTogglePlayPauseAsync();
                    else if (action == "next") op = session.TrySkipNextAsync();
                    else if (action == "previous") op = session.TrySkipPreviousAsync();
                    else throw new InvalidOperationException("Unknown action");
                    bool ok = AwaitOp(op);
                    Console.WriteLine(ser.Serialize(new { ok = ok, error = ok ? "" : "The player declined this control." }));
                }
            } catch {
                Console.WriteLine("{\"ok\":false,\"available\":false,\"error\":\"Windows media session is unavailable.\"}");
            }
        }
    }
}
