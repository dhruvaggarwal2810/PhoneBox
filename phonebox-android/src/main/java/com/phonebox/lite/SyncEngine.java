package com.phonebox.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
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
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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

    public interface ControlCallback {
        void onResult(boolean ok, String message);
    }

    public interface SyncProgressCallback {
        void onProgress(int done, int total, String currentItem);
        void onFinished(boolean cancelled, String summary);
    }

    public static final class CancelSignal {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        public void cancel() { cancelled.set(true); }
        public boolean isCancelled() { return cancelled.get(); }
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final AssetCache cache;
    private final OutboxStore outbox;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService netExec = Executors.newFixedThreadPool(3);
    private ExecutorService bitmapExec = Executors.newFixedThreadPool(3);
    private ExecutorService tcpTxExec = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private final AtomicInteger lifecycleGen = new AtomicInteger(1);
    private final AtomicInteger discoverGen = new AtomicInteger(0);
    private final AtomicBoolean flushingOutbox = new AtomicBoolean(false);
    private final AtomicBoolean flushRequested = new AtomicBoolean(false);

    private volatile boolean running = false;
    private volatile boolean appVisible = true;
    private volatile boolean connected = false;
    private volatile boolean authRevoked = false;
    private volatile String transportMode = "Offline"; // "Wi-Fi TCP Push", "USB ADB TCP", "Wi-Fi HTTP Fallback", "Offline"
    private volatile String connModePref = "wifi";     // "wifi" | "usb"
    private volatile String perfMode = "balanced";     // "eco" | "balanced" | "visual"
    private volatile boolean lowBatteryEco = false;
    private volatile boolean autoBatteryEco = true;
    private volatile boolean reducedMotion = false;
    private volatile boolean homeMediaEnabled = true;
    private volatile String currentScreen = "clock";
    private volatile String serverIp = "";
    private volatile int httpPort = 8780;
    private volatile int streamPort = 8781;
    private volatile String pairingKey = "";
    private volatile String deviceId = "";
    private volatile String pcHostname = "Desktop PC";
    private volatile boolean desktopRendererActive = false;
    private volatile String lastPairingErrorCode = "";
    private volatile String lastPairingErrorMsg = "";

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
    private volatile JSONArray cachedReminders = new JSONArray();
    public volatile JSONArray wallpapers = new JSONArray();
    public volatile JSONArray album = new JSONArray();
    public volatile long weatherUpdatedMs = 0L;
    public volatile String focusLabel = "Deep Work";
    public volatile String horoscopeSign = OfflineHoroscope.DEFAULT_SIGN;
    public volatile String horoscopeBirthdate = OfflineHoroscope.DEFAULT_BIRTHDATE;
    public volatile JSONObject horoscopeData = null;
    private volatile long lastHoroscopeRefreshMs = 0L;

    private volatile Socket activeSocket;
    private volatile OutputStream activeOut;
    private volatile ServerSocket usbListenSocket;
    private volatile String pendingUsbPin;
    private final Object writeLock = new Object();
    private final ConcurrentHashMap<Integer, FetchWaiter> pendingFetches = new ConcurrentHashMap<Integer, FetchWaiter>();
    private final ConcurrentHashMap<Integer, AckWaiter> pendingAcks = new ConcurrentHashMap<Integer, AckWaiter>();
    private final ConcurrentHashMap<Integer, ChunkWaiter> pendingChunks = new ConcurrentHashMap<Integer, ChunkWaiter>();
    private Thread workerThread;
    private final AtomicInteger msgSeq = new AtomicInteger(1);

    private static final class FetchWaiter {
        JSONObject resp;
        boolean done;
    }

    private static final class AckWaiter {
        final String expectedMutationId;
        final String expectedDocument;
        JSONObject resp;
        boolean done;

        AckWaiter(String expectedMutationId, String expectedDocument) {
            this.expectedMutationId = expectedMutationId;
            this.expectedDocument = expectedDocument;
        }
    }

    private static final class ChunkWaiter {
        final String pathUrl;
        final AssetCache cache;
        ChunkTransfer.Session session;
        File tempFile;
        File destFile;
        String contentId = "";
        boolean ok = false;
        boolean done = false;
        String error = "";

        ChunkWaiter(String pathUrl, AssetCache cache) {
            this.pathUrl = pathUrl;
            this.cache = cache;
        }
    }

    public SyncEngine(Context ctx, AssetCache cache) {
        this.ctx = ctx.getApplicationContext();
        this.cache = cache;
        this.prefs = this.ctx.getSharedPreferences("phonebox_native", Context.MODE_PRIVATE);
        this.outbox = new OutboxStore(new OutboxStore.BackingStorage() {
            @Override public String load(String key, String defValue) {
                return prefs.getString(key, defValue);
            }
            @Override public void save(String key, String value) {
                prefs.edit().putString(key, value).commit();
            }
        });
        loadLocalState();
    }

    private void loadLocalState() {
        try {
            serverIp = SessionAuth.sanitizeHost(prefs.getString("server_ip", ""));
            httpPort = prefs.getInt("http_port", 8780);
            streamPort = prefs.getInt("stream_port", 8781);
            pairingKey = prefs.getString("pairing_key", "");
            deviceId = prefs.getString("device_id", "");
            if (deviceId.length() == 0) {
                deviceId = "pb-tab-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                prefs.edit().putString("device_id", deviceId).apply();
            }
            pcHostname = prefs.getString("pc_host", "Desktop PC");
            connModePref = prefs.getString("conn_mode", "wifi");
            perfMode = prefs.getString("perf_mode", "balanced");
            autoBatteryEco = prefs.getBoolean("auto_battery_eco", true);
            reducedMotion = prefs.getBoolean("reduced_motion", false);
            authRevoked = prefs.getBoolean("auth_revoked", false);
            if (authRevoked) {
                lastPairingErrorCode = "REVOKED";
                lastPairingErrorMsg = "Device access revoked or rotated on PC. Re-pair with PIN (local data intact).";
            }
            homeMediaEnabled = prefs.getBoolean("home_media_enabled", true);
            focusLabel = prefs.getString("focus_label", "Deep Work");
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
            weatherUpdatedMs = prefs.getLong("weather_updated_ms", 0L);
            horoscopeSign = OfflineHoroscope.normalizeSign(prefs.getString("horoscope_sign", OfflineHoroscope.DEFAULT_SIGN));
            horoscopeBirthdate = prefs.getString("horoscope_birthdate", OfflineHoroscope.DEFAULT_BIRTHDATE);
        } catch (Throwable ignored) {
        }
        try {
            String todayKey = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
            String hj = prefs.getString("horoscope_json", "");
            if (hj.length() > 2) {
                JSONObject saved = new JSONObject(hj);
                if (OfflineHoroscope.shouldAcceptResponse(saved.optString("sign", ""), saved.optString("dateKey", ""), horoscopeSign, todayKey)) {
                    horoscopeData = saved;
                }
            }
        } catch (Exception ignored) {
            horoscopeData = null;
        }
        try {
            String t = prefs.getString("todos_json", "[]");
            todos = new JSONArray(t);
            cachedReminders = new JSONArray(prefs.getString("reminders_json", "[]"));
        } catch (Exception ignored) {
            todos = new JSONArray();
            cachedReminders = new JSONArray();
        }
        try {
            String w = prefs.getString("wallpapers_json", "[]");
            wallpapers = new JSONArray(w);
        } catch (Exception ignored) {
            wallpapers = new JSONArray();
        }
        wallpapers = mergeBundledCatalog(wallpapers);

        // Migrate any legacy pre-outbox pending flags safely into the persistent outbox
        long now = System.currentTimeMillis();
        if (prefs.getBoolean("note_pending", false)) {
            try {
                JSONObject d = new JSONObject();
                d.put("text", noteText);
                outbox.enqueue(OutboxStore.DOC_NOTES, d.toString(), now);
            } catch (Exception ignored) {}
            prefs.edit().putBoolean("note_pending", false).apply();
        }
        if (prefs.getBoolean("todos_pending", false)) {
            try {
                JSONObject d = new JSONObject();
                d.put("todos", todos);
                d.put("reminders", new JSONArray());
                outbox.enqueue(OutboxStore.DOC_PRODUCTIVITY, d.toString(), now);
            } catch (Exception ignored) {}
            prefs.edit().putBoolean("todos_pending", false).apply();
        }
        if (prefs.getBoolean("focus_pending", false)) {
            try {
                JSONObject d = new JSONObject();
                d.put("duration", focusDuration);
                d.put("left", focusLeft);
                d.put("end", focusEndMs);
                d.put("updated", focusUpdatedMs);
                outbox.enqueue(OutboxStore.DOC_FOCUS, d.toString(), now);
            } catch (Exception ignored) {}
            prefs.edit().putBoolean("focus_pending", false).apply();
        }
        restoreDraftsFromOutbox();
    }

    private void restoreDraftsFromOutbox() {
        try {
            String noteDraft = outbox.getLatestDraft(OutboxStore.DOC_NOTES);
            if (noteDraft != null && noteDraft.length() > 0) {
                JSONObject o = new JSONObject(noteDraft);
                noteText = o.optString("text", noteText);
            }
        } catch (Exception ignored) {}
        try {
            String prodDraft = outbox.getLatestDraft(OutboxStore.DOC_PRODUCTIVITY);
            if (prodDraft != null && prodDraft.length() > 0) {
                JSONObject o = new JSONObject(prodDraft);
                if (o.optJSONArray("todos") != null) todos = o.optJSONArray("todos");
            }
        } catch (Exception ignored) {}
        try {
            String focusDraft = outbox.getLatestDraft(OutboxStore.DOC_FOCUS);
            if (focusDraft != null && focusDraft.length() > 0) {
                JSONObject o = new JSONObject(focusDraft);
                focusDuration = o.optLong("duration", focusDuration);
                focusLeft = o.optLong("left", focusLeft);
                focusEndMs = o.optLong("end", focusEndMs);
                focusUpdatedMs = o.optLong("updated", focusUpdatedMs);
            }
        } catch (Exception ignored) {}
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

    private synchronized ExecutorService ensureExec() {
        if (netExec == null || netExec.isShutdown()) {
            netExec = Executors.newFixedThreadPool(3);
        }
        return netExec;
    }

    private synchronized ExecutorService ensureBitmapExec() {
        if (bitmapExec == null || bitmapExec.isShutdown()) {
            bitmapExec = Executors.newFixedThreadPool(3);
        }
        return bitmapExec;
    }

    private synchronized ExecutorService ensureTcpTxExec() {
        if (tcpTxExec == null || tcpTxExec.isShutdown()) {
            tcpTxExec = Executors.newSingleThreadExecutor();
        }
        return tcpTxExec;
    }

    private boolean submitNet(final Runnable task) {
        final int gen = lifecycleGen.get();
        try {
            ensureExec().execute(new Runnable() {
                @Override public void run() {
                    if (gen != lifecycleGen.get()) return;
                    task.run();
                }
            });
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void submitBitmap(final Runnable task) {
        final int gen = lifecycleGen.get();
        try {
            ensureBitmapExec().execute(new Runnable() {
                @Override public void run() {
                    if (gen != lifecycleGen.get()) return;
                    task.run();
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void sendTcpLineAsync(final JSONObject obj) {
        final int gen = lifecycleGen.get();
        try {
            ensureTcpTxExec().execute(new Runnable() {
                @Override public void run() {
                    if (gen != lifecycleGen.get()) return;
                    sendTcpLine(obj);
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void postMain(final int gen, final Runnable task) {
        if (gen != lifecycleGen.get()) return;
        main.post(new Runnable() {
            @Override public void run() {
                if (gen != lifecycleGen.get()) return;
                task.run();
            }
        });
    }

    private void notifyConn() {
        final int gen = lifecycleGen.get();
        postMain(gen, new Runnable() {
            @Override public void run() {
                for (Listener l : listeners) l.onConnectionChanged();
            }
        });
    }

    private void notifyState(final String what) {
        final int gen = lifecycleGen.get();
        postMain(gen, new Runnable() {
            @Override public void run() {
                for (Listener l : listeners) l.onStateUpdated(what);
            }
        });
    }

    private void toast(final String msg) {
        final int gen = lifecycleGen.get();
        postMain(gen, new Runnable() {
            @Override public void run() {
                for (Listener l : listeners) l.onToast(msg);
            }
        });
    }

    public void start() {
        if (running) return;
        lifecycleGen.incrementAndGet();
        ensureExec();
        ensureBitmapExec();
        ensureTcpTxExec();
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
        lifecycleGen.incrementAndGet();
        discoverGen.incrementAndGet();
        closeSocket();
        if (workerThread != null) {
            workerThread.interrupt();
        }
        try {
            if (netExec != null) netExec.shutdownNow();
        } catch (Exception ignored) {}
        try {
            if (bitmapExec != null) bitmapExec.shutdownNow();
        } catch (Exception ignored) {}
        try {
            if (tcpTxExec != null) tcpTxExec.shutdownNow();
        } catch (Exception ignored) {}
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
        for (AckWaiter aw : pendingAcks.values()) {
            synchronized (aw) {
                aw.done = true;
                aw.notifyAll();
            }
        }
        pendingAcks.clear();
        for (ChunkWaiter cw : pendingChunks.values()) {
            synchronized (cw) {
                if (cw.session != null) cw.session.cancel(false); // retain partial for resume
                cw.done = true;
                cw.notifyAll();
            }
        }
        pendingChunks.clear();
        outbox.onTransportDropped(System.currentTimeMillis());
    }

    public boolean isPaired() {
        return pairingKey != null && pairingKey.length() == 64;
    }

    public boolean isAuthRevoked() {
        return authRevoked;
    }

    private void markAuthRevoked(String reason) {
        authRevoked = true;
        lastPairingErrorCode = "REVOKED";
        lastPairingErrorMsg = (reason != null && reason.length() > 0)
            ? reason
            : "Device key revoked or rotated on PC. Re-pair with PIN (local data preserved).";
        prefs.edit().putBoolean("auth_revoked", true).apply();
        outbox.onTransportDropped(System.currentTimeMillis());
        connected = false;
        transportMode = "Re-pair Needed";
        closeSocket();
        notifyConn();
        notifyPairing(false, lastPairingErrorMsg);
    }

    private void clearAuthRevoked() {
        authRevoked = false;
        lastPairingErrorCode = "";
        lastPairingErrorMsg = "";
        prefs.edit().putBoolean("auth_revoked", false).apply();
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
    public String getDeviceId() { return deviceId; }
    public String getLastPairingErrorCode() { return lastPairingErrorCode; }
    public String getLastPairingErrorMsg() { return lastPairingErrorMsg; }
    public OutboxStore getOutbox() { return outbox; }
    public boolean isReducedMotion() { return reducedMotion; }
    public boolean isLowBatteryEco() { return lowBatteryEco; }
    public boolean isAutoBatteryEco() { return autoBatteryEco; }
    public boolean isHomeMediaEnabled() { return homeMediaEnabled; }
    public boolean isEffectiveEco() { return MotionPolicy.isEffectiveEco(perfMode, reducedMotion, lowBatteryEco); }

    public void setReducedMotion(boolean on) {
        reducedMotion = on;
        prefs.edit().putBoolean("reduced_motion", on).apply();
        notifyState("settings");
    }

    public void setAutoBatteryEco(boolean on) {
        autoBatteryEco = on;
        prefs.edit().putBoolean("auto_battery_eco", on).apply();
        if (!on) setLowBatteryEco(false);
    }

    public void setLowBatteryEco(boolean low) {
        boolean effective = autoBatteryEco && low;
        if (effective != lowBatteryEco) {
            lowBatteryEco = effective;
            setScreenAndPerf(null, null);
            notifyState("settings");
        }
    }

    public void setHomeMediaEnabled(boolean enabled) {
        if (homeMediaEnabled != enabled) {
            homeMediaEnabled = enabled;
            prefs.edit().putBoolean("home_media_enabled", enabled).apply();
            setScreenAndPerf(null, null);
            notifyState("home");
        }
    }

    public void setFocusLabel(String label) {
        focusLabel = (label != null && label.trim().length() > 0) ? label.trim() : "Deep Work";
        prefs.edit().putString("focus_label", focusLabel).apply();
    }

    public void setHoroscopeIdentity(String sign, String birthdate) {
        String norm = OfflineHoroscope.normalizeSign(sign);
        horoscopeSign = norm;
        horoscopeBirthdate = birthdate != null ? birthdate.trim() : "";
        prefs.edit()
            .putString("horoscope_sign", horoscopeSign)
            .putString("horoscope_birthdate", horoscopeBirthdate)
            .apply();
        horoscopeData = null;
        notifyState("horoscope");
    }

    public SharedPreferences getPrefs() { return prefs; }

    public void setScreenAndPerf(String screen, String perf) {
        if (screen != null) currentScreen = screen;
        if (perf != null) {
            perfMode = perf;
            prefs.edit().putString("perf_mode", perf).apply();
        }
        sendStatusLine(appVisible);
    }

    /** Tell the companion to enter/leave a low-activity screen-off state without changing user settings. */
    public void setAppVisible(boolean visible) {
        appVisible = visible;
        sendStatusLine(visible);
    }

    private void sendStatusLine(boolean visible) {
        try {
            String srvScreen = visible ? MotionPolicy.effectiveServerScreen(currentScreen, homeMediaEnabled) : "idle";
            String srvMode = (!visible || isEffectiveEco()) ? "eco" : perfMode;
            JSONObject obj = new JSONObject();
            obj.put("type", "status");
            obj.put("screen", srvScreen);
            obj.put("mode", srvMode);
            sendTcpLineAsync(obj);
        } catch (Exception ignored) {
        }
    }

    public static String sanitizeHost(String raw) {
        return SessionAuth.sanitizeHost(raw);
    }

    public void setConnConfig(String mode, String ip, int port, int sPort) {
        this.connModePref = mode;
        String cleanIp = sanitizeHost(ip);
        if (cleanIp.length() > 0 && !("usb".equals(mode) && "127.0.0.1".equals(cleanIp))) {
            this.serverIp = cleanIp;
            prefs.edit().putString("server_ip", this.serverIp).apply();
        }
        if (port > 0) {
            this.httpPort = port;
            prefs.edit().putInt("http_port", port).apply();
        }
        if (sPort > 0 && !"usb".equals(mode)) {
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

    public boolean isKineticLyricsMode() {
        return prefs.getBoolean("kinetic_lyrics", false);
    }

    public void setKineticLyricsMode(boolean on) {
        prefs.edit().putBoolean("kinetic_lyrics", on).apply();
    }

    public interface DiscoverCallback {
        void onFound(List<DiscoveredHost> hosts);
    }

    private static String intToIpv4(int ip) {
        return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
    }

    public void discoverHosts(final DiscoverCallback cb) {
        final int dGen = discoverGen.incrementAndGet();
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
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
                                synchronized (found) {
                                    boolean dup = false;
                                    for (DiscoveredHost h : found) { if (h.ip.equals(ip)) dup = true; }
                                    if (!dup) {
                                        found.add(new DiscoveredHost(j.optString("host", ip), ip, j.optInt("port", 8780), j.optInt("streamPort", 8781)));
                                    }
                                }
                            }
                        } catch (org.json.JSONException badPacket) {
                            continue;
                        } catch (Exception timeoutOrClosed) {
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
                                    synchronized (found) { if (!found.isEmpty()) return; }
                                    c = (HttpURLConnection) new URL("http://" + ip + ":" + httpPort + "/api/app/version").openConnection();
                                    c.setConnectTimeout(420);
                                    c.setReadTimeout(450);
                                    if (c.getResponseCode() == 200) {
                                        InputStream is = c.getInputStream();
                                        try {
                                            ByteArrayOutputStream bos = new ByteArrayOutputStream(256);
                                            byte[] buf = new byte[256];
                                            int n;
                                            while ((n = is.read(buf)) != -1) {
                                                bos.write(buf, 0, n);
                                                if (bos.size() > 4096) break;
                                            }
                                            if (bos.size() > 0) {
                                                JSONObject j = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
                                                if (j.has("versionCode") && j.has("apkUrl")) {
                                                    int sPort = (streamPort > 0 && streamPort != 8783) ? streamPort : 8781;
                                                    synchronized (found) {
                                                        if (found.isEmpty()) {
                                                            found.add(new DiscoveredHost(ip, ip, httpPort, sPort));
                                                        }
                                                    }
                                                    hitLatch.countDown();
                                                }
                                            }
                                        } finally {
                                            is.close();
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

                if (dGen != discoverGen.get() || lGen != lifecycleGen.get()) return;
                final List<DiscoveredHost> snap;
                synchronized (found) { snap = new ArrayList<DiscoveredHost>(found); }
                postMain(lGen, new Runnable() {
                    @Override
                    public void run() {
                        if (dGen == discoverGen.get()) cb.onFound(snap);
                    }
                });
            }
        });
    }

    public void pairWithCode(final String rawTargetIp, final int port, final String code) {
        final String targetIp = sanitizeHost(rawTargetIp);
        if (targetIp.length() == 0) {
            lastPairingErrorCode = "NO_HOST";
            lastPairingErrorMsg = "Enter your Windows PC's Wi-Fi IP address first.";
            notifyPairing(false, lastPairingErrorMsg);
            return;
        }
        lastPairingErrorCode = "";
        lastPairingErrorMsg = "";
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
            @Override
            public void run() {
                if ("usb".equals(connModePref) || "127.0.0.1".equals(targetIp)) {
                    connModePref = "usb";
                    prefs.edit().putString("conn_mode", "usb").apply();
                    clearAuthRevoked();
                    pendingUsbPin = code;
                    reconnectNow();
                    long end = System.currentTimeMillis() + 3000;
                    while (System.currentTimeMillis() < end && pendingUsbPin != null && lGen == lifecycleGen.get()) {
                        sleepQuiet(150);
                    }
                    if (isPaired() && !authRevoked && pendingUsbPin == null) return;
                    if ("127.0.0.1".equals(targetIp)) {
                        lastPairingErrorCode = "FIREWALL";
                        lastPairingErrorMsg = "USB listener armed on tablet port 8783. Run connect-usb.ps1 on your PC to finish pairing.";
                        notifyPairing(false, lastPairingErrorMsg);
                        return;
                    }
                }
                try {
                    JSONObject body = new JSONObject();
                    body.put("code", code);
                    body.put("deviceId", deviceId);
                    body.put("deviceName", (Build.MANUFACTURER + " " + Build.MODEL).trim());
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
                        clearAuthRevoked();
                        prefs.edit().putString("pairing_key", k).putInt("http_port", port).putInt("stream_port", streamPort).apply();
                        notifyPairing(true, "Connected to " + targetIp);
                        notifyNativeModeOnServer();
                        reconnectNow();
                    } else {
                        lastPairingErrorCode = "WRONG_PIN";
                        lastPairingErrorMsg = j.optString("error", "Invalid pairing code");
                        notifyPairing(false, lastPairingErrorMsg);
                    }
                } catch (Exception e) {
                    String em = e.getMessage() != null ? e.getMessage() : "";
                    if (em.contains("HTTP 429")) {
                        lastPairingErrorCode = "RATE_LIMITED";
                        lastPairingErrorMsg = "Too many PIN attempts. Wait 60 seconds and try again.";
                    } else if (em.contains("HTTP 410")) {
                        lastPairingErrorCode = "EXPIRED_PIN";
                        lastPairingErrorMsg = "Pairing PIN expired. Check PC setup for a fresh PIN.";
                    } else if (em.contains("HTTP 403")) {
                        lastPairingErrorCode = "WRONG_PIN";
                        lastPairingErrorMsg = "Incorrect 6-digit PIN. Your PC address was kept.";
                    } else if (em.toLowerCase(Locale.US).contains("timeout") || em.toLowerCase(Locale.US).contains("refused")) {
                        lastPairingErrorCode = "FIREWALL";
                        lastPairingErrorMsg = "Timed out reaching " + targetIp + ":" + port + ". Allow PhoneBox on Private Wi-Fi Firewall.";
                    } else {
                        lastPairingErrorCode = "UNREACHABLE";
                        lastPairingErrorMsg = "Cannot reach " + targetIp + ":" + port + " (" + SessionAuth.redactSecrets(em) + ")";
                    }
                    notifyPairing(false, lastPairingErrorMsg);
                }
            }
        });
    }

    private void notifyPairing(final boolean ok, final String msg) {
        final int gen = lifecycleGen.get();
        postMain(gen, new Runnable() {
            @Override
            public void run() {
                for (Listener l : new ArrayList<Listener>(listeners)) l.onPairingResult(ok, msg);
            }
        });
    }

    private void notifyNativeModeOnServer() {
        try {
            String host = getEffectiveHost();
            if (host.length() == 0 || !isPaired() || authRevoked) return;
            httpRequest("http://" + host + ":" + httpPort + "/screen/mode", "POST", "{\"mode\":\"native\"}", pairingKey, deviceId);
        } catch (Exception ignored) {
        }
    }

    private void runConnectionLoop() {
        int backoffMs = 1000;
        while (running) {
            boolean usbMode = "usb".equals(connModePref);
            if (authRevoked && (!usbMode || pendingUsbPin == null)) {
                connected = false;
                transportMode = "Re-pair Needed";
                notifyConn();
                sleepQuiet(1500);
                continue;
            }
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
            Socket localSock = null;
            ServerSocket localSs = null;
            try {
                if (usbMode) {
                    // Android 4.2.2 supports `adb forward tcp:8783 tcp:8783` (PC -> Tablet)
                    localSs = new ServerSocket();
                    localSs.setReuseAddress(true);
                    localSs.bind(new InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), 8783));
                    localSs.setSoTimeout(5000);
                    usbListenSocket = localSs;
                    while (running && "usb".equals(connModePref)) {
                        try {
                            localSock = localSs.accept();
                            break;
                        } catch (java.net.SocketTimeoutException timeout) {
                            if (!isPaired() && (pendingUsbPin == null || pendingUsbPin.length() != 6)) break;
                        }
                    }
                    try { localSs.close(); } catch (Exception ignored) {}
                    usbListenSocket = null;
                    localSs = null;
                    if (localSock == null || !running || !"usb".equals(connModePref)) {
                        if (pendingUsbPin != null) backoffMs = 200;
                        continue;
                    }
                    localSock.setSoTimeout(32000);
                    localSock.setTcpNoDelay(true);
                } else {
                    localSock = new Socket();
                    localSock.connect(new InetSocketAddress(host, streamPort), 3500);
                    localSock.setSoTimeout(32000);
                    localSock.setTcpNoDelay(true);
                }
                activeSocket = localSock;
                activeOut = localSock.getOutputStream();

                JSONObject auth = new JSONObject();
                if (pendingUsbPin != null && pendingUsbPin.length() == 6) {
                    auth.put("action", "pair");
                    auth.put("code", pendingUsbPin);
                    auth.put("deviceId", deviceId);
                    auth.put("deviceName", (Build.MANUFACTURER + " " + Build.MODEL).trim());
                } else {
                    String tsStr = String.valueOf(System.currentTimeMillis());
                    String nonce = SessionAuth.newNonce();
                    auth.put("key", pairingKey);
                    auth.put("deviceId", deviceId);
                    auth.put("ts", tsStr);
                    auth.put("nonce", nonce);
                    auth.put("proof", SessionAuth.buildTcpAuthProof(pairingKey, deviceId, tsStr, nonce));
                }
                auth.put("client", "android-native");
                auth.put("screen", appVisible ? MotionPolicy.effectiveServerScreen(currentScreen, homeMediaEnabled) : "idle");
                auth.put("mode", (!appVisible || isEffectiveEco()) ? "eco" : perfMode);
                sendTcpLine(auth);

                BufferedReader br = new BufferedReader(new InputStreamReader(localSock.getInputStream(), "UTF-8"), 16384);
                String line;
                boolean sawValidSession = false;
                while (running && (line = br.readLine()) != null) {
                    bytesRx += line.length() + 1;
                    msgCount++;
                    lastSuccessMs = System.currentTimeMillis();
                    if (handleStreamMessage(line) && !sawValidSession) {
                        sawValidSession = true;
                        tcpOk = true;
                        backoffMs = 1000;
                        connected = true;
                        transportMode = usbMode ? "USB ADB TCP" : "Wi-Fi TCP Push";
                        notifyConn();
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (localSs != null) {
                    try { localSs.close(); } catch (Exception ignored) {}
                }
                if (localSock != null && localSock != activeSocket) {
                    try { localSock.close(); } catch (Exception ignored) {}
                }
                closeSocket();
            }

            if (!running) break;

            // HTTP fallback poll if TCP socket could not stay open on Wi-Fi
            if (!tcpOk && !usbMode && !authRevoked) {
                if (tryHttpFallbackPoll(host)) {
                    backoffMs = 1500;
                    sleepQuiet("music".equals(currentScreen) ? 650 : 2000);
                    continue;
                }
            }
            if (connected) {
                reconnectCount++;
                if (!authRevoked) setOffline();
            }
            if (usbMode && (pendingUsbPin != null || !running)) {
                backoffMs = 200;
            }
            long jitter = Math.abs(System.nanoTime()) % 350L;
            sleepQuiet(backoffMs + jitter);
            backoffMs = Math.min(8000, backoffMs * 2);
        }
    }

    private void setOffline() {
        connected = false;
        transportMode = authRevoked ? "Re-pair Needed" : "Offline";
        notifyConn();
    }

    private boolean tryHttpFallbackPoll(String host) {
        if (authRevoked) return false;
        try {
            String srvScreen = appVisible ? MotionPolicy.effectiveServerScreen(currentScreen, homeMediaEnabled) : "idle";
            String srvPerf = (!appVisible || isEffectiveEco()) ? "eco" : perfMode;
            String raw = httpRequest("http://" + host + ":" + httpPort + "/api/lite?screen="
                + java.net.URLEncoder.encode(srvScreen, "UTF-8") + "&perf="
                + java.net.URLEncoder.encode(srvPerf, "UTF-8"), "GET", null, pairingKey, deviceId);
            bytesRx += raw.length();
            msgCount++;
            lastSuccessMs = System.currentTimeMillis();
            JSONObject j = new JSONObject(raw);
            boolean wasConnected = connected;
            connected = true;
            transportMode = "usb".equals(connModePref) ? "USB HTTP Fallback" : "Wi-Fi HTTP Fallback";
            notifyConn();
            applyTopLevelPayload(j, false);
            if (!wasConnected || outbox.getPendingCount() > 0) flushPendingOfflineChanges();
            return true;
        } catch (Exception e) {
            String em = e.getMessage() != null ? e.getMessage() : "";
            if (em.startsWith("HTTP 401") && isPaired()) {
                markAuthRevoked("Device access revoked or key rotated on PC. Re-pair with PIN.");
            }
            return false;
        }
    }

    private static String safeOptStr(JSONObject o, String key, String fallback) {
        if (o == null || o.isNull(key)) return fallback;
        String s = o.optString(key, fallback);
        return s != null ? s : fallback;
    }

    private boolean handleStreamMessage(String line) {
        try {
            JSONObject msg = new JSONObject(line);
            String type = msg.optString("type", "");
            if ("paired".equals(type)) {
                String k = msg.optString("key", "");
                if (k.length() == 64) {
                    pairingKey = k;
                    pendingUsbPin = null;
                    clearAuthRevoked();
                    prefs.edit().putString("pairing_key", k).apply();
                    notifyPairing(true, "Paired over USB ADB");
                }
                return false;
            } else if ("auth_error".equals(type)) {
                markAuthRevoked(safeOptStr(msg, "error", "Pairing key invalid or revoked."));
                return false;
            } else if ("error".equals(type)) {
                if (!isPaired() || pendingUsbPin != null || authRevoked) {
                    pendingUsbPin = null;
                    lastPairingErrorCode = "WRONG_PIN";
                    lastPairingErrorMsg = safeOptStr(msg, "error", "Pairing failed");
                    notifyPairing(false, lastPairingErrorMsg);
                }
                return false;
            } else if ("hello".equals(type)) {
                applyTopLevelPayload(msg, true);
                if (!authRevoked) flushPendingOfflineChanges();
                return true;
            } else if ("stats".equals(type)) {
                JSONObject st = msg.optJSONObject("stats");
                if (st != null) { applyStats(st); notifyState("stats"); }
            } else if ("media".equals(type)) {
                JSONObject m = msg.optJSONObject("media");
                if (m != null) { applyMedia(m); notifyState("media"); }
            } else if ("focus".equals(type)) {
                if (!outbox.hasPending(OutboxStore.DOC_FOCUS) && !outbox.hasConflict(OutboxStore.DOC_FOCUS)) {
                    long rev = msg.optLong("revision", -1L);
                    if (rev >= 0L) outbox.setRevision(OutboxStore.DOC_FOCUS, rev);
                    JSONObject f = msg.optJSONObject("focus");
                    if (f != null) { applyFocus(f, false); notifyState("focus"); }
                }
            } else if ("note".equals(type)) {
                if (!outbox.hasPending(OutboxStore.DOC_NOTES) && !outbox.hasConflict(OutboxStore.DOC_NOTES)) {
                    long rev = msg.optLong("revision", -1L);
                    if (rev >= 0L) outbox.setRevision(OutboxStore.DOC_NOTES, rev);
                    noteText = msg.optString("text", "");
                    prefs.edit().putString("note_text", noteText).apply();
                    notifyState("note");
                }
            } else if ("productivity".equals(type)) {
                if (!outbox.hasPending(OutboxStore.DOC_PRODUCTIVITY) && !outbox.hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                    long rev = msg.optLong("revision", -1L);
                    if (rev >= 0L) outbox.setRevision(OutboxStore.DOC_PRODUCTIVITY, rev);
                    JSONObject p = msg.optJSONObject("productivity");
                    if (p != null && p.optJSONArray("todos") != null) {
                        todos = p.optJSONArray("todos");
                        if (p.optJSONArray("reminders") != null) cachedReminders = p.optJSONArray("reminders");
                        prefs.edit().putString("todos_json", todos.toString()).putString("reminders_json", cachedReminders.toString()).apply();
                        notifyState("all");
                    }
                }
            } else if ("horoscope".equals(type)) {
                JSONObject h = msg.optJSONObject("horoscope");
                if (h != null) { applyHoroscope(h); notifyState("horoscope"); }
            } else if ("photo".equals(type)) {
                if (msg.has("album") && msg.optJSONArray("album") != null) {
                    album = msg.optJSONArray("album");
                }
                boolean photoChanged = updatePhotoVersions(msg.optJSONObject("photo"));
                notifyState(photoChanged ? "photo" : "all");
            } else if ("hb".equals(type)) {
                try {
                    JSONObject pong = new JSONObject();
                    pong.put("type", "hb_ack");
                    pong.put("ts", System.currentTimeMillis());
                    sendTcpLine(pong);
                } catch (Exception ignored) {}
                notifyState("hb");
                if (!authRevoked && outbox.getPendingCount() > 0) flushPendingOfflineChanges();
            } else if ("pong".equals(type)) {
                // Keepalive response recorded via lastSuccessMs.
            } else if ("ack".equals(type)) {
                int id = msg.optInt("id", -1);
                AckWaiter aw = pendingAcks.get(id);
                if (aw != null) {
                    if (aw.expectedMutationId != null) {
                        String respMid = msg.optString("mutationId", "");
                        String respDoc = msg.optString("document", "");
                        if (respMid.length() > 0 && !aw.expectedMutationId.equals(respMid)) return true;
                        if (aw.expectedDocument != null && respDoc.length() > 0 && !aw.expectedDocument.equals(respDoc)) return true;
                    }
                    pendingAcks.remove(id);
                    synchronized (aw) {
                        aw.resp = msg;
                        aw.done = true;
                        aw.notifyAll();
                    }
                }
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
            } else if ("fetch_begin".equals(type) || "fetch_chunk".equals(type) || "fetch_end".equals(type)) {
                handleChunkFrame(type, msg);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void handleChunkFrame(String type, JSONObject msg) {
        int id = msg.optInt("id", -1);
        ChunkWaiter cw = pendingChunks.get(id);
        if (cw == null) return;
        synchronized (cw) {
            if ("fetch_begin".equals(type)) {
                try {
                    String contentId = msg.optString("contentId", "");
                    long totalSize = msg.optLong("totalSize", 0L);
                    String sha256 = msg.optString("sha256", "");
                    long offset = msg.optLong("offset", 0L);
                    cw.contentId = contentId;
                    cw.destFile = cache.getTargetFileForKey(cw.pathUrl);
                    cw.tempFile = cache.getPartialFileForKey(cw.pathUrl, contentId);
                    cw.session = new ChunkTransfer.Session(cw.tempFile, cw.destFile, contentId, totalSize, sha256, offset);
                } catch (Exception e) {
                    cw.error = e.getMessage() != null ? e.getMessage() : "Begin failed";
                    cw.ok = false;
                    cw.done = true;
                    pendingChunks.remove(id);
                    cw.notifyAll();
                }
            } else if ("fetch_chunk".equals(type)) {
                if (cw.session == null) return;
                try {
                    long off = msg.optLong("offset", -1L);
                    String b64 = msg.optString("b64", "");
                    byte[] raw = ChunkTransfer.decodeBase64(b64);
                    cw.session.appendChunk(off, raw, raw.length);
                } catch (Exception e) {
                    cw.error = e.getMessage() != null ? e.getMessage() : "Chunk error";
                    cw.session.cancel(false);
                    cw.ok = false;
                    cw.done = true;
                    pendingChunks.remove(id);
                    cw.notifyAll();
                }
            } else if ("fetch_end".equals(type)) {
                boolean endOk = msg.optBoolean("ok", false);
                try {
                    if (endOk && cw.session != null) {
                        cw.ok = cw.session.finish();
                        if (cw.ok) {
                            bytesRx += cw.session.getTotalSize();
                            cw.cache.evictIfNeeded();
                        } else {
                            cw.error = "Hash or size verification failed";
                        }
                    } else {
                        if (cw.session != null) cw.session.cancel(msg.optBoolean("cancelled", false));
                        cw.ok = false;
                        cw.error = msg.optString("error", "Transfer cancelled");
                    }
                } catch (Exception e) {
                    if (cw.session != null) cw.session.cancel(false);
                    cw.ok = false;
                    cw.error = "Finalize error";
                }
                cw.done = true;
                pendingChunks.remove(id);
                cw.notifyAll();
            }
        }
    }

    private JSONObject fetchViaTcp(String path) {
        if (activeOut == null || authRevoked) return null;
        int id = msgSeq.getAndIncrement();
        FetchWaiter fw = new FetchWaiter();
        pendingFetches.put(id, fw);
        try {
            JSONObject req = new JSONObject();
            req.put("type", "fetch");
            req.put("id", id);
            req.put("path", path);
            if (!sendTcpLine(req)) {
                return null;
            }
            long deadline = System.currentTimeMillis() + 6500L;
            synchronized (fw) {
                while (!fw.done) {
                    long rem = deadline - System.currentTimeMillis();
                    if (rem <= 0L) break;
                    fw.wait(rem);
                }
                return fw.resp;
            }
        } catch (Exception e) {
            return null;
        } finally {
            pendingFetches.remove(id);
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
        JSONObject revs = j.optJSONObject("revisions");
        if (revs != null) {
            if (!outbox.hasPending(OutboxStore.DOC_NOTES) && !outbox.hasConflict(OutboxStore.DOC_NOTES)) {
                outbox.setRevision(OutboxStore.DOC_NOTES, revs.optLong("notes", outbox.getRevision(OutboxStore.DOC_NOTES)));
            }
            if (!outbox.hasPending(OutboxStore.DOC_PRODUCTIVITY) && !outbox.hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                outbox.setRevision(OutboxStore.DOC_PRODUCTIVITY, revs.optLong("productivity", outbox.getRevision(OutboxStore.DOC_PRODUCTIVITY)));
            }
            if (!outbox.hasPending(OutboxStore.DOC_FOCUS) && !outbox.hasConflict(OutboxStore.DOC_FOCUS)) {
                outbox.setRevision(OutboxStore.DOC_FOCUS, revs.optLong("focus", outbox.getRevision(OutboxStore.DOC_FOCUS)));
            }
        }
        JSONObject f = j.optJSONObject("focus");
        if (f != null && !outbox.hasPending(OutboxStore.DOC_FOCUS) && !outbox.hasConflict(OutboxStore.DOC_FOCUS)) applyFocus(f, false);
        if (j.has("note") && !outbox.hasPending(OutboxStore.DOC_NOTES) && !outbox.hasConflict(OutboxStore.DOC_NOTES)) {
            noteText = safeOptStr(j, "note", "");
            prefs.edit().putString("note_text", noteText).apply();
        }
        JSONObject prod = j.optJSONObject("productivity");
        if (prod != null && !outbox.hasPending(OutboxStore.DOC_PRODUCTIVITY) && !outbox.hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
            JSONArray nextT = prod.optJSONArray("todos");
            if (nextT != null) {
                todos = nextT;
                if (prod.optJSONArray("reminders") != null) cachedReminders = prod.optJSONArray("reminders");
                prefs.edit().putString("todos_json", todos.toString()).putString("reminders_json", cachedReminders.toString()).apply();
            }
        }
        if (j.has("album") && j.optJSONArray("album") != null) {
            album = j.optJSONArray("album");
        }
        boolean photoChanged = updatePhotoVersions(j.optJSONObject("photo"));
        notifyState(photoChanged ? "photo" : "all");
    }

    private boolean updatePhotoVersions(JSONObject ph) {
        if (ph == null) return false;
        String nextBg = ph.isNull("background") ? "" : ph.optString("background", "");
        String nextFg = ph.isNull("foreground") ? "" : ph.optString("foreground", "");
        String prevBg = prefs.getString("photo_bg_ver", "");
        String prevFg = prefs.getString("photo_fg_ver", "");
        boolean changed = false;
        if (!nextBg.equals(prevBg)) {
            cache.invalidateAssetKey("/photo/background");
            cache.invalidateAssetKey("/wallpaper/background");
            cache.invalidateAssetKey("/photo/foreground");
            cache.invalidateAssetKey("/wallpaper/foreground");
            changed = true;
        } else if (!nextFg.equals(prevFg)) {
            cache.invalidateAssetKey("/photo/foreground");
            cache.invalidateAssetKey("/wallpaper/foreground");
            changed = true;
        }
        if (changed) {
            prefs.edit()
                .putString("photo_bg_ver", nextBg)
                .putString("photo_fg_ver", nextFg)
                .apply();
        }
        return changed;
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
            weatherUpdatedMs = w.optLong("updatedAt", System.currentTimeMillis());
            prefs.edit()
                .putBoolean("weather_ok", true)
                .putInt("weather_temp", weatherTemp)
                .putString("weather_cond", weatherCond)
                .putString("weather_city", weatherCity)
                .putString("weather_sunset", weatherSunset)
                .putLong("weather_updated_ms", weatherUpdatedMs)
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

    private void applyFocus(JSONObject f, boolean force) {
        long upd = f.optLong("updated", 0L);
        if (force || upd >= focusUpdatedMs) {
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
        sendControl(data, null);
    }

    public void sendControl(final JSONObject data, final ControlCallback cb) {
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String msg = "Control sent";
                try {
                    if (authRevoked || !isPaired()) {
                        ok = false;
                        msg = authRevoked ? "Re-pair tablet with PC first" : "PC offline";
                    } else if (activeOut != null) {
                        int id = msgSeq.getAndIncrement();
                        AckWaiter aw = new AckWaiter(null, null);
                        pendingAcks.put(id, aw);
                        JSONObject pkt = new JSONObject();
                        pkt.put("type", "control");
                        pkt.put("id", id);
                        pkt.put("data", data);
                        try {
                            if (sendTcpLine(pkt)) {
                                long deadline = System.currentTimeMillis() + 4000L;
                                synchronized (aw) {
                                    while (!aw.done) {
                                        long rem = deadline - System.currentTimeMillis();
                                        if (rem <= 0) break;
                                        aw.wait(rem);
                                    }
                                }
                                if (aw.resp != null) {
                                    JSONObject res = aw.resp.optJSONObject("res");
                                    ok = res != null ? res.optBoolean("ok", true) : aw.resp.optBoolean("ok", true);
                                    msg = ok ? "OK" : (res != null ? res.optString("error", "Command failed") : "Command failed");
                                } else {
                                    ok = false;
                                    msg = "Timed out waiting for PC";
                                }
                                final boolean fOk = ok;
                                final String fMsg = msg;
                                if (cb != null) postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(fOk, fMsg); } });
                                else if (!fOk) toast(fMsg);
                                return;
                            }
                        } finally {
                            pendingAcks.remove(id);
                        }
                    }
                    String host = getEffectiveHost();
                    if (!authRevoked && host.length() > 0 && isPaired() && !"usb".equals(connModePref)) {
                        String raw = httpRequest("http://" + host + ":" + httpPort + "/api/control", "POST", data.toString(), pairingKey, deviceId);
                        JSONObject jr = new JSONObject(raw);
                        ok = jr.optBoolean("ok", true);
                        msg = ok ? "OK" : jr.optString("error", "Command failed");
                    } else if (!authRevoked) {
                        ok = false;
                        msg = "PC offline";
                    }
                } catch (Exception e) {
                    String em = e.getMessage() != null ? e.getMessage() : "";
                    if (em.startsWith("HTTP 401") && isPaired()) {
                        markAuthRevoked("Device key revoked or rotated on PC.");
                        ok = false;
                        msg = "Re-pair required";
                    } else {
                        ok = false;
                        msg = "PC unreachable or timed out";
                    }
                }
                final boolean fOk = ok;
                final String fMsg = msg;
                if (cb != null) {
                    postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(fOk, fMsg); } });
                } else if (!fOk) {
                    toast(fMsg);
                }
            }
        });
    }

    public String getDocumentSyncStatus(String document) {
        if (outbox.hasConflict(document)) return "Conflict";
        if (outbox.hasPending(document)) return isConnected() ? "Syncing" : "Saved locally";
        return isConnected() ? "Synced" : "Offline";
    }

    private void flushPendingOfflineChanges() {
        if (authRevoked || outbox.getPendingCount() == 0) return;
        flushRequested.set(true);
        if (!flushingOutbox.compareAndSet(false, true)) return;
        final int lGen = lifecycleGen.get();
        boolean submitted = submitNet(new Runnable() {
            @Override
            public void run() {
                try {
                    while (running && !authRevoked && lGen == lifecycleGen.get()) {
                        flushRequested.set(false);
                        OutboxStore.MutationRecord rec = outbox.peekNextReady(System.currentTimeMillis());
                        if (rec == null) {
                            if (flushRequested.get()) continue;
                            break;
                        }
                        if (!isConnected() && getEffectiveHost().length() == 0) break;
                        outbox.markInFlight(rec.mutationId);
                        boolean progressed = sendOutboxRecord(rec);
                        if (!progressed && !flushRequested.get()) break;
                    }
                } finally {
                    flushingOutbox.set(false);
                }
                notifyState("outbox");
                if (running && !authRevoked && lGen == lifecycleGen.get()
                    && flushRequested.get() && outbox.peekNextReady(System.currentTimeMillis()) != null) {
                    flushPendingOfflineChanges();
                }
            }
        });
        if (!submitted) flushingOutbox.set(false);
    }

    private boolean sendOutboxRecord(OutboxStore.MutationRecord rec) {
        if (authRevoked) return false;
        try {
            JSONObject payloadObj = new JSONObject(rec.payload);
            if (activeOut != null) {
                int id = msgSeq.getAndIncrement();
                AckWaiter aw = new AckWaiter(rec.mutationId, rec.document);
                pendingAcks.put(id, aw);
                JSONObject pkt = new JSONObject();
                pkt.put("id", id);
                pkt.put("mutationId", rec.mutationId);
                pkt.put("baseRevision", rec.baseRevision);
                if (OutboxStore.DOC_NOTES.equals(rec.document)) {
                    pkt.put("type", "notes");
                    pkt.put("text", payloadObj.optString("text", ""));
                } else if (OutboxStore.DOC_FOCUS.equals(rec.document)) {
                    pkt.put("type", "focus");
                    pkt.put("data", payloadObj);
                } else {
                    pkt.put("type", "productivity");
                    pkt.put("data", payloadObj);
                }
                try {
                    if (sendTcpLine(pkt)) {
                        long deadline = System.currentTimeMillis() + 4500L;
                        synchronized (aw) {
                            while (!aw.done) {
                                long rem = deadline - System.currentTimeMillis();
                                if (rem <= 0) break;
                                aw.wait(rem);
                            }
                        }
                        if (aw.resp != null) {
                            return processMutationAck(rec, aw.resp);
                        }
                        if (activeOut == null) {
                            // closeSocket already invoked outbox.onTransportDropped; don't overwrite attempts
                            return false;
                        }
                        outbox.onFailure(rec.mutationId, "Ack timeout", System.currentTimeMillis(), System.nanoTime());
                        return false;
                    }
                } finally {
                    pendingAcks.remove(id);
                }
            }
            String host = getEffectiveHost();
            if (!authRevoked && !"usb".equals(connModePref) && host.length() > 0 && isPaired()) {
                payloadObj.put("mutationId", rec.mutationId);
                payloadObj.put("baseRevision", rec.baseRevision);
                String ep = OutboxStore.DOC_NOTES.equals(rec.document) ? "/api/notes"
                    : (OutboxStore.DOC_FOCUS.equals(rec.document) ? "/api/focus" : "/api/productivity");
                try {
                    String raw = httpRequest("http://" + host + ":" + httpPort + ep, "POST", payloadObj.toString(), pairingKey, deviceId);
                    JSONObject jr = new JSONObject(raw);
                    return processMutationAck(rec, jr);
                } catch (Exception httpEx) {
                    String em = httpEx.getMessage() != null ? httpEx.getMessage() : "";
                    if (em.startsWith("HTTP 409:")) {
                        String body = em.substring(9).trim();
                        JSONObject cj = new JSONObject(body);
                        return processMutationAck(rec, cj);
                    }
                    if (em.startsWith("HTTP 401")) {
                        markAuthRevoked("Device key revoked or rotated on PC. Local edits preserved.");
                        return false;
                    }
                    outbox.onFailure(rec.mutationId, "HTTP failed", System.currentTimeMillis(), System.nanoTime());
                    return false;
                }
            }
            outbox.onFailure(rec.mutationId, "Offline", System.currentTimeMillis(), System.nanoTime());
            return false;
        } catch (Exception e) {
            outbox.onFailure(rec.mutationId, "Send error", System.currentTimeMillis(), System.nanoTime());
            return false;
        }
    }

    private boolean processMutationAck(OutboxStore.MutationRecord rec, JSONObject resp) {
        String respMid = resp.optString("mutationId", "");
        String respDoc = resp.optString("document", "");
        if (respMid.length() > 0 && !rec.mutationId.equals(respMid)) {
            outbox.onFailure(rec.mutationId, "Mismatched ack mutationId", System.currentTimeMillis(), System.nanoTime());
            return false;
        }
        if (respDoc.length() > 0 && !rec.document.equals(respDoc)) {
            outbox.onFailure(rec.mutationId, "Mismatched ack document", System.currentTimeMillis(), System.nanoTime());
            return false;
        }
        if (resp.optBoolean("conflict", false)) {
            long srvRev = resp.optLong("revision", rec.baseRevision);
            JSONObject srvDoc = resp.optJSONObject("serverDocument");
            outbox.onConflict(rec.mutationId, rec.document, srvRev, srvDoc != null ? srvDoc.toString() : "{}");
            notifyState("conflict");
            return true; // continue with other documents if any
        }
        if (resp.optBoolean("ok", false)) {
            long newRev = resp.has("revision") ? resp.optLong("revision", rec.baseRevision + 1L) : (rec.baseRevision + 1L);
            outbox.onAck(rec.mutationId, rec.document, newRev);
            return true;
        }
        outbox.onFailure(rec.mutationId, safeOptStr(resp, "error", "Rejected"), System.currentTimeMillis(), System.nanoTime());
        return false;
    }

    public void resolveConflictKeepTablet(String document) {
        OutboxStore.MutationRecord rec = outbox.resolveKeepTablet(document, System.currentTimeMillis());
        if (rec != null) {
            try {
                JSONObject o = new JSONObject(rec.payload);
                if (OutboxStore.DOC_NOTES.equals(document)) {
                    noteText = o.optString("text", noteText);
                    prefs.edit().putString("note_text", noteText).apply();
                } else if (OutboxStore.DOC_PRODUCTIVITY.equals(document) && o.optJSONArray("todos") != null) {
                    todos = o.optJSONArray("todos");
                    prefs.edit().putString("todos_json", todos.toString()).apply();
                } else if (OutboxStore.DOC_FOCUS.equals(document)) {
                    focusDuration = o.optLong("duration", focusDuration);
                    focusLeft = o.optLong("left", focusLeft);
                    focusEndMs = o.optLong("end", focusEndMs);
                    focusUpdatedMs = System.currentTimeMillis();
                    prefs.edit()
                        .putLong("focus_dur", focusDuration).putLong("focus_left", focusLeft)
                        .putLong("focus_end", focusEndMs).putLong("focus_updated", focusUpdatedMs)
                        .apply();
                }
            } catch (Exception ignored) {}
            flushPendingOfflineChanges();
        }
        notifyState(OutboxStore.DOC_NOTES.equals(document) ? "note" : (OutboxStore.DOC_FOCUS.equals(document) ? "focus" : "all"));
    }

    public void resolveConflictKeepPc(String document) {
        String srvJson = outbox.resolveKeepServer(document);
        if (srvJson != null) {
            try {
                JSONObject o = new JSONObject(srvJson);
                if (OutboxStore.DOC_NOTES.equals(document)) {
                    noteText = o.optString("text", "");
                    prefs.edit().putString("note_text", noteText).apply();
                    notifyState("note");
                } else if (OutboxStore.DOC_PRODUCTIVITY.equals(document) && o.optJSONArray("todos") != null) {
                    todos = o.optJSONArray("todos");
                    prefs.edit().putString("todos_json", todos.toString()).apply();
                    notifyState("all");
                } else if (OutboxStore.DOC_FOCUS.equals(document)) {
                    applyFocus(o, true);
                    notifyState("focus");
                }
            } catch (Exception ignored) {}
        }
    }

    public void resolveConflictMerge(String document, String mergedTextOrJson) {
        try {
            String payloadJson;
            if (OutboxStore.DOC_NOTES.equals(document)) {
                noteText = mergedTextOrJson;
                prefs.edit().putString("note_text", noteText).apply();
                JSONObject d = new JSONObject();
                d.put("text", noteText);
                payloadJson = d.toString();
            } else if (OutboxStore.DOC_PRODUCTIVITY.equals(document)) {
                JSONObject o = new JSONObject(mergedTextOrJson);
                if (o.optJSONArray("todos") != null) {
                    todos = o.optJSONArray("todos");
                    prefs.edit().putString("todos_json", todos.toString()).apply();
                }
                payloadJson = o.toString();
            } else {
                JSONObject o = new JSONObject(mergedTextOrJson);
                focusDuration = o.optLong("duration", focusDuration);
                focusLeft = o.optLong("left", focusLeft);
                focusEndMs = o.optLong("end", focusEndMs);
                focusUpdatedMs = System.currentTimeMillis();
                prefs.edit()
                    .putLong("focus_dur", focusDuration).putLong("focus_left", focusLeft)
                    .putLong("focus_end", focusEndMs).putLong("focus_updated", focusUpdatedMs)
                    .apply();
                payloadJson = o.toString();
            }
            outbox.resolveWithMerged(document, payloadJson, System.currentTimeMillis());
            flushPendingOfflineChanges();
            notifyState(OutboxStore.DOC_NOTES.equals(document) ? "note" : (OutboxStore.DOC_FOCUS.equals(document) ? "focus" : "all"));
        } catch (Exception ignored) {}
    }

    public void saveFocusRemote(long dur, long left, long endMs) {
        focusDuration = dur;
        focusLeft = left;
        focusEndMs = endMs;
        focusUpdatedMs = System.currentTimeMillis();
        prefs.edit()
            .putLong("focus_dur", dur).putLong("focus_left", left)
            .putLong("focus_end", endMs).putLong("focus_updated", focusUpdatedMs)
            .apply();
        try {
            JSONObject d = new JSONObject();
            d.put("duration", focusDuration);
            d.put("left", focusLeft);
            d.put("end", focusEndMs);
            d.put("updated", focusUpdatedMs);
            outbox.enqueue(OutboxStore.DOC_FOCUS, d.toString(), System.currentTimeMillis());
            flushPendingOfflineChanges();
        } catch (Exception ignored) {
        }
    }

    public void saveNoteRemote(final String text) {
        noteText = text;
        prefs.edit().putString("note_text", text).apply();
        try {
            JSONObject d = new JSONObject();
            d.put("text", text);
            outbox.enqueue(OutboxStore.DOC_NOTES, d.toString(), System.currentTimeMillis());
            flushPendingOfflineChanges();
        } catch (Exception ignored) {
        }
    }

    public void saveProductivityRemote(final JSONArray nextTodos) {
        todos = nextTodos != null ? nextTodos : new JSONArray();
        prefs.edit().putString("todos_json", todos.toString()).apply();
        try {
            JSONObject d = new JSONObject();
            d.put("todos", todos);
            d.put("reminders", cachedReminders != null ? cachedReminders : new JSONArray());
            outbox.enqueue(OutboxStore.DOC_PRODUCTIVITY, d.toString(), System.currentTimeMillis());
            flushPendingOfflineChanges();
        } catch (Exception ignored) {
        }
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
                String raw = httpRequest("http://" + host + ":" + httpPort + path, "GET", null, pairingKey, deviceId);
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
        final int lGen = lifecycleGen.get();
        if (!forceRefresh) {
            final String cached = cache.readCachedLyrics(trackKey);
            if (cached != null) {
                try {
                    final JSONObject j = new JSONObject(cached);
                    j.put("fromCache", true);
                    postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(j); } });
                    return;
                } catch (Exception ignored) {}
            }
        }
        submitNet(new Runnable() {
            @Override
            public void run() {
                JSONObject res = new JSONObject();
                try {
                    JSONObject fetched = fetchJsonSmart("/api/lyrics");
                    if (fetched != null) {
                        String respKey = safeOptStr(fetched, "key", "");
                        if (respKey.length() == 0 || trackKey.equalsIgnoreCase(respKey)) {
                            res = fetched;
                            if (res.optBoolean("available", false)) {
                                cache.writeCachedLyrics(trackKey, res.toString());
                            }
                        } else {
                            res.put("providerError", "track_changed");
                        }
                    } else {
                        res.put("providerError", !isConnected() ? "offline" : "unavailable");
                    }
                } catch (Exception e) {
                    try { res.put("providerError", "error"); } catch (Exception ignored) {}
                }
                final JSONObject out = res;
                postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(out); } });
            }
        });
    }

    public void fetchWallpapersList(final DataCallback<JSONArray> cb) {
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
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
                postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(out); } });
            }
        });
    }

    public void syncAllPhotosToTablet(final DataCallback<String> cb) {
        syncAllPhotosToTablet(new CancelSignal(), new SyncProgressCallback() {
            @Override public void onProgress(int done, int total, String currentItem) {}
            @Override public void onFinished(boolean cancelled, String summary) { cb.onResult(summary); }
        });
    }

    public void syncAllPhotosToTablet(final CancelSignal cancel, final SyncProgressCallback cb) {
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
            @Override
            public void run() {
                List<String> targets = new ArrayList<String>();
                targets.add("/photo/background");
                targets.add("/photo/foreground");
                JSONArray alb = album;
                if (alb != null) {
                    for (int i = 0; i < alb.length(); i++) {
                        String u = alb.optString(i, "");
                        if (u.length() > 0) targets.add(u);
                    }
                }
                JSONArray wps = wallpapers;
                if (wps != null) {
                    for (int i = 0; i < wps.length(); i++) {
                        JSONObject o = wps.optJSONObject(i);
                        if (o != null) {
                            String u = o.optString("url", "");
                            if (u.length() > 0 && cache.readBundledAssetBytes(u) == null && !cache.hasCachedAsset(u)) {
                                targets.add(u);
                            }
                        }
                    }
                }
                int saved = 0;
                final int total = targets.size();
                for (int i = 0; i < total; i++) {
                    if ((cancel != null && cancel.isCancelled()) || lGen != lifecycleGen.get()) {
                        final String cMsg = "Sync cancelled (" + saved + " saved, prior photos preserved)";
                        postMain(lGen, new Runnable() { @Override public void run() { cb.onFinished(true, cMsg); } });
                        return;
                    }
                    final String u = targets.get(i);
                    final int stepDone = i;
                    postMain(lGen, new Runnable() { @Override public void run() { cb.onProgress(stepDone, total, u); } });
                    if (!cache.hasCachedAsset(u)) {
                        if (ensureBinaryCachedOnDisk(u, cancel)) saved++;
                    }
                }
                final String msg = "All photos ready on tablet (" + saved + " newly synced, " + cache.getSavedPhotoCount() + " personal saved)";
                postMain(lGen, new Runnable() { @Override public void run() { cb.onFinished(false, msg); } });
            }
        });
    }

    public void migrateFromCompanion(final DataCallback<Boolean> cb) {
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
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
                            JSONObject hor = st.optJSONObject("horoscope");
                            if (hor != null && hor.optString("sign", "").length() > 0) {
                                horoscopeSign = OfflineHoroscope.normalizeSign(hor.optString("sign"));
                                ed.putString("horoscope_sign", horoscopeSign);
                            }
                        }
                        if (j.has("note") && !outbox.hasPending(OutboxStore.DOC_NOTES) && !outbox.hasConflict(OutboxStore.DOC_NOTES)) {
                            noteText = j.optString("note", "");
                            ed.putString("note_text", noteText);
                        }
                        JSONObject f = j.optJSONObject("focus");
                        if (f != null && !outbox.hasPending(OutboxStore.DOC_FOCUS) && !outbox.hasConflict(OutboxStore.DOC_FOCUS)) applyFocus(f, false);
                        JSONObject revs = j.optJSONObject("revisions");
                        if (revs != null) {
                            if (!outbox.hasPending(OutboxStore.DOC_NOTES) && !outbox.hasConflict(OutboxStore.DOC_NOTES)) {
                                outbox.setRevision(OutboxStore.DOC_NOTES, revs.optLong("notes", outbox.getRevision(OutboxStore.DOC_NOTES)));
                            }
                            if (!outbox.hasPending(OutboxStore.DOC_PRODUCTIVITY) && !outbox.hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                                outbox.setRevision(OutboxStore.DOC_PRODUCTIVITY, revs.optLong("productivity", outbox.getRevision(OutboxStore.DOC_PRODUCTIVITY)));
                            }
                            if (!outbox.hasPending(OutboxStore.DOC_FOCUS) && !outbox.hasConflict(OutboxStore.DOC_FOCUS)) {
                                outbox.setRevision(OutboxStore.DOC_FOCUS, revs.optLong("focus", outbox.getRevision(OutboxStore.DOC_FOCUS)));
                            }
                        }
                        JSONObject prod = j.optJSONObject("productivity");
                        if (prod != null && prod.optJSONArray("todos") != null && !outbox.hasPending(OutboxStore.DOC_PRODUCTIVITY) && !outbox.hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                            todos = prod.optJSONArray("todos");
                            if (prod.optJSONArray("reminders") != null) cachedReminders = prod.optJSONArray("reminders");
                            ed.putString("todos_json", todos.toString()).putString("reminders_json", cachedReminders.toString());
                        }
                        if (j.optJSONArray("wallpapers") != null) {
                            wallpapers = mergeBundledCatalog(j.optJSONArray("wallpapers"));
                            ed.putString("wallpapers_json", wallpapers.toString());
                        }
                        ed.putBoolean("migrated_v2", true).apply();
                        ok = true;
                        notifyState("all");
                    }
                } catch (Exception ignored) {
                }
                final boolean res = ok;
                postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(res); } });
            }
        });
    }

    /** Streams binary over HTTP or chunked USB TCP directly to disk without large heap buffers. */
    public boolean ensureBinaryCachedOnDisk(String pathUrl, CancelSignal cancel) {
        if (cache.hasCachedAsset(pathUrl)) return true;
        if (cancel != null && cancel.isCancelled()) return false;
        if (!"usb".equals(connModePref)) {
            String host = getEffectiveHost();
            if (host.length() > 0) {
                HttpURLConnection c = null;
                File tmp = cache.getHttpTempFileForKey(pathUrl);
                File dest = cache.getTargetFileForKey(pathUrl);
                try {
                    if (tmp.getParentFile() != null && !tmp.getParentFile().exists()) tmp.getParentFile().mkdirs();
                    URL u = new URL("http://" + host + ":" + httpPort + pathUrl);
                    c = (HttpURLConnection) u.openConnection();
                    c.setConnectTimeout(4500);
                    c.setReadTimeout(8000);
                    if (isPaired() && !authRevoked) {
                        c.setRequestProperty("X-PhoneBox-Key", pairingKey);
                        if (deviceId != null && deviceId.length() > 0) c.setRequestProperty("X-PhoneBox-Device", deviceId);
                        String pathWithQuery = (u.getPath() != null && u.getPath().length() > 0 ? u.getPath() : "/")
                            + (u.getQuery() != null && u.getQuery().length() > 0 ? "?" + u.getQuery() : "");
                        String ts = String.valueOf(System.currentTimeMillis());
                        String nonce = SessionAuth.newNonce();
                        c.setRequestProperty("X-PhoneBox-Ts", ts);
                        c.setRequestProperty("X-PhoneBox-Nonce", nonce);
                        c.setRequestProperty("X-PhoneBox-Sig", SessionAuth.buildHttpSignature(pairingKey, "GET", pathWithQuery, ts, nonce, ""));
                    }
                    int code = c.getResponseCode();
                    if (code == 401 && isPaired()) {
                        markAuthRevoked("Device access revoked or key rotated on PC.");
                        return false;
                    }
                    if (code == 200) {
                        int contentLength = c.getContentLength();
                        if (contentLength > 16 * 1024 * 1024) return false;
                        InputStream is = c.getInputStream();
                        FileOutputStream fos = new FileOutputStream(tmp);
                        long total = 0L;
                        try {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = is.read(buf)) != -1) {
                                if (cancel != null && cancel.isCancelled()) {
                                    tmp.delete();
                                    return false;
                                }
                                total += n;
                                if (total > 16L * 1024L * 1024L) {
                                    tmp.delete();
                                    return false;
                                }
                                fos.write(buf, 0, n);
                            }
                            fos.flush();
                            fos.getFD().sync();
                        } finally {
                            is.close();
                            fos.close();
                        }
                        boolean moved = total > 0 && tmp.isFile() && (tmp.renameTo(dest) || (dest.exists() && dest.delete() && tmp.renameTo(dest)));
                        if (moved && dest.isFile() && dest.length() > 0) {
                            bytesRx += total;
                            cache.evictIfNeeded();
                            return true;
                        }
                    }
                } catch (Exception ignored) {
                    if (tmp.exists()) tmp.delete();
                } finally {
                    if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
                }
            }
        }
        return fetchChunkedViaTcp(pathUrl, cancel);
    }

    private boolean fetchChunkedViaTcp(String pathUrl, CancelSignal cancel) {
        if (activeOut == null) return false;
        int id = msgSeq.getAndIncrement();
        ChunkWaiter cw = new ChunkWaiter(pathUrl, cache);
        pendingChunks.put(id, cw);
        try {
            File partDefault = cache.getPartialFileForKey(pathUrl, "");
            long resumeOff = partDefault.isFile() ? partDefault.length() : 0L;
            JSONObject req = new JSONObject();
            req.put("type", "fetch");
            req.put("id", id);
            req.put("path", pathUrl);
            req.put("chunked", true);
            req.put("chunkSize", 49152);
            if (resumeOff > 0) req.put("offset", resumeOff);
            if (!sendTcpLine(req)) {
                pendingChunks.remove(id);
                return false;
            }
            long deadline = System.currentTimeMillis() + 30000L;
            synchronized (cw) {
                while (!cw.done && System.currentTimeMillis() < deadline) {
                    if (cancel != null && cancel.isCancelled()) {
                        JSONObject cPkt = new JSONObject();
                        cPkt.put("type", "fetch_cancel");
                        cPkt.put("id", id);
                        sendTcpLine(cPkt);
                        if (cw.session != null) cw.session.cancel(true);
                        pendingChunks.remove(id);
                        return false;
                    }
                    cw.wait(400L);
                }
                if (!cw.done && cw.session != null) cw.session.cancel(false);
                return cw.ok;
            }
        } catch (Exception e) {
            return false;
        } finally {
            pendingChunks.remove(id);
        }
    }

    public void loadBitmapAsync(final String pathUrl, final int maxW, final int maxH, final boolean rgb565, final DataCallback<android.graphics.Bitmap> cb) {
        android.graphics.Bitmap mem = cache.getMemoryBitmap(pathUrl + "@" + maxW + "x" + maxH + (rgb565 ? ":565" : ""));
        if (mem != null) {
            cb.onResult(mem);
            return;
        }
        final int lGen = lifecycleGen.get();
        submitBitmap(new Runnable() {
            @Override
            public void run() {
                android.graphics.Bitmap bmp = null;
                try {
                    bmp = cache.decodeExistingAsset(pathUrl, maxW, maxH, rgb565);
                    if (bmp == null && ensureBinaryCachedOnDisk(pathUrl, null)) {
                        bmp = cache.decodeExistingAsset(pathUrl, maxW, maxH, rgb565);
                    }
                } catch (Throwable ignored) {
                    bmp = null;
                }
                final android.graphics.Bitmap outBmp = bmp;
                postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(outBmp); } });
            }
        });
    }

    public static String httpRequest(String urlStr, String method, String jsonBody, String keyHeader) throws Exception {
        return httpRequest(urlStr, method, jsonBody, keyHeader, null);
    }

    public static String httpRequest(String urlStr, String method, String jsonBody, String keyHeader, String devId) throws Exception {
        URL u = new URL(urlStr);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            if (keyHeader != null && keyHeader.length() > 0) {
                c.setRequestProperty("X-PhoneBox-Key", keyHeader);
                if (devId != null && devId.length() > 0) c.setRequestProperty("X-PhoneBox-Device", devId);
                String pathWithQuery = (u.getPath() != null && u.getPath().length() > 0 ? u.getPath() : "/")
                    + (u.getQuery() != null && u.getQuery().length() > 0 ? "?" + u.getQuery() : "");
                String ts = String.valueOf(System.currentTimeMillis());
                String nonce = SessionAuth.newNonce();
                String sig = SessionAuth.buildHttpSignature(keyHeader, method, pathWithQuery, ts, nonce, jsonBody);
                c.setRequestProperty("X-PhoneBox-Ts", ts);
                c.setRequestProperty("X-PhoneBox-Nonce", nonce);
                c.setRequestProperty("X-PhoneBox-Sig", sig);
            }
            if (jsonBody != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                byte[] b = jsonBody.getBytes("UTF-8");
                OutputStream os = c.getOutputStream();
                try {
                    os.write(b);
                    os.flush();
                } finally {
                    os.close();
                }
            }
            int code = c.getResponseCode();
            InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (is != null) {
                try {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                } finally {
                    is.close();
                }
            }
            String resp = new String(bos.toByteArray(), "UTF-8");
            if (code >= 400) throw new Exception("HTTP " + code + ": " + resp);
            return resp;
        } finally {
            c.disconnect();
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    private void applyHoroscope(JSONObject h) {
        if (h == null || !h.optBoolean("available", false)) return;
        String s = OfflineHoroscope.normalizeSign(h.optString("sign", horoscopeSign));
        if (!s.equalsIgnoreCase(horoscopeSign)) return;
        horoscopeData = h;
        prefs.edit()
            .putString("horoscope_sign", horoscopeSign)
            .putString("horoscope_json", h.toString())
            .apply();
    }

    public boolean isHoroscopeRefreshOnCooldown() {
        return System.currentTimeMillis() - lastHoroscopeRefreshMs < 10000L;
    }

    public void loadHoroscope(final String signInput, final boolean force, final DataCallback<JSONObject> cb) {
        final String sign = OfflineHoroscope.normalizeSign(
            (signInput != null && signInput.trim().length() > 0) ? signInput : horoscopeSign
        );
        horoscopeSign = sign;
        prefs.edit().putString("horoscope_sign", sign).apply();
        final String todayKey = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
        if (!force && horoscopeData != null
            && OfflineHoroscope.shouldAcceptResponse(horoscopeData.optString("sign", ""), horoscopeData.optString("dateKey", ""), sign, todayKey)
            && "live".equals(horoscopeData.optString("source", ""))) {
            cb.onResult(horoscopeData);
            return;
        }
        if (force) {
            if (isHoroscopeRefreshOnCooldown()) {
                boolean match = horoscopeData != null
                    && OfflineHoroscope.shouldAcceptResponse(horoscopeData.optString("sign", ""), horoscopeData.optString("dateKey", ""), sign, todayKey);
                cb.onResult(match ? horoscopeData : buildOfflineHoroscope(sign, horoscopeBirthdate));
                return;
            }
            lastHoroscopeRefreshMs = System.currentTimeMillis();
        }
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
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
                                httpRequest("http://" + getEffectiveHost() + ":" + httpPort + "/api/horoscope", "POST", body.toString(), pairingKey, deviceId);
                            } catch (Exception ignored) {}
                        } else {
                            JSONObject pkt = new JSONObject();
                            pkt.put("type", "horoscope_sign");
                            pkt.put("id", msgSeq.getAndIncrement());
                            pkt.put("sign", sign);
                            sendTcpLine(pkt);
                        }
                    }
                } catch (Exception ignored) {}
                if (out == null || !out.optBoolean("available", false)) {
                    out = buildOfflineHoroscope(sign, horoscopeBirthdate);
                }
                final JSONObject finalOut = out;
                postMain(lGen, new Runnable() {
                    @Override public void run() {
                        String currentToday = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
                        if (OfflineHoroscope.shouldAcceptResponse(finalOut.optString("sign", sign), finalOut.optString("dateKey", todayKey), horoscopeSign, currentToday)) {
                            applyHoroscope(finalOut);
                            cb.onResult(finalOut);
                        } else {
                            cb.onResult(null);
                        }
                    }
                });
            }
        });
    }

    private final java.util.concurrent.ConcurrentHashMap<String, JSONObject> appleAlbumCache = new java.util.concurrent.ConcurrentHashMap<String, JSONObject>();

    public void fetchAppleLibrary(final boolean refresh, final DataCallback<JSONObject> cb) {
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
            @Override public void run() {
                JSONObject out = null;
                try {
                    if (isPaired() && getEffectiveHost().length() > 0) {
                        out = fetchJsonSmart(refresh ? "/api/apple/library?refresh=1" : "/api/apple/library");
                        if (out != null && out.has("artists")) {
                            prefs.edit().putString("apple_lib_json", out.toString()).apply();
                        }
                    }
                } catch (Exception ignored) {}
                if (out == null) {
                    try {
                        String cached = prefs.getString("apple_lib_json", "");
                        if (cached.length() > 0) out = new JSONObject(cached);
                    } catch (Exception ignored) {}
                }
                final JSONObject res = out;
                postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(res); } });
            }
        });
    }

    public void fetchAppleAlbumTracks(final String collectionId, final boolean refresh, final DataCallback<JSONObject> cb) {
        if (collectionId == null || collectionId.trim().length() == 0) {
            cb.onResult(null);
            return;
        }
        final String cid = collectionId.trim();
        if (!refresh) {
            final JSONObject mem = appleAlbumCache.get(cid);
            if (mem != null) {
                cb.onResult(mem);
                return;
            }
        }
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
            @Override public void run() {
                JSONObject out = null;
                try {
                    if (isPaired() && getEffectiveHost().length() > 0) {
                        String path = "/api/apple/album?id=" + java.net.URLEncoder.encode(cid, "UTF-8") + (refresh ? "&refresh=1" : "");
                        out = fetchJsonSmart(path);
                        if (out != null && out.optBoolean("ok", false)) {
                            if (appleAlbumCache.size() >= 48) appleAlbumCache.clear();
                            appleAlbumCache.put(cid, out);
                        }
                    }
                } catch (Exception ignored) {}
                final JSONObject res = out;
                postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(res); } });
            }
        });
    }

    public void searchAppleCatalog(final String query, final DataCallback<JSONObject> cb) {
        final String q = query != null ? query.trim() : "";
        if (q.length() == 0) {
            cb.onResult(null);
            return;
        }
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
            @Override public void run() {
                JSONObject out = null;
                try {
                    if (isPaired() && getEffectiveHost().length() > 0) {
                        out = fetchJsonSmart("/api/apple/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"));
                    }
                } catch (Exception ignored) {}
                final JSONObject res = out;
                postMain(lGen, new Runnable() { @Override public void run() { cb.onResult(res); } });
            }
        });
    }

    public void updateFavoriteArtists(final String action, final String name, final DataCallback<JSONObject> cb) {
        final int lGen = lifecycleGen.get();
        submitNet(new Runnable() {
            @Override public void run() {
                JSONObject res = null;
                try {
                    if (activeOut != null && !authRevoked && isPaired()) {
                        int id = msgSeq.getAndIncrement();
                        AckWaiter aw = new AckWaiter(null, null);
                        pendingAcks.put(id, aw);
                        JSONObject pkt = new JSONObject();
                        pkt.put("type", "apple_favorites");
                        pkt.put("id", id);
                        pkt.put("action", action);
                        pkt.put("name", name);
                        try {
                            if (sendTcpLine(pkt)) {
                                long deadline = System.currentTimeMillis() + 4500L;
                                synchronized (aw) {
                                    while (!aw.done) {
                                        long rem = deadline - System.currentTimeMillis();
                                        if (rem <= 0) break;
                                        aw.wait(rem);
                                    }
                                }
                                if (aw.resp != null) res = aw.resp.optJSONObject("res");
                            }
                        } finally {
                            pendingAcks.remove(id);
                        }
                    }
                    String host = getEffectiveHost();
                    if (res == null && !"usb".equals(connModePref) && !authRevoked && host.length() > 0 && isPaired()) {
                        JSONObject body = new JSONObject();
                        body.put("action", action);
                        body.put("name", name);
                        String raw = httpRequest("http://" + host + ":" + httpPort + "/api/apple/favorites", "POST", body.toString(), pairingKey, deviceId);
                        res = new JSONObject(raw);
                    }
                } catch (Exception ignored) {}
                final JSONObject out = res;
                postMain(lGen, new Runnable() { @Override public void run() { if (cb != null) cb.onResult(out); } });
            }
        });
    }

    public void openInAppleMusic(final String appleUrl, final String label) {
        if (appleUrl == null || appleUrl.trim().length() == 0) return;
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("kind", "apple_music");
            cmd.put("action", "open");
            cmd.put("url", appleUrl.trim());
            sendControl(cmd, new ControlCallback() {
                @Override public void onResult(boolean ok, String msg) {
                    toast(ok ? ("Opening " + (label != null && label.length() > 0 ? label : "in Apple Music") + " on PC") : msg);
                }
            });
        } catch (Exception ignored) {}
    }

    public static JSONObject buildOfflineHoroscope(String sign, String birthdate) {
        OfflineHoroscope.Reading r = OfflineHoroscope.generate(sign, birthdate, System.currentTimeMillis());
        JSONObject o = new JSONObject();
        try {
            o.put("available", true);
            o.put("sign", r.sign);
            o.put("name", r.name);
            o.put("symbol", r.symbol);
            o.put("dates", r.dates);
            o.put("element", r.element);
            o.put("planet", r.planet);
            o.put("birthdate", r.birthdate);
            o.put("dateKey", r.dateKey);
            o.put("date", r.dateFormatted);
            o.put("horoscope", r.horoscope);
            o.put("love", r.love);
            o.put("career", r.career);
            o.put("wellness", r.wellness);
            o.put("luckyNumber", r.luckyNumber);
            o.put("luckyColor", r.luckyColor);
            o.put("mood", r.mood);
            o.put("source", r.source);
        } catch (Exception ignored) {}
        return o;
    }
}
