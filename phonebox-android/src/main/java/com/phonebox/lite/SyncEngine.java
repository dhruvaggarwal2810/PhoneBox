package com.phonebox.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight native transport for PhoneBox Lite:
 * - UDP LAN auto-discovery (port 8781)
 * - Persistent TCP NDJSON delta stream (Wi-Fi or USB ADB forward 127.0.0.1:8781)
 * - HTTP fallback polling (/api/lite) when TCP is blocked
 * - Automatic exponential backoff reconnection & safe migration import
 */
public final class SyncEngine {
    public interface Listener {
        void onConnectionChanged();
        void onStateUpdated(String what);
        void onPairingResult(boolean ok, String message);
        void onToast(String message);
    }

    public static final class DiscoveredHost {
        public final String host;
        public final String ip;
        public final int httpPort;
        public final int streamPort;

        public DiscoveredHost(String host, String ip, int httpPort, int streamPort) {
            this.host = host;
            this.ip = ip;
            this.httpPort = httpPort;
            this.streamPort = streamPort;
        }
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final AssetCache cache;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService netExec = Executors.newFixedThreadPool(3);
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();

    private volatile boolean running = false;
    private volatile boolean connected = false;
    private volatile String transportMode = "Offline"; // "Wi-Fi TCP", "USB ADB", "HTTP Poll", "Offline"
    private volatile String connModePref = "wifi";     // "wifi" | "usb"
    private volatile String perfMode = "balanced";     // "eco" | "balanced" | "visual"
    private volatile String currentScreen = "clock";
    private volatile String serverIp = "";
    private volatile int httpPort = 8780;
    private volatile int streamPort = 8781;
    private volatile String pairingKey = "";
    private volatile String pcHostname = "Desktop PC";
    private volatile boolean desktopRendererActive = false;

    private volatile long lastSuccessMs = 0L;
    private volatile long bytesRx = 0L;
    private volatile long msgCount = 0L;
    private volatile long reconnectCount = 0L;
    private volatile long lastStatPushMs = 0L;

    // Live state mirrors (updated from delta messages, kept offline when disconnected)
    public volatile double cpu = -1;
    public volatile int ramPct = -1;
    public volatile double ramUsedGb = 0;
    public volatile double ramTotalGb = 0;
    public volatile long diskFreeGb = -1;
    public volatile String diskName = "C:";
    public volatile long netDownBps = -1;
    public volatile long netUpBps = -1;
    public volatile int batteryPct = -1;
    public volatile boolean batteryCharging = false;

    public volatile boolean weatherAvailable = false;
    public volatile int weatherTemp = 0;
    public volatile String weatherCond = "";
    public volatile String weatherCity = "";
    public volatile int weatherHigh = 0;
    public volatile int weatherLow = 0;
    public volatile int weatherHumidity = 0;
    public volatile int weatherWind = 0;
    public volatile String weatherSunset = "--:--";

    public volatile boolean mediaAvailable = false;
    public volatile String mediaTitle = "Nothing playing";
    public volatile String mediaArtist = "";
    public volatile String mediaAlbum = "";
    public volatile String mediaStatus = "Stopped";
    public volatile String mediaSource = "";
    public volatile double mediaPosition = 0;
    public volatile double mediaDuration = 0;
    public volatile long mediaSampleLocalMs = 0L;
    public volatile String mediaArtId = "";
    public volatile int pcVolume = -1;
    public volatile boolean pcMuted = false;
    public volatile boolean canSeek = false;
    public volatile boolean canNext = false;
    public volatile boolean canPrev = false;
    public volatile boolean canToggle = false;
    public volatile boolean canShuffle = false;
    public volatile boolean shuffleOn = false;
    public volatile boolean canRepeat = false;
    public volatile String repeatMode = "None";

    public volatile long focusDuration = 1500;
    public volatile long focusLeft = 1500;
    public volatile long focusEndMs = 0L;
    public volatile long focusUpdatedMs = 0L;
    public volatile String noteText = "";
    public volatile JSONArray todos = new JSONArray();
    public volatile JSONArray wallpapers = new JSONArray();
    public volatile JSONArray album = new JSONArray();
    public volatile String horoscopeSign = "scorpio";
    public volatile JSONObject horoscopeData = null;

    private Socket activeSocket;
    private OutputStream activeOut;
    private ServerSocket usbListenSocket;
    private volatile String pendingUsbPin;
    private final Object writeLock = new Object();
    private final ConcurrentHashMap<Integer, FetchWaiter> pendingFetches = new ConcurrentHashMap<Integer, FetchWaiter>();
    private Thread workerThread;
    private int msgSeq = 1;

    private static final class FetchWaiter {
        JSONObject resp;
        boolean done;
    }

    public SyncEngine(Context ctx, AssetCache cache) {
        this.ctx = ctx.getApplicationContext();
        this.cache = cache;
        this.prefs = this.ctx.getSharedPreferences("phonebox_native", Context.MODE_PRIVATE);
        loadLocalState();
    }

    private void loadLocalState() {
        try {
            serverIp = sanitizeHost(prefs.getString("server_ip", ""));
            httpPort = prefs.getInt("http_port", 8780);
            streamPort = prefs.getInt("stream_port", 8781);
            pairingKey = prefs.getString("pairing_key", "");
            pcHostname = prefs.getString("pc_host", "Desktop PC");
            connModePref = prefs.getString("conn_mode", "wifi");
            perfMode = prefs.getString("perf_mode", "balanced");
            noteText = prefs.getString("note_text", "");
            focusDuration = prefs.getLong("focus_dur", 1500);
            focusLeft = prefs.getLong("focus_left", 1500);
            focusEndMs = prefs.getLong("focus_end", 0L);
            focusUpdatedMs = prefs.getLong("focus_updated", 0L);
            weatherAvailable = prefs.getBoolean("weather_ok", false);
            weatherTemp = prefs.getInt("weather_temp", 0);
            weatherCond = prefs.getString("weather_cond", "");
            weatherCity = prefs.getString("weather_city", "");
            weatherSunset = prefs.getString("weather_sunset", "--:--");
        } catch (Throwable ignored) {
        }
        horoscopeSign = "scorpio";
        try {
            String hj = prefs.getString("horoscope_json", "");
            if (hj.length() > 2) {
                JSONObject saved = new JSONObject(hj);
                if ("scorpio".equals(saved.optString("sign", ""))) horoscopeData = saved;
            }
        } catch (Exception ignored) {
            horoscopeData = null;
        }
        try {
            String t = prefs.getString("todos_json", "[]");
            todos = new JSONArray(t);
        } catch (Exception ignored) {
            todos = new JSONArray();
        }
        try {
            String w = prefs.getString("wallpapers_json", "[]");
            wallpapers = new JSONArray(w);
        } catch (Exception ignored) {
            wallpapers = new JSONArray();
        }
        wallpapers = mergeBundledCatalog(wallpapers);
    }

    private JSONArray mergeBundledCatalog(JSONArray extra) {
        JSONArray out = new JSONArray();
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        try {
            byte[] cb = cache.readAssetRelBytes("wallpapers/catalog.json");
            if (cb != null) {
                JSONArray bundled = new JSONArray(new String(cb, "UTF-8"));
                for (int i = 0; i < bundled.length(); i++) {
                    JSONObject o = bundled.optJSONObject(i);
                    if (o != null && o.has("url")) {
                        seen.add(o.optString("url"));
                        out.put(o);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (extra != null) {
            for (int i = 0; i < extra.length(); i++) {
                JSONObject o = extra.optJSONObject(i);
                if (o != null && o.has("url")) {
                    String u = o.optString("url");
                    if (!seen.contains(u)) {
                        seen.add(u);
                        out.put(o);
                    }
                }
            }
        }
        return out;
    }

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyConn() {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onConnectionChanged();
            }
        });
    }

    private void notifyState(final String what) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onStateUpdated(what);
            }
        });
    }

    private void toast(final String msg) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onToast(msg);
            }
        });
    }

    public void start() {
        if (running) return;
        running = true;
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runConnectionLoop();
            }
        }, "PhoneBox-Sync");
        workerThread.start();
    }

    public void stop() {
        running = false;
        closeSocket();
        if (workerThread != null) {
            workerThread.interrupt();
        }
    }

    public void reconnectNow() {
        closeSocket();
    }

    private void closeSocket() {
        Socket s = activeSocket;
        activeSocket = null;
        activeOut = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
        ServerSocket ss = usbListenSocket;
        usbListenSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        for (FetchWaiter fw : pendingFetches.values()) {
            synchronized (fw) {
                fw.done = true;
                fw.notifyAll();
            }
        }
        pendingFetches.clear();
    }

    public boolean isPaired() {
        return pairingKey != null && pairingKey.length() == 64;
    }

    public boolean isConnected() {
        return connected;
    }

    public String getEffectiveHost() {
        return "usb".equals(connModePref) ? "127.0.0.1" : serverIp;
    }

    public String getTransportMode() { return transportMode; }
    public String getConnModePref() { return connModePref; }
    public String getPerfMode() { return perfMode; }
    public String getServerIp() { return serverIp; }
    public int getHttpPort() { return httpPort; }
    public int getStreamPort() { return streamPort; }
    public String getPcHostname() { return pcHostname; }
    public long getLastSuccessMs() { return lastSuccessMs; }
    public long getBytesRx() { return bytesRx; }
    public long getMsgCount() { return msgCount; }
    public long getReconnectCount() { return reconnectCount; }
    public boolean isDesktopRendererActive() { return desktopRendererActive; }
    public String getPairingKey() { return pairingKey; }

    public SharedPreferences getPrefs() { return prefs; }

    public void setScreenAndPerf(String screen, String perf) {
        if (screen != null) currentScreen = screen;
        if (perf != null) {
            perfMode = perf;
            prefs.edit().putString("perf_mode", perf).apply();
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "status");
            obj.put("screen", currentScreen);
            obj.put("mode", perfMode);
            sendTcpLine(obj);
        } catch (Exception ignored) {
        }
    }

    public static String sanitizeHost(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("http://")) s = s.substring(7);
        else if (s.startsWith("https://")) s = s.substring(8);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int colon = s.lastIndexOf(':');
        if (colon > 0) {
            String maybePort = s.substring(colon + 1);
            if (maybePort.matches("\\d{1,5}")) s = s.substring(0, colon);
        }
        return s.trim();
    }

    public void setConnConfig(String mode, String ip, int port, int sPort) {
        this.connModePref = mode;
        String cleanIp = sanitizeHost(ip);
        if (cleanIp.length() > 0) {
            this.serverIp = cleanIp;
            prefs.edit().putString("server_ip", this.serverIp).apply();
        }
        if (port > 0) {
            this.httpPort = port;
            prefs.edit().putInt("http_port", port).apply();
        }
        if (sPort > 0) {
            this.streamPort = sPort;
            prefs.edit().putInt("stream_port", sPort).apply();
        }
        prefs.edit().putString("conn_mode", mode).apply();
        reconnectNow();
    }

    public double getExtrapolatedMediaPos() {
        if (!mediaAvailable) return 0;
        if (!"Playing".equals(mediaStatus) || mediaSampleLocalMs <= 0) return mediaPosition;
        double p = mediaPosition + (System.currentTimeMillis() - mediaSampleLocalMs) / 1000.0;
        if (mediaDuration > 0 && p > mediaDuration) p = mediaDuration;
        return Math.max(0, p);
    }

    public String getMediaSourceBucket() {
        String s = (mediaSource != null ? mediaSource : "").toLowerCase(java.util.Locale.US);
        if (s.contains("apple")) return "applemusic";
        if (s.contains("spotify")) return "spotify";
        if (s.contains("chrome") || s.contains("edge") || s.contains("firefox") || s.contains("brave")
            || s.contains("opera") || s.contains("arc") || s.contains("youtube")) return "browser";
        return "other";
    }

    public String getMediaSourceShortLabel() {
        String b = getMediaSourceBucket();
        if ("applemusic".equals(b)) return "AM ";
        if ("browser".equals(b)) return "YT ";
        if ("spotify".equals(b)) return "SP ";
        return "";
    }

    public float getLyricOffset() {
        String b = getMediaSourceBucket();
        String key = "lyric_offset_" + b;
        if (prefs.contains(key)) return prefs.getFloat(key, "applemusic".equals(b) ? 2.75f : 0f);
        if ("applemusic".equals(b) && prefs.contains("lyric_offset")) return prefs.getFloat("lyric_offset", 2.75f);
        return "applemusic".equals(b) ? 2.75f : 0f;
    }

    public void setLyricOffset(float val) {
        float clamped = Math.max(-5f, Math.min(6f, val));
        String b = getMediaSourceBucket();
        prefs.edit().putFloat("lyric_offset_" + b, clamped).apply();
    }

    public interface DiscoverCallback {
        void onFound(List<DiscoveredHost> hosts);
    }

    private static String intToIpv4(int ip) {
        return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
    }

    public void discoverHosts(final DiscoverCallback cb) {
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                final List<DiscoveredHost> found = new ArrayList<DiscoveredHost>();
                WifiManager.MulticastLock mLock = null;
                DatagramSocket ds = null;
                String subnetPrefix = "";
                String selfIp = "";
                String gatewayIp = "";
                String bcastIp = "";
                try {
                    WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        try {
                            DhcpInfo dhcp = wm.getDhcpInfo();
                            if (dhcp != null && dhcp.ipAddress != 0) {
                                selfIp = intToIpv4(dhcp.ipAddress);
                                int mask = dhcp.netmask != 0 ? dhcp.netmask : 0x00FFFFFF;
                                bcastIp = intToIpv4((dhcp.ipAddress & mask) | ~mask);
                                subnetPrefix = (dhcp.ipAddress & 0xFF) + "." + ((dhcp.ipAddress >> 8) & 0xFF) + "." + ((dhcp.ipAddress >> 16) & 0xFF) + ".";
                                if (dhcp.gateway != 0) gatewayIp = intToIpv4(dhcp.gateway);
                            }
                        } catch (Throwable ignored) {}
                        mLock = wm.createMulticastLock("phonebox-disc");
                        mLock.setReferenceCounted(false);
                        mLock.acquire();
                    }
                    ds = new DatagramSocket();
                    ds.setBroadcast(true);
                    ds.setSoTimeout(1300);
                    byte[] req = "PHONEBOX_DISCOVER".getBytes("UTF-8");
                    ds.send(new DatagramPacket(req, req.length, InetAddress.getByName("255.255.255.255"), 8781));
                    if (bcastIp.length() > 0 && !"255.255.255.255".equals(bcastIp)) {
                        try { ds.send(new DatagramPacket(req, req.length, InetAddress.getByName(bcastIp), 8781)); } catch (Exception ignored) {}
                    }
                    if (gatewayIp.length() > 0) {
                        try { ds.send(new DatagramPacket(req, req.length, InetAddress.getByName(gatewayIp), 8781)); } catch (Exception ignored) {}
                    }
                    try { ds.send(new DatagramPacket(req, req.length, InetAddress.getByName("192.168.137.1"), 8781)); } catch (Exception ignored) {}
                    try { ds.send(new DatagramPacket(req, req.length, InetAddress.getByName("127.0.0.1"), 8781)); } catch (Exception ignored) {}
                    long deadline = System.currentTimeMillis() + 1400;
                    byte[] buf = new byte[2048];
                    while (System.currentTimeMillis() < deadline) {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        try {
                            ds.receive(pkt);
                            String body = new String(pkt.getData(), 0, pkt.getLength(), "UTF-8");
                            JSONObject j = new JSONObject(body);
                            if ("phonebox-lite".equals(j.optString("app"))) {
                                String ip = pkt.getAddress().getHostAddress();
                                boolean dup = false;
                                for (DiscoveredHost h : found) { if (h.ip.equals(ip)) dup = true; }
                                if (!dup) {
                                    found.add(new DiscoveredHost(j.optString("host", ip), ip, j.optInt("port", 8780), j.optInt("streamPort", 8781)));
                                }
                            }
                        } catch (Exception timeoutOrBad) {
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (ds != null) {
                        try { ds.close(); } catch (Throwable ignored) {}
                    }
                    if (mLock != null) {
                        try {
                            if (mLock.isHeld()) mLock.release();
                        } catch (Throwable ignored) {}
                    }
                }

                // Fallback HTTP /api/app/version LAN sweep when router drops UDP broadcasts
                if (found.isEmpty() && subnetPrefix.length() > 0) {
                    LinkedHashSet<String> candidates = new LinkedHashSet<String>();
                    if (serverIp.length() > 0 && serverIp.startsWith(subnetPrefix)) candidates.add(serverIp);
                    if (gatewayIp.length() > 0) candidates.add(gatewayIp);
                    for (int hostNum = 1; hostNum <= 254; hostNum++) {
                        String cand = subnetPrefix + hostNum;
                        if (!cand.equals(selfIp)) candidates.add(cand);
                    }
                    final ExecutorService pool = Executors.newFixedThreadPool(8);
                    final CountDownLatch hitLatch = new CountDownLatch(1);
                    final List<String> candList = new ArrayList<String>(candidates);
                    final CountDownLatch doneLatch = new CountDownLatch(candList.size());
                    for (final String ip : candList) {
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                HttpURLConnection c = null;
                                try {
                                    if (!found.isEmpty()) return;
                                    c = (HttpURLConnection) new URL("http://" + ip + ":" + httpPort + "/api/app/version").openConnection();
                                    c.setConnectTimeout(420);
                                    c.setReadTimeout(450);
                                    if (c.getResponseCode() == 200) {
                                        InputStream is = c.getInputStream();
                                        ByteArrayOutputStream bos = new ByteArrayOutputStream(256);
                                        byte[] buf = new byte[256];
                                        int n = is.read(buf);
                                        is.close();
                                        if (n > 0) {
                                            JSONObject j = new JSONObject(new String(buf, 0, n, "UTF-8"));
                                            if (j.has("versionCode") && j.has("apkUrl")) {
                                                synchronized (found) {
                                                    if (found.isEmpty()) {
                                                        found.add(new DiscoveredHost(ip, ip, httpPort, streamPort));
                                                    }
                                                }
                                                hitLatch.countDown();
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) {
                                } finally {
                                    if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
                                    doneLatch.countDown();
                                }
                            }
                        });
                    }
                    try {
                        hitLatch.await(1900L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                    } finally {
                        try { pool.shutdownNow(); } catch (Throwable ignored) {}
                    }
                }

                main.post(new Runnable() {
                    @Override
                    public void run() { cb.onFound(found); }
                });
            }
        });
    }

    public void pairWithCode(final String rawTargetIp, final int port, final String code) {
        final String targetIp = sanitizeHost(rawTargetIp);
        if (targetIp.length() == 0) {
            notifyPairing(false, "Enter your Windows PC's Wi-Fi IP address first.");
            return;
        }
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                if ("usb".equals(connModePref) || "127.0.0.1".equals(targetIp)) {
                    connModePref = "usb";
                    prefs.edit().putString("conn_mode", "usb").apply();
                    pendingUsbPin = code;
                    reconnectNow();
                    // Wait briefly for USB socket accept & pairing or try HTTP if adb reverse exists
                    long end = System.currentTimeMillis() + 3000;
                    while (System.currentTimeMillis() < end && !isPaired()) {
                        sleepQuiet(150);
                    }
                    if (isPaired()) return;
                }
                try {
                    JSONObject body = new JSONObject();
                    body.put("code", code);
                    String res = httpRequest("http://" + targetIp + ":" + port + "/api/pair", "POST", body.toString(), null);
                    JSONObject j = new JSONObject(res);
                    String k = j.optString("key", "");
                    if (k.length() == 64) {
                        pairingKey = k;
                        if (!"127.0.0.1".equals(targetIp)) {
                            serverIp = targetIp;
                            prefs.edit().putString("server_ip", targetIp).apply();
                        }
                        httpPort = port;
                        streamPort = port + 1;
                        prefs.edit().putString("pairing_key", k).putInt("http_port", port).putInt("stream_port", streamPort).apply();
                        notifyPairing(true, "Connected to " + targetIp);
                        // Stop desktop Chromium renderer cleanly right after pairing in Native Mode
                        notifyNativeModeOnServer();
                        reconnectNow();
                    } else {
                        notifyPairing(false, j.optString("error", "Invalid pairing code"));
                    }
                } catch (Exception e) {
                    notifyPairing(false, "Cannot reach " + targetIp + ":" + port + " — check same Wi-Fi & Firewall (" + e.getMessage() + ")");
                }
            }
        });
    }

    private void notifyPairing(final boolean ok, final String msg) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onPairingResult(ok, msg);
            }
        });
    }

    private void notifyNativeModeOnServer() {
        try {
            String host = getEffectiveHost();
            if (host.length() == 0 || !isPaired()) return;
            httpRequest("http://" + host + ":" + httpPort + "/screen/mode", "POST", "{\"mode\":\"native\"}", pairingKey);
        } catch (Exception ignored) {
        }
    }

    private void runConnectionLoop() {
        int backoffMs = 1000;
        while (running) {
            boolean usbMode = "usb".equals(connModePref);
            String host = getEffectiveHost();
            if (!usbMode && (host == null || host.length() == 0 || !isPaired())) {
                setOffline();
                sleepQuiet(1500);
                continue;
            }
            if (usbMode && !isPaired() && (pendingUsbPin == null || pendingUsbPin.length() != 6)) {
                setOffline();
                sleepQuiet(1200);
                continue;
            }

            boolean tcpOk = false;
            try {
                Socket sock;
                if (usbMode) {
                    // Android 4.2.2 supports `adb forward tcp:8783 tcp:8783` (PC -> Tablet)
                    ServerSocket ss = new ServerSocket(8783);
                    ss.setReuseAddress(true);
                    ss.setSoTimeout(10000);
                    usbListenSocket = ss;
                    sock = ss.accept();
                    try { ss.close(); } catch (Exception ignored) {}
                    usbListenSocket = null;
                    sock.setSoTimeout(25000);
                    sock.setTcpNoDelay(true);
                } else {
                    sock = new Socket();
                    sock.connect(new InetSocketAddress(host, streamPort), 3500);
                    sock.setSoTimeout(25000);
                    sock.setTcpNoDelay(true);
                }
                activeSocket = sock;
                activeOut = sock.getOutputStream();

                JSONObject auth = new JSONObject();
                if (!isPaired() && pendingUsbPin != null) {
                    auth.put("action", "pair");
                    auth.put("code", pendingUsbPin);
                } else {
                    auth.put("key", pairingKey);
                }
                auth.put("client", "android-native");
                auth.put("screen", currentScreen);
                auth.put("mode", perfMode);
                sendTcpLine(auth);

                BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"), 16384);
                String line;
                boolean sawHello = false;
                while (running && (line = br.readLine()) != null) {
                    bytesRx += line.length() + 1;
                    msgCount++;
                    lastSuccessMs = System.currentTimeMillis();
                    if (!sawHello) {
                        sawHello = true;
                        tcpOk = true;
                        backoffMs = 1000;
                        connected = true;
                        transportMode = usbMode ? "USB ADB TCP" : "Wi-Fi TCP Push";
                        notifyConn();
                    }
                    handleStreamMessage(line);
                }
            } catch (Throwable ignored) {
            } finally {
                closeSocket();
            }

            if (!running) break;

            // HTTP fallback poll if TCP socket could not stay open on Wi-Fi
            if (!tcpOk && !usbMode) {
                if (tryHttpFallbackPoll(host)) {
                    backoffMs = 1500;
                    sleepQuiet("music".equals(currentScreen) ? 650 : 2000);
                    continue;
                }
            }
            if (connected) {
                reconnectCount++;
                setOffline();
            }
            sleepQuiet(backoffMs);
            backoffMs = Math.min(8000, backoffMs * 2);
        }
    }

    private void setOffline() {
        connected = false;
        transportMode = "Offline";
        notifyConn();
    }

    private boolean tryHttpFallbackPoll(String host) {
        try {
            String raw = httpRequest("http://" + host + ":" + httpPort + "/api/lite", "GET", null, pairingKey);
            bytesRx += raw.length();
            msgCount++;
            lastSuccessMs = System.currentTimeMillis();
            JSONObject j = new JSONObject(raw);
            boolean wasConnected = connected;
            connected = true;
            transportMode = "usb".equals(connModePref) ? "USB HTTP Fallback" : "Wi-Fi HTTP Fallback";
            notifyConn();
            applyTopLevelPayload(j, false);
            if (!wasConnected) flushPendingOfflineChanges();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void handleStreamMessage(String line) {
        try {
            JSONObject msg = new JSONObject(line);
            String type = msg.optString("type", "");
            if ("paired".equals(type)) {
                String k = msg.optString("key", "");
                if (k.length() == 64) {
                    pairingKey = k;
                    pendingUsbPin = null;
                    prefs.edit().putString("pairing_key", k).apply();
                    notifyPairing(true, "Paired over USB ADB");
                }
            } else if ("error".equals(type) && !isPaired()) {
                pendingUsbPin = null;
                notifyPairing(false, msg.optString("error", "Pairing failed"));
            } else if ("hello".equals(type)) {
                applyTopLevelPayload(msg, true);
                flushPendingOfflineChanges();
            } else if ("stats".equals(type)) {
                JSONObject st = msg.optJSONObject("stats");
                if (st != null) { applyStats(st); notifyState("stats"); }
            } else if ("media".equals(type)) {
                JSONObject m = msg.optJSONObject("media");
                if (m != null) { applyMedia(m); notifyState("media"); }
            } else if ("focus".equals(type)) {
                if (!prefs.getBoolean("focus_pending", false)) {
                    JSONObject f = msg.optJSONObject("focus");
                    if (f != null) { applyFocus(f); notifyState("focus"); }
                }
            } else if ("note".equals(type)) {
                if (!prefs.getBoolean("note_pending", false)) {
                    noteText = msg.optString("text", "");
                    prefs.edit().putString("note_text", noteText).apply();
                    notifyState("note");
                }
            } else if ("horoscope".equals(type)) {
                JSONObject h = msg.optJSONObject("horoscope");
                if (h != null) { applyHoroscope(h); notifyState("horoscope"); }
            } else if ("hb".equals(type)) {
                notifyState("hb");
            } else if ("fetch_resp".equals(type)) {
                int id = msg.optInt("id", -1);
                FetchWaiter fw = pendingFetches.remove(id);
                if (fw != null) {
                    synchronized (fw) {
                        fw.resp = msg;
                        fw.done = true;
                        fw.notifyAll();
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private JSONObject fetchViaTcp(String path) {
        if (activeOut == null) return null;
        int id = msgSeq++;
        FetchWaiter fw = new FetchWaiter();
        pendingFetches.put(id, fw);
        try {
            JSONObject req = new JSONObject();
            req.put("type", "fetch");
            req.put("id", id);
            req.put("path", path);
            if (!sendTcpLine(req)) {
                pendingFetches.remove(id);
                return null;
            }
            synchronized (fw) {
                if (!fw.done) fw.wait(6500);
                return fw.resp;
            }
        } catch (Exception e) {
            pendingFetches.remove(id);
            return null;
        }
    }

    private void applyTopLevelPayload(JSONObject j, boolean isHello) {
        if (j.has("host")) {
            pcHostname = j.optString("host", pcHostname);
            prefs.edit().putString("pc_host", pcHostname).apply();
        }
        if (j.has("desktopRendererActive")) {
            desktopRendererActive = j.optBoolean("desktopRendererActive", false);
        }
        if (isHello) {
            JSONObject st = j.optJSONObject("stats");
            if (st != null) applyStats(st);
        } else {
            applyStats(j);
        }
        JSONObject m = j.optJSONObject("media");
        if (m != null) applyMedia(m);
        JSONObject w = j.optJSONObject("weather");
        if (w != null) applyWeather(w);
        JSONObject horo = j.optJSONObject("horoscope");
        if (horo != null) applyHoroscope(horo);
        JSONObject f = j.optJSONObject("focus");
        if (f != null && !prefs.getBoolean("focus_pending", false)) applyFocus(f);
        if (j.has("note") && !prefs.getBoolean("note_pending", false)) {
            noteText = j.optString("note", "");
            prefs.edit().putString("note_text", noteText).apply();
        }
        JSONObject prod = j.optJSONObject("productivity");
        if (prod != null && prod.has("todos") && !prefs.getBoolean("todos_pending", false)) {
            todos = prod.optJSONArray("todos");
            if (todos != null) prefs.edit().putString("todos_json", todos.toString()).apply();
        }
        if (j.has("album") && j.optJSONArray("album") != null) {
            album = j.optJSONArray("album");
        }
        notifyState("all");
    }

    private void applyStats(JSONObject st) {
        lastStatPushMs = System.currentTimeMillis();
        if (st.has("cpu") && !st.isNull("cpu")) cpu = st.optDouble("cpu", -1);
        JSONObject mem = st.optJSONObject("memory");
        if (mem != null) {
            ramPct = mem.optInt("percent", -1);
            ramUsedGb = mem.optDouble("used", 0) / 1073741824.0;
            ramTotalGb = mem.optDouble("total", 0) / 1073741824.0;
        }
        JSONObject dsk = st.optJSONObject("disk");
        if (dsk != null) {
            diskFreeGb = Math.round(dsk.optDouble("free", 0) / 1073741824.0);
            diskName = dsk.optString("name", "C:");
        }
        JSONObject net = st.optJSONObject("network");
        if (net != null) {
            netDownBps = net.isNull("down") ? -1 : net.optLong("down", -1);
            netUpBps = net.isNull("up") ? -1 : net.optLong("up", -1);
        }
        JSONObject bat = st.optJSONObject("battery");
        if (bat != null) {
            batteryPct = bat.optInt("percent", -1);
            batteryCharging = bat.optBoolean("charging", false);
        } else {
            batteryPct = -1;
        }
    }

    private void applyWeather(JSONObject w) {
        weatherAvailable = w.optBoolean("available", false);
        if (weatherAvailable) {
            weatherTemp = w.optInt("temp", 0);
            weatherCond = w.optString("condition", "Clear");
            weatherCity = w.optString("city", "");
            weatherHigh = w.optInt("high", weatherTemp);
            weatherLow = w.optInt("low", weatherTemp);
            weatherHumidity = w.optInt("humidity", 0);
            weatherWind = w.optInt("wind", 0);
            weatherSunset = w.optString("sunset", "--:--");
            prefs.edit()
                .putBoolean("weather_ok", true)
                .putInt("weather_temp", weatherTemp)
                .putString("weather_cond", weatherCond)
                .putString("weather_city", weatherCity)
                .putString("weather_sunset", weatherSunset)
                .apply();
        }
    }

    private void applyMedia(JSONObject m) {
        mediaAvailable = m.optBoolean("available", false);
        mediaTitle = m.optString("title", "Nothing playing");
        mediaArtist = m.optString("artist", "");
        mediaAlbum = m.optString("album", "");
        mediaStatus = m.optString("status", "Stopped");
        mediaSource = m.optString("source", "");
        mediaPosition = m.optDouble("position", 0);
        mediaDuration = m.optDouble("duration", 0);
        mediaSampleLocalMs = System.currentTimeMillis();
        mediaArtId = m.optString("artId", "");
        if (m.has("volume") && !m.isNull("volume")) pcVolume = m.optInt("volume", -1);
        pcMuted = m.optBoolean("muted", false);
        canSeek = m.optBoolean("canSeek", false);
        canNext = m.optBoolean("canNext", false);
        canPrev = m.optBoolean("canPrevious", false);
        canToggle = m.optBoolean("canToggle", false);
        canShuffle = m.optBoolean("canShuffle", false);
        shuffleOn = m.optBoolean("shuffle", false);
        canRepeat = m.optBoolean("canRepeat", false);
        repeatMode = m.optString("repeat", "None");
    }

    private void applyFocus(JSONObject f) {
        long upd = f.optLong("updated", 0L);
        if (upd >= focusUpdatedMs) {
            focusDuration = f.optLong("duration", 1500);
            focusLeft = f.optLong("left", 1500);
            focusEndMs = f.optLong("end", 0L);
            focusUpdatedMs = upd;
            prefs.edit()
                .putLong("focus_dur", focusDuration)
                .putLong("focus_left", focusLeft)
                .putLong("focus_end", focusEndMs)
                .putLong("focus_updated", focusUpdatedMs)
                .apply();
        }
    }

    public boolean sendTcpLine(JSONObject obj) {
        OutputStream out = activeOut;
        if (out == null) return false;
        try {
            byte[] b = (obj.toString() + "\n").getBytes("UTF-8");
            synchronized (writeLock) {
                out.write(b);
                out.flush();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void sendControl(final JSONObject data) {
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject pkt = new JSONObject();
                    pkt.put("type", "control");
                    pkt.put("id", msgSeq++);
                    pkt.put("data", data);
                    if (sendTcpLine(pkt)) return;
                    String host = getEffectiveHost();
                    if (host.length() > 0 && isPaired()) {
                        httpRequest("http://" + host + ":" + httpPort + "/api/control", "POST", data.toString(), pairingKey);
                    }
                } catch (Exception e) {
                    toast("Control failed: desktop unreachable");
                }
            }
        });
    }

    private void flushPendingOfflineChanges() {
        final boolean needFocus = prefs.getBoolean("focus_pending", false);
        final boolean needNote = prefs.getBoolean("note_pending", false);
        final boolean needTodos = prefs.getBoolean("todos_pending", false);
        if (!needFocus && !needNote && !needTodos) return;
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                String host = getEffectiveHost();
                if (needFocus) {
                    try {
                        JSONObject d = new JSONObject();
                        d.put("duration", focusDuration);
                        d.put("left", focusLeft);
                        d.put("end", focusEndMs);
                        d.put("updated", focusUpdatedMs);
                        JSONObject pkt = new JSONObject();
                        pkt.put("type", "focus");
                        pkt.put("data", d);
                        if (sendTcpLine(pkt)) {
                            prefs.edit().putBoolean("focus_pending", false).apply();
                        } else if (!"usb".equals(connModePref) && host.length() > 0 && isPaired()) {
                            httpRequest("http://" + host + ":" + httpPort + "/api/focus", "POST", d.toString(), pairingKey);
                            prefs.edit().putBoolean("focus_pending", false).apply();
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (needNote) {
                    try {
                        JSONObject pkt = new JSONObject();
                        pkt.put("type", "notes");
                        pkt.put("text", noteText);
                        if (sendTcpLine(pkt)) {
                            prefs.edit().putBoolean("note_pending", false).apply();
                        } else if (!"usb".equals(connModePref) && host.length() > 0 && isPaired()) {
                            JSONObject d = new JSONObject();
                            d.put("text", noteText);
                            httpRequest("http://" + host + ":" + httpPort + "/api/notes", "POST", d.toString(), pairingKey);
                            prefs.edit().putBoolean("note_pending", false).apply();
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (needTodos) {
                    try {
                        JSONObject d = new JSONObject();
                        d.put("todos", todos);
                        d.put("reminders", new JSONArray());
                        JSONObject pkt = new JSONObject();
                        pkt.put("type", "productivity");
                        pkt.put("id", msgSeq++);
                        pkt.put("data", d);
                        if (sendTcpLine(pkt)) {
                            prefs.edit().putBoolean("todos_pending", false).apply();
                        } else if (!"usb".equals(connModePref) && host.length() > 0 && isPaired()) {
                            httpRequest("http://" + host + ":" + httpPort + "/api/productivity", "POST", d.toString(), pairingKey);
                            prefs.edit().putBoolean("todos_pending", false).apply();
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    public void saveFocusRemote(long dur, long left, long endMs) {
        focusDuration = dur;
        focusLeft = left;
        focusEndMs = endMs;
        focusUpdatedMs = System.currentTimeMillis();
        prefs.edit()
            .putLong("focus_dur", dur).putLong("focus_left", left)
            .putLong("focus_end", endMs).putLong("focus_updated", focusUpdatedMs)
            .putBoolean("focus_pending", true).apply();
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject d = new JSONObject();
                    d.put("duration", focusDuration);
                    d.put("left", focusLeft);
                    d.put("end", focusEndMs);
                    d.put("updated", focusUpdatedMs);
                    JSONObject pkt = new JSONObject();
                    pkt.put("type", "focus");
                    pkt.put("data", d);
                    if (sendTcpLine(pkt)) {
                        prefs.edit().putBoolean("focus_pending", false).apply();
                        return;
                    }
                    if (!"usb".equals(connModePref) && getEffectiveHost().length() > 0 && isPaired()) {
                        httpRequest("http://" + getEffectiveHost() + ":" + httpPort + "/api/focus", "POST", d.toString(), pairingKey);
                        prefs.edit().putBoolean("focus_pending", false).apply();
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    public void saveNoteRemote(final String text) {
        noteText = text;
        prefs.edit().putString("note_text", text).putBoolean("note_pending", true).apply();
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject pkt = new JSONObject();
                    pkt.put("type", "notes");
                    pkt.put("text", text);
                    if (sendTcpLine(pkt)) {
                        prefs.edit().putBoolean("note_pending", false).apply();
                        return;
                    }
                    if (!"usb".equals(connModePref) && getEffectiveHost().length() > 0 && isPaired()) {
                        JSONObject d = new JSONObject();
                        d.put("text", text);
                        httpRequest("http://" + getEffectiveHost() + ":" + httpPort + "/api/notes", "POST", d.toString(), pairingKey);
                        prefs.edit().putBoolean("note_pending", false).apply();
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    public void saveProductivityRemote(final JSONArray nextTodos) {
        todos = nextTodos;
        prefs.edit().putString("todos_json", nextTodos.toString()).putBoolean("todos_pending", true).apply();
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject d = new JSONObject();
                    d.put("todos", nextTodos);
                    d.put("reminders", new JSONArray());
                    JSONObject pkt = new JSONObject();
                    pkt.put("type", "productivity");
                    pkt.put("id", msgSeq++);
                    pkt.put("data", d);
                    if (sendTcpLine(pkt)) {
                        prefs.edit().putBoolean("todos_pending", false).apply();
                        return;
                    }
                    if (!"usb".equals(connModePref) && getEffectiveHost().length() > 0 && isPaired()) {
                        httpRequest("http://" + getEffectiveHost() + ":" + httpPort + "/api/productivity", "POST", d.toString(), pairingKey);
                        prefs.edit().putBoolean("todos_pending", false).apply();
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    private JSONObject fetchJsonSmart(String path) throws Exception {
        if ("usb".equals(connModePref)) {
            JSONObject resp = fetchViaTcp(path);
            if (resp != null && resp.optBoolean("ok", false)) return resp.optJSONObject("json");
            throw new Exception("USB fetch failed");
        }
        String host = getEffectiveHost();
        if (host.length() > 0 && isPaired()) {
            try {
                String raw = httpRequest("http://" + host + ":" + httpPort + path, "GET", null, pairingKey);
                bytesRx += raw.length();
                return new JSONObject(raw);
            } catch (Exception httpErr) {
                JSONObject resp = fetchViaTcp(path);
                if (resp != null && resp.optBoolean("ok", false)) return resp.optJSONObject("json");
                throw httpErr;
            }
        }
        return null;
    }

    public interface DataCallback<T> { void onResult(T result); }

    public void loadLyricsForTrack(final String title, final String artist, final DataCallback<JSONObject> cb) {
        loadLyricsForTrack(title, artist, false, cb);
    }

    public void loadLyricsForTrack(final String title, final String artist, final boolean forceRefresh, final DataCallback<JSONObject> cb) {
        final String trackKey = title + "|" + artist;
        if (!forceRefresh) {
            final String cached = cache.readCachedLyrics(trackKey);
            if (cached != null) {
                try {
                    final JSONObject j = new JSONObject(cached);
                    main.post(new Runnable() { @Override public void run() { cb.onResult(j); } });
                    return;
                } catch (Exception ignored) {}
            }
        }
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject res = new JSONObject();
                try {
                    JSONObject fetched = fetchJsonSmart("/api/lyrics");
                    if (fetched != null) {
                        res = fetched;
                        if (res.optBoolean("available", false)) {
                            cache.writeCachedLyrics(trackKey, res.toString());
                        }
                    }
                } catch (Exception ignored) {
                }
                final JSONObject out = res;
                main.post(new Runnable() { @Override public void run() { cb.onResult(out); } });
            }
        });
    }

    public void fetchWallpapersList(final DataCallback<JSONArray> cb) {
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                if (getEffectiveHost().length() > 0 && isPaired()) {
                    try {
                        JSONObject j = fetchJsonSmart("/api/wallpapers");
                        if (j != null) {
                            JSONArray items = j.optJSONArray("items");
                            if (items != null) {
                                wallpapers = mergeBundledCatalog(items);
                                prefs.edit().putString("wallpapers_json", wallpapers.toString()).apply();
                            }
                            if (j.optJSONArray("album") != null) {
                                album = j.optJSONArray("album");
                            }
                        }
                    } catch (Exception ignored) {
                    }
                } else {
                    wallpapers = mergeBundledCatalog(wallpapers);
                }
                final JSONArray out = wallpapers;
                main.post(new Runnable() { @Override public void run() { cb.onResult(out); } });
            }
        });
    }

    public void syncAllPhotosToTablet(final DataCallback<String> cb) {
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                int saved = 0;
                try {
                    fetchJsonSmartAndSync("/photo/background");
                    byte[] bg = downloadBinaryCached("/photo/background");
                    if (bg != null) { cache.writeSavedPhotoBytes("/photo/background", bg); saved++; }
                } catch (Exception ignored) {}
                try {
                    byte[] fg = downloadBinaryCached("/photo/foreground");
                    if (fg != null) { cache.writeSavedPhotoBytes("/photo/foreground", fg); saved++; }
                } catch (Exception ignored) {}
                JSONArray alb = album;
                if (alb != null) {
                    for (int i = 0; i < alb.length(); i++) {
                        String u = alb.optString(i, "");
                        if (u.length() > 0) {
                            byte[] b = downloadBinaryCached(u);
                            if (b != null) { cache.writeSavedPhotoBytes(u, b); saved++; }
                        }
                    }
                }
                JSONArray wps = wallpapers;
                if (wps != null) {
                    for (int i = 0; i < wps.length(); i++) {
                        JSONObject o = wps.optJSONObject(i);
                        if (o != null) {
                            String u = o.optString("url", "");
                            if (u.length() > 0 && cache.readBundledAssetBytes(u) == null && cache.readSavedPhotoBytes(u) == null) {
                                byte[] b = downloadBinaryCached(u);
                                if (b != null) { cache.writeSavedPhotoBytes(u, b); saved++; }
                            }
                        }
                    }
                }
                final String msg = "All photos ready on tablet (" + saved + " newly synced, " + cache.getSavedPhotoCount() + " personal saved)";
                main.post(new Runnable() { @Override public void run() { cb.onResult(msg); } });
            }
        });
    }

    private void fetchJsonSmartAndSync(String ignored) {}

    public void migrateFromCompanion(final DataCallback<Boolean> cb) {
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    JSONObject j = fetchJsonSmart("/api/migrate/export");
                    if (j != null) {
                        SharedPreferences.Editor ed = prefs.edit();
                        JSONObject st = j.optJSONObject("settings");
                        if (st != null) {
                            ed.putString("theme", st.optString("theme", ""));
                            ed.putString("home_layout", st.optString("layout", "desk"));
                            JSONObject clk = st.optJSONObject("clock");
                            if (clk != null) {
                                ed.putString("clock_face", clk.optString("face", "orange"));
                                ed.putBoolean("time_24h", "24".equals(clk.optString("format", "12")));
                            }
                            JSONObject mus = st.optJSONObject("music");
                            if (mus != null) {
                                ed.putFloat("lyric_offset", (float) mus.optDouble("lyricOffset", 2.75));
                            }
                        }
                        if (j.has("note")) {
                            noteText = j.optString("note", "");
                            ed.putString("note_text", noteText);
                        }
                        JSONObject f = j.optJSONObject("focus");
                        if (f != null) applyFocus(f);
                        JSONObject prod = j.optJSONObject("productivity");
                        if (prod != null && prod.optJSONArray("todos") != null) {
                            todos = prod.optJSONArray("todos");
                            ed.putString("todos_json", todos.toString());
                        }
                        if (j.optJSONArray("wallpapers") != null) {
                            wallpapers = j.optJSONArray("wallpapers");
                            ed.putString("wallpapers_json", wallpapers.toString());
                        }
                        ed.putBoolean("migrated_v2", true).apply();
                        ok = true;
                        notifyState("all");
                    }
                } catch (Exception ignored) {
                }
                final boolean res = ok;
                main.post(new Runnable() { @Override public void run() { cb.onResult(res); } });
            }
        });
    }

    public byte[] downloadBinaryCached(String pathUrl) {
        byte[] perm = cache.readSavedPhotoBytes(pathUrl);
        if (perm != null) return perm;
        byte[] bundled = cache.readBundledAssetBytes(pathUrl);
        if (bundled != null) return bundled;
        byte[] cached = cache.readDiskBytes(pathUrl);
        if (cached != null) return cached;
        if (!"usb".equals(connModePref)) {
            String host = getEffectiveHost();
            if (host.length() > 0) {
                try {
                    URL u = new URL("http://" + host + ":" + httpPort + pathUrl);
                    HttpURLConnection c = (HttpURLConnection) u.openConnection();
                    c.setConnectTimeout(4500);
                    c.setReadTimeout(8000);
                    if (isPaired()) c.setRequestProperty("X-PhoneBox-Key", pairingKey);
                    if (c.getResponseCode() == 200) {
                        InputStream is = c.getInputStream();
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                        is.close();
                        byte[] out = bos.toByteArray();
                        bytesRx += out.length;
                        if (pathUrl.startsWith("/photo/") || pathUrl.startsWith("/album/") || pathUrl.startsWith("/wallpapers/")) {
                            cache.writeSavedPhotoBytes(pathUrl, out);
                        } else {
                            cache.writeDiskBytes(pathUrl, out);
                        }
                        return out;
                    }
                    c.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
        // Fallback or USB mode: fetch binary payload over the active NDJSON TCP socket
        JSONObject resp = fetchViaTcp(pathUrl);
        if (resp != null && resp.optBoolean("ok", false)) {
            String b64 = resp.optString("b64", "");
            if (b64.length() > 0) {
                byte[] out = Base64.decode(b64, Base64.DEFAULT);
                if (pathUrl.startsWith("/photo/") || pathUrl.startsWith("/album/") || pathUrl.startsWith("/wallpapers/")) {
                    cache.writeSavedPhotoBytes(pathUrl, out);
                } else {
                    cache.writeDiskBytes(pathUrl, out);
                }
                return out;
            }
        }
        return null;
    }

    public void loadBitmapAsync(final String pathUrl, final int maxW, final int maxH, final boolean rgb565, final DataCallback<android.graphics.Bitmap> cb) {
        android.graphics.Bitmap mem = cache.getMemoryBitmap(pathUrl + "@" + maxW + "x" + maxH + (rgb565 ? ":565" : ""));
        if (mem != null) {
            cb.onResult(mem);
            return;
        }
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                android.graphics.Bitmap bmp = null;
                try {
                    byte[] raw = downloadBinaryCached(pathUrl);
                    bmp = raw != null ? cache.loadOrDecode(pathUrl, raw, maxW, maxH, rgb565) : null;
                } catch (Throwable ignored) {
                    bmp = null;
                }
                final android.graphics.Bitmap out = bmp;
                main.post(new Runnable() { @Override public void run() { cb.onResult(out); } });
            }
        });
    }

    public static String httpRequest(String urlStr, String method, String jsonBody, String keyHeader) throws Exception {
        URL u = new URL(urlStr);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(4000);
        c.setReadTimeout(6000);
        if (keyHeader != null && keyHeader.length() > 0) c.setRequestProperty("X-PhoneBox-Key", keyHeader);
        if (jsonBody != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] b = jsonBody.getBytes("UTF-8");
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.flush();
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            is.close();
        }
        c.disconnect();
        String resp = new String(bos.toByteArray(), "UTF-8");
        if (code >= 400) throw new Exception("HTTP " + code + ": " + resp);
        return resp;
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    private void applyHoroscope(JSONObject h) {
        if (h == null || !h.optBoolean("available", false)) return;
        String s = h.optString("sign", "");
        if (!"scorpio".equalsIgnoreCase(s)) return;
        horoscopeSign = "scorpio";
        horoscopeData = h;
        prefs.edit()
            .putString("horoscope_sign", "scorpio")
            .putString("horoscope_json", h.toString())
            .apply();
    }

    public void loadHoroscope(final String signInput, final boolean force, final DataCallback<JSONObject> cb) {
        final String sign = "scorpio";
        horoscopeSign = "scorpio";
        prefs.edit().putString("horoscope_sign", "scorpio").apply();
        String todayKey = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
        if (!force && horoscopeData != null
            && sign.equals(horoscopeData.optString("sign", ""))
            && todayKey.equals(horoscopeData.optString("dateKey", ""))
            && "live".equals(horoscopeData.optString("source", ""))) {
            cb.onResult(horoscopeData);
            return;
        }
        netExec.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject out = null;
                try {
                    if (isPaired() && getEffectiveHost().length() > 0) {
                        String q = "/api/horoscope?sign=" + sign + (force ? "&refresh=1" : "");
                        out = fetchJsonSmart(q);
                        if (!"usb".equals(connModePref) && getEffectiveHost().length() > 0) {
                            try {
                                JSONObject body = new JSONObject();
                                body.put("sign", sign);
                                httpRequest("http://" + getEffectiveHost() + ":" + httpPort + "/api/horoscope", "POST", body.toString(), pairingKey);
                            } catch (Exception ignored) {}
                        } else {
                            JSONObject pkt = new JSONObject();
                            pkt.put("type", "horoscope_sign");
                            pkt.put("id", msgSeq++);
                            pkt.put("sign", sign);
                            sendTcpLine(pkt);
                        }
                    }
                } catch (Exception ignored) {}
                if (out == null || !out.optBoolean("available", false)) {
                    out = buildOfflineHoroscope(sign);
                }
                applyHoroscope(out);
                final JSONObject finalOut = out;
                main.post(new Runnable() { @Override public void run() { cb.onResult(finalOut); } });
            }
        });
    }

    public static JSONObject buildOfflineHoroscope(String sign) {
        String[][] signs = {
            {"aries", "Aries", "\u2648", "Mar 21 - Apr 19", "Fire", "Mars"},
            {"taurus", "Taurus", "\u2649", "Apr 20 - May 20", "Earth", "Venus"},
            {"gemini", "Gemini", "\u264A", "May 21 - Jun 20", "Air", "Mercury"},
            {"cancer", "Cancer", "\u264B", "Jun 21 - Jul 22", "Water", "Moon"},
            {"leo", "Leo", "\u264C", "Jul 23 - Aug 22", "Fire", "Sun"},
            {"virgo", "Virgo", "\u264D", "Aug 23 - Sep 22", "Earth", "Mercury"},
            {"libra", "Libra", "\u264E", "Sep 23 - Oct 22", "Air", "Venus"},
            {"scorpio", "Scorpio", "\u264F", "Oct 23 - Nov 21", "Water", "Pluto"},
            {"sagittarius", "Sagittarius", "\u2650", "Nov 22 - Dec 21", "Fire", "Jupiter"},
            {"capricorn", "Capricorn", "\u2651", "Dec 22 - Jan 19", "Earth", "Saturn"},
            {"aquarius", "Aquarius", "\u2652", "Jan 20 - Feb 18", "Air", "Uranus"},
            {"pisces", "Pisces", "\u2653", "Feb 19 - Mar 20", "Water", "Neptune"}
        };
        String[] chosen = signs[7];
        for (String[] s : signs) {
            if (s[0].equalsIgnoreCase(sign)) { chosen = s; break; }
        }
        String todayKey = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
        String dateFmt = new java.text.SimpleDateFormat("EEEE, MMM d", java.util.Locale.US).format(new java.util.Date());
        int seed = Math.abs((todayKey + "|" + chosen[0]).hashCode());
        String[] colors = {"Midnight Blue", "Warm Amber", "Emerald", "Coral Rose", "Silver Mist", "Gold", "Violet", "Teal"};
        String[] moods = {"Focused", "Radiant", "Calm", "Inspired", "Confident", "Curious", "Balanced", "Driven"};
        String[] readings = {
            "Clarity arrives early today when you focus on one priority instead of scattering attention. Short focused work blocks outperform marathon effort, and relaxing with music this evening restores easy confidence.",
            "Steady momentum favors thoughtful conversations and wrapping up unfinished details. Trust calm observation before committing, and celebrate one concrete win before turning in tonight.",
            "Your intuition is especially sharp right now. Organizing your workspace mid-day clears mental clutter and opens room for fresh creative ideas to flow naturally.",
            "Warmth in personal exchanges softens tension and aligns shared plans. Keep an eye on pacing through the afternoon and protect a peaceful evening window."
        };
        JSONObject o = new JSONObject();
        try {
            o.put("available", true);
            o.put("sign", chosen[0]);
            o.put("name", chosen[1]);
            o.put("symbol", chosen[2]);
            o.put("dates", chosen[3]);
            o.put("element", chosen[4]);
            o.put("planet", chosen[5]);
            o.put("dateKey", todayKey);
            o.put("date", dateFmt);
            o.put("horoscope", readings[seed % readings.length]);
            o.put("love", 72 + (seed % 26));
            o.put("career", 74 + ((seed / 7) % 25));
            o.put("wellness", 73 + ((seed / 13) % 25));
            o.put("luckyNumber", 1 + ((seed / 3) % 99));
            o.put("luckyColor", colors[(seed / 5) % colors.length]);
            o.put("mood", moods[(seed / 11) % moods.length]);
            o.put("source", "daily-offline");
        } catch (Exception ignored) {}
        return o;
    }
}
