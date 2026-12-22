package com.phonebox.lite;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure native Android Canvas renderer (API 17+) for all 16 PhoneBox clock faces.
 * Portrait-aware coordinates, zero per-frame allocations inside onDraw,
 * MotionPolicy FPS compliance, and semantic accessibility summaries.
 */
public final class ClockCanvasView extends View {
    public static final String[] FACES = {
        "orange", "green", "hub", "minimal", "cal", "liquid", "sky",
        "world", "blush", "modular", "playful", "nightface", "nightglass", "nightcurve",
        "kinetic", "matrix"
    };
    public static final String[] FACE_LABELS = {
        "Orange", "Analog", "Hub", "Minimal", "Calendar", "Glass", "Weather",
        "World", "Blush", "Modular", "Playful", "Night", "Night Glass", "Night Curve",
        "Kinetic", "Matrix"
    };

    private static final String[] WORLD_NAMES = {"New Delhi", "London", "Tokyo", "New York"};
    private static final String[] WORLD_TZ = {"Asia/Kolkata", "Europe/London", "Asia/Tokyo", "America/New_York"};
    private static final String[] HUB_TILES = {"Browser", "Files", "Calculator", "Notepad"};
    private static final String[] CAL_HDR = {"S", "M", "T", "W", "T", "F", "S"};
    private static final int[] LIQUID_STRIPE_COLS = {
        Color.parseColor("#0C1966"), Color.parseColor("#1D39BA"), Color.parseColor("#3556DE"),
        Color.parseColor("#576BF0"), Color.parseColor("#8874FF"), Color.parseColor("#B593FF"),
        Color.parseColor("#D4B8FF"), Color.parseColor("#9B86F5")
    };
    private static final int[][] KIN_GRADS = {
        {Color.parseColor("#1D84DF"), Color.parseColor("#6AC0FF")},
        {Color.parseColor("#0B2A4F"), Color.parseColor("#3596EE")},
        {Color.parseColor("#D6EAFF"), Color.parseColor("#3B9BF4")},
        {Color.parseColor("#1B7DD8"), Color.parseColor("#07162A")},
        {Color.parseColor("#54AFF8"), Color.parseColor("#DFF1FF")}
    };
    private static final String[] NUM_STRINGS = new String[60];
    static {
        for (int i = 0; i < 60; i++) {
            NUM_STRINGS[i] = i < 10 ? ("0" + i) : String.valueOf(i);
        }
    }

    public interface AccessibilityUpdateListener {
        void onClockSemanticChanged(String summary);
    }

    private final SyncEngine sync;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rf = new RectF();
    private final Path arcPath = new Path();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Typeface tfBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface tfNorm = Typeface.SANS_SERIF;
    private final Typeface tfLight = UiTokens.typefaceLight();
    private final SimpleDateFormat sdfDateLine = new SimpleDateFormat("EEE, MMM d", Locale.US);
    private final SimpleDateFormat sdfDow = new SimpleDateFormat("EEE d", Locale.US);
    private final SimpleDateFormat sdfHubDow = new SimpleDateFormat("EEE MMM", Locale.US);
    private final SimpleDateFormat sdfMonthYear = new SimpleDateFormat("MMMM yyyy", Locale.US);
    private final SimpleDateFormat sdfFullDow = new SimpleDateFormat("EEEE", Locale.US);
    private final Calendar cal = Calendar.getInstance();
    private final Calendar tmpCal = Calendar.getInstance();
    private final TimeZone[] worldZones = new TimeZone[4];
    private final Date reusableDate = new Date();

    private Shader orangeGrad, greenGrad, blushRad, hubGrad, liquidGrad, skyGrad, modGrad, ngGrad, ncGrad, ncTextGrad;
    private final Shader[] kinShaders = new Shader[5];
    private final Matrix kinMatrix = new Matrix();

    private String face = "orange";
    private boolean use24h = false;
    private Bitmap bgBitmap;
    private boolean running = false;
    private AccessibilityUpdateListener a11yListener;

    // Per-minute string cache so onDraw performs zero string/date allocations on animation ticks
    private long cachedMinuteKey = Long.MIN_VALUE;
    private boolean cached24hKey = false;
    private String cachedFaceKey = "";
    private String strCompact = "12:00";
    private String strFullTime = "12:00 PM";
    private String strHr = "12";
    private String strMin = "00";
    private String strAp = "PM";
    private String strDateLine = "";
    private String strDowCaps = "";
    private String strHubDow = "";
    private String strMonthYear = "";
    private String strFullDowCaps = "";
    private String strNightSub = "";
    private String strNightCurveBadge = "";
    private String strDateLineCaps = "";
    private String strDayOfMonth = "1";
    private int cachedCalStartCol = 0;
    private int cachedCalDaysIn = 30;
    private int cachedCalToday = 1;
    private String lastA11ySummary = "";

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            invalidate();
            long delay = MotionPolicy.clockFrameDelayMs(
                face, sync.getPerfMode(), sync.isReducedMotion(), sync.isLowBatteryEco(), System.currentTimeMillis()
            );
            handler.postDelayed(this, delay);
        }
    };

    public ClockCanvasView(Context ctx, SyncEngine sync) {
        super(ctx);
        this.sync = sync;
        this.face = sync.getPrefs().getString("clock_face", "orange");
        this.use24h = sync.getPrefs().getBoolean("time_24h", false);
        for (int i = 0; i < WORLD_TZ.length; i++) {
            worldZones[i] = TimeZone.getTimeZone(WORLD_TZ[i]);
        }
        UiTokens.setDecorative(this);
        updateLayerForFace();
    }

    public void setAccessibilityUpdateListener(AccessibilityUpdateListener l) {
        this.a11yListener = l;
    }

    private void updateLayerForFace() {
        // drawTextOnPath requires software layer on Android 4.2.2 (API 17)
        try {
            setLayerType("nightcurve".equals(face) ? View.LAYER_TYPE_SOFTWARE : View.LAYER_TYPE_NONE, null);
        } catch (Throwable ignored) {}
    }

    public String getFace() { return face; }
    public boolean is24h() { return use24h; }

    public String getFaceLabel() {
        for (int i = 0; i < FACES.length; i++) {
            if (FACES[i].equals(face)) return FACE_LABELS[i];
        }
        return "Clock";
    }

    public String getAccessibilitySummary() {
        ensureMinuteStrings(System.currentTimeMillis());
        return getFaceLabel() + " clock, " + strFullTime + ", " + strDateLine
            + (sync.isConnected() ? "" : ", PC offline");
    }

    public void setFace(String f) {
        this.face = f != null ? f : "orange";
        sync.getPrefs().edit().putString("clock_face", this.face).apply();
        updateLayerForFace();
        rescheduleTicker();
        invalidate();
        notifyA11yIfChanged(true);
    }

    public void set24h(boolean v) {
        this.use24h = v;
        cachedMinuteKey = Long.MIN_VALUE;
        sync.getPrefs().edit().putBoolean("time_24h", v).apply();
        invalidate();
        notifyA11yIfChanged(true);
    }

    public void setWallpaperBitmap(Bitmap bmp) {
        this.bgBitmap = bmp;
        invalidate();
    }

    public void setActive(boolean active) {
        if (active == running) return;
        running = active;
        handler.removeCallbacks(ticker);
        if (active) handler.post(ticker);
    }

    public void rescheduleTicker() {
        if (!running) return;
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    private void notifyA11yIfChanged(boolean force) {
        if (a11yListener == null) return;
        String next = getAccessibilitySummary();
        if (force || !next.equals(lastA11ySummary)) {
            lastA11ySummary = next;
            a11yListener.onClockSemanticChanged(next);
        }
    }

    private void ensureMinuteStrings(long nowMs) {
        long minKey = nowMs / 60000L;
        if (minKey == cachedMinuteKey && use24h == cached24hKey && face.equals(cachedFaceKey)) {
            cal.setTimeInMillis(nowMs);
            return;
        }
        cachedMinuteKey = minKey;
        cached24hKey = use24h;
        cachedFaceKey = face;

        cal.setTimeInMillis(nowMs);
        reusableDate.setTime(nowMs);
        int hr24 = cal.get(Calendar.HOUR_OF_DAY);
        int min = cal.get(Calendar.MINUTE);
        int hr12 = hr24 % 12;
        if (hr12 == 0) hr12 = 12;
        strAp = hr24 >= 12 ? "PM" : "AM";
        strHr = use24h ? pad2(hr24) : String.valueOf(hr12);
        strMin = pad2(min);
        strCompact = strHr + ":" + strMin;
        strFullTime = use24h ? strCompact : (strCompact + " " + strAp);
        strDateLine = sdfDateLine.format(reusableDate);
        strDowCaps = sdfDow.format(reusableDate).toUpperCase(Locale.US);
        strHubDow = sdfHubDow.format(reusableDate);
        strMonthYear = sdfMonthYear.format(reusableDate);
        strFullDowCaps = sdfFullDow.format(reusableDate).toUpperCase(Locale.US);
        strNightSub = (use24h ? "24H" : strAp) + "  •  " + strDateLine;
        strNightCurveBadge = use24h ? "NIGHT • 24H" : ("NIGHT • " + strAp);
        strDateLineCaps = strDateLine.toUpperCase(Locale.US);

        cachedCalToday = cal.get(Calendar.DAY_OF_MONTH);
        strDayOfMonth = String.valueOf(cachedCalToday);
        tmpCal.setTimeInMillis(nowMs);
        tmpCal.set(Calendar.DAY_OF_MONTH, 1);
        cachedCalStartCol = tmpCal.get(Calendar.DAY_OF_WEEK) - 1;
        cachedCalDaysIn = cal.getActualMaximum(Calendar.DAY_OF_MONTH);

        notifyA11yIfChanged(false);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        float rad = Math.min(w, h) * 0.42f;
        orangeGrad = new LinearGradient(0, 0, w, h, Color.parseColor("#ff7d46"), Color.parseColor("#d94b28"), Shader.TileMode.CLAMP);
        greenGrad = new LinearGradient(0, 0, w, h, Color.parseColor("#32da8e"), Color.parseColor("#24c77b"), Shader.TileMode.CLAMP);
        blushRad = new RadialGradient(w / 2f, h / 2f, rad, Color.argb(65, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP);
        hubGrad = new LinearGradient(0, 0, w, h, Color.parseColor("#8ba8c6"), Color.parseColor("#a7c0da"), Shader.TileMode.CLAMP);
        liquidGrad = new LinearGradient(0, 0, w, h, Color.parseColor("#c289e8"), Color.parseColor("#6290f6"), Shader.TileMode.CLAMP);
        skyGrad = new LinearGradient(0, 0, 0, h, Color.parseColor("#1e4e8c"), Color.parseColor("#0c1f3d"), Shader.TileMode.CLAMP);
        modGrad = new RadialGradient(w * 0.3f, h * 0.2f, Math.max(w, h) * 0.8f, Color.parseColor("#3c4ad8"), Color.parseColor("#090d28"), Shader.TileMode.CLAMP);
        ngGrad = new RadialGradient(w * 0.5f, h * 0.44f, Math.max(w, h) * 0.65f,
            new int[]{Color.parseColor("#260e16"), Color.parseColor("#06080f"), Color.parseColor("#010205")},
            new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP);
        ncGrad = new RadialGradient(w * 0.5f, h * 0.6f, Math.max(w, h) * 0.65f,
            new int[]{Color.parseColor("#1c1632"), Color.parseColor("#060812"), Color.BLACK},
            new float[]{0f, 0.64f, 1f}, Shader.TileMode.CLAMP);
        ncTextGrad = new LinearGradient(0, h * 0.28f, 0, h * 0.78f,
            new int[]{Color.argb(242, 255, 255, 255), Color.argb(220, 255, 212, 203), Color.argb(200, 255, 122, 112)},
            new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP);
        for (int ki = 0; ki < KIN_GRADS.length; ki++) {
            kinShaders[ki] = new LinearGradient(0, -h * 0.25f, 0, h + h * 0.25f, KIN_GRADS[ki][0], KIN_GRADS[ki][1], Shader.TileMode.CLAMP);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        setActive(false);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        long now = System.currentTimeMillis();
        ensureMinuteStrings(now);
        boolean portrait = ClockMetrics.isPortrait(w, h);
        boolean staticEco = sync.isEffectiveEco() || sync.isReducedMotion();

        if ("green".equals(face)) drawAnalogGreen(c, w, h, portrait, staticEco);
        else if ("hub".equals(face)) drawHub(c, w, h, portrait, staticEco);
        else if ("minimal".equals(face)) drawMinimal(c, w, h, portrait, staticEco, now);
        else if ("cal".equals(face)) drawCalendar(c, w, h, portrait);
        else if ("liquid".equals(face)) drawLiquid(c, w, h, portrait, staticEco, now);
        else if ("sky".equals(face)) drawWeatherClock(c, w, h, portrait);
        else if ("world".equals(face)) drawWorld(c, w, h, portrait, now);
        else if ("blush".equals(face)) drawBlush(c, w, h, portrait, staticEco);
        else if ("modular".equals(face)) drawModular(c, w, h, portrait);
        else if ("playful".equals(face)) drawPlayful(c, w, h, portrait);
        else if ("nightface".equals(face)) drawNight(c, w, h, portrait);
        else if ("nightglass".equals(face)) drawNightGlass(c, w, h, portrait, staticEco, now);
        else if ("nightcurve".equals(face)) drawNightCurve(c, w, h, portrait, staticEco, now);
        else if ("kinetic".equals(face)) drawKinetic(c, w, h, portrait, staticEco, now);
        else if ("matrix".equals(face)) drawMatrix(c, w, h, portrait, staticEco, now);
        else drawOrange(c, w, h, portrait);
    }

    private void drawOrange(Canvas c, int w, int h, boolean portrait) {
        p.setShader(orangeGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        p.setColor(Color.WHITE);
        p.setShadowLayer(4f, 0f, 1.5f, Color.argb(95, 0, 0, 0));
        p.setTypeface(tfBold);
        if (portrait) {
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(Math.max(18f, w * 0.042f));
            c.drawText(strDowCaps, w * 0.5f, h * 0.09f, p);
            p.setAlpha(240);
            c.drawText(sync.isConnected() ? "PC connected" : (sync.weatherAvailable ? sync.weatherCond : "Offline clock"), w * 0.5f, h * 0.135f, p);
            p.setAlpha(255);

            float sz = Math.min(w * 0.42f, h * 0.25f);
            p.setTextSize(sz);
            c.drawText(strHr, w * 0.5f, h * 0.42f, p);
            c.drawText(":" + strMin, w * 0.5f, h * 0.42f + sz * 0.88f, p);
            if (!use24h) {
                p.setTextSize(Math.max(18f, sz * 0.16f));
                p.setAlpha(215);
                c.drawText(strAp, w * 0.5f, h * 0.42f + sz * 1.10f, p);
                p.setAlpha(255);
            }
            p.setTextSize(Math.max(16f, w * 0.036f));
            c.drawText(formatFocusSub(), w * 0.5f, h * 0.88f, p);
        } else {
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(Math.min(h * 0.042f, 26f));
            c.drawText(strDowCaps, w * 0.04f, h * 0.09f, p);
            p.setAlpha(240);
            c.drawText(sync.isConnected() ? "PC connected" : (sync.weatherAvailable ? sync.weatherCond : "Offline clock"), w * 0.04f, h * 0.145f, p);
            c.drawText(formatFocusSub(), w * 0.04f, h * 0.90f, p);
            p.setAlpha(255);
            p.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);

            float sz = Math.min(h * 0.42f, w * 0.25f);
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTextSize(sz);
            c.drawText(strHr, w * 0.93f, h * 0.47f, p);
            c.drawText(":" + strMin, w * 0.93f, h * 0.47f + sz * 0.88f, p);
            if (!use24h) {
                p.setTextSize(sz * 0.16f);
                p.setAlpha(210);
                c.drawText(strAp, w * 0.93f, h * 0.47f + sz * 1.07f, p);
                p.setAlpha(255);
            }
        }
    }

    private void drawAnalogGreen(Canvas c, int w, int h, boolean portrait, boolean staticEco) {
        p.setShader(greenGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        float cx = w / 2f;
        float cy = portrait ? h * 0.48f : h / 2f;
        float rad = Math.min(w, h) * (portrait ? 0.43f : 0.44f);
        p.setColor(Color.parseColor("#050a07"));
        p.setTypeface(tfNorm);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(rad * 0.50f);
        Paint.FontMetrics fm = p.getFontMetrics();
        float midY = -(fm.ascent + fm.descent) / 2f;
        c.drawText("12", cx, cy - rad * 0.66f + midY, p);
        c.drawText("6", cx, cy + rad * 0.66f + midY, p);
        c.drawText("9", cx - rad * 0.68f, cy + midY, p);
        c.drawText("3", cx + rad * 0.68f, cy + midY, p);

        p.setTypeface(tfBold);
        p.setTextSize(Math.max(16f, Math.min(w, h) * 0.036f));
        if (portrait) {
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(strDowCaps, cx, h * 0.10f, p);
        } else {
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(strDowCaps, w * 0.04f, h * 0.91f, p);
        }
        drawClockHands(c, cx, cy, rad, Color.parseColor("#f4fff9"), Color.parseColor("#f4fff9"), Color.parseColor("#e8fff2"), Color.parseColor("#24c77b"), !staticEco && !sync.isReducedMotion());
    }

    private void drawBlush(Canvas c, int w, int h, boolean portrait, boolean staticEco) {
        c.drawColor(Color.parseColor("#d9bec4"));
        float cx = w / 2f, cy = portrait ? h * 0.48f : h / 2f;
        float rad = Math.min(w, h) * (portrait ? 0.40f : 0.42f);
        p.setShader(blushRad);
        c.drawCircle(cx, cy, rad, p);
        p.setShader(null);
        p.setTypeface(tfBold);
        p.setColor(Color.argb(185, 42, 18, 28));
        p.setTextSize(rad * 0.18f);
        p.setTextAlign(Paint.Align.CENTER);
        for (int n = 1; n <= 12; n++) {
            if (n <= 4 || n == 12) {
                double ang = Math.toRadians(n * 30 - 90);
                c.drawText(String.valueOf(n), cx + (float) Math.cos(ang) * rad * 0.8f, cy + (float) Math.sin(ang) * rad * 0.8f + rad * 0.06f, p);
            }
        }
        drawClockHands(c, cx, cy, rad, Color.parseColor("#4a1724"), Color.parseColor("#4a1724"), Color.parseColor("#eb3d7e"), Color.parseColor("#f7dee5"), !staticEco && !sync.isReducedMotion());
    }

    private void drawHub(Canvas c, int w, int h, boolean portrait, boolean staticEco) {
        p.setShader(hubGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setTypeface(tfBold);

        if (portrait) {
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(Color.parseColor("#102235"));
            p.setTextSize(Math.max(18f, w * 0.056f));
            c.drawText(strHubDow, w * 0.07f, h * 0.085f, p);
            p.setColor(Color.parseColor("#101215"));
            p.setTextSize(Math.min(w * 0.24f, h * 0.15f));
            c.drawText(strDayOfMonth, w * 0.07f, h * 0.24f, p);

            float dialR = Math.min(w, h) * 0.16f;
            float dcx = w * 0.72f, dcy = h * 0.16f;
            drawHubDial(c, dcx, dcy, dialR, !staticEco && !sync.isReducedMotion());

            float tx0 = w * 0.07f, ty0 = h * 0.34f;
            float gap = w * 0.03f, tw = (w * 0.86f - gap) / 2f, th = h * 0.11f;
            for (int i = 0; i < 4; i++) {
                int col = i % 2, row = i / 2;
                float x = tx0 + col * (tw + gap), y = ty0 + row * (th + gap * 0.7f);
                p.setColor(Color.argb(105, 255, 255, 255));
                rf.set(x, y, x + tw, y + th);
                c.drawRoundRect(rf, 18f, 18f, p);
                p.setColor(Color.parseColor("#203144"));
                p.setTextAlign(Paint.Align.LEFT);
                p.setTextSize(Math.max(15f, th * 0.28f));
                c.drawText(HUB_TILES[i], x + tw * 0.10f, y + th * 0.64f, p);
            }

            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(Color.parseColor("#102235"));
            p.setTextSize(Math.max(16f, w * 0.044f));
            c.drawText(sync.weatherAvailable ? sync.weatherCity : "Local Weather", w * 0.07f, h * 0.66f, p);
            p.setColor(Color.parseColor("#101215"));
            p.setTextSize(Math.min(w * 0.22f, h * 0.12f));
            c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", w * 0.07f, h * 0.78f, p);
            p.setTextSize(Math.max(15f, w * 0.040f));
            c.drawText(sync.weatherAvailable ? sync.weatherCond : (sync.isConnected() ? "Weather idle" : "PC offline"), w * 0.07f, h * 0.83f, p);
        } else {
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(Color.parseColor("#102235"));
            p.setTextSize(h * 0.056f);
            c.drawText(strHubDow, w * 0.06f, h * 0.115f, p);
            p.setColor(Color.parseColor("#101215"));
            p.setTextSize(h * 0.24f);
            c.drawText(strDayOfMonth, w * 0.06f, h * 0.405f, p);

            float dialR = Math.min(w, h) * 0.17f;
            drawHubDial(c, w * 0.72f, h * 0.26f, dialR, !staticEco && !sync.isReducedMotion());

            float tx0 = w * 0.06f, ty0 = h * 0.54f;
            float tw = w * 0.20f, th = h * 0.17f, gap = w * 0.015f;
            for (int i = 0; i < 4; i++) {
                int col = i % 2, row = i / 2;
                float x = tx0 + col * (tw + gap), y = ty0 + row * (th + gap);
                p.setColor(Color.argb(92, 255, 255, 255));
                rf.set(x, y, x + tw, y + th);
                c.drawRoundRect(rf, 18f, 18f, p);
                p.setColor(Color.parseColor("#203144"));
                p.setTextSize(Math.max(13f, h * 0.030f));
                c.drawText(HUB_TILES[i], x + tw * 0.12f, y + th * 0.72f, p);
            }

            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(Color.parseColor("#102235"));
            p.setTextSize(h * 0.045f);
            c.drawText(sync.weatherAvailable ? sync.weatherCity : "Local Weather", w * 0.56f, h * 0.58f, p);
            p.setColor(Color.parseColor("#101215"));
            p.setTextSize(h * 0.20f);
            c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", w * 0.56f, h * 0.77f, p);
            p.setTextSize(h * 0.042f);
            c.drawText(sync.weatherAvailable ? sync.weatherCond : (sync.isConnected() ? "Weather idle" : "PC offline"), w * 0.56f, h * 0.85f, p);
        }
    }

    private void drawHubDial(Canvas c, float dcx, float dcy, float dialR, boolean showSec) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.5f);
        p.setColor(Color.argb(120, 16, 18, 21));
        c.drawCircle(dcx, dcy, dialR, p);
        for (int t = 0; t < 12; t++) {
            double ang = Math.toRadians(t * 30 - 90);
            c.drawLine(
                dcx + (float) Math.cos(ang) * dialR * 0.85f,
                dcy + (float) Math.sin(ang) * dialR * 0.85f,
                dcx + (float) Math.cos(ang) * dialR * 0.96f,
                dcy + (float) Math.sin(ang) * dialR * 0.96f,
                p
            );
        }
        p.setStyle(Paint.Style.FILL);
        drawClockHands(c, dcx, dcy, dialR, Color.parseColor("#101215"), Color.parseColor("#101215"), Color.WHITE, Color.parseColor("#a7c0da"), showSec);
    }

    private void drawMinimal(Canvas c, int w, int h, boolean portrait, boolean staticEco, long nowMs) {
        c.drawColor(Color.parseColor("#0D1017"));
        double pt = staticEco ? 0.35 : ((nowMs * 0.00055) % 1.0);
        p.setStyle(Paint.Style.STROKE);
        float maxR = Math.max(w, h) * (portrait ? 0.48f : 0.56f);
        for (int r = 0; r < 4; r++) {
            float phase = (float) ((pt + r * 0.25) % 1.0);
            float rad = maxR * (0.18f + 0.82f * phase);
            int alpha = Math.max(0, Math.round(74f * (1f - phase)));
            p.setColor(Color.argb(alpha, 100, 216, 255));
            p.setStrokeWidth(Math.max(2f, 9f * phase));
            c.drawCircle(w * 0.5f, h * 0.48f, rad, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(UiTokens.TEXT_PRIMARY);
        p.setTypeface(tfLight);
        p.setTextAlign(Paint.Align.CENTER);
        float sz = portrait ? Math.min(w * 0.21f, h * 0.16f) : Math.min(h * 0.30f, w * 0.17f);
        p.setTextSize(sz);
        c.drawText(strFullTime, w / 2f, h * 0.51f, p);
        p.setColor(UiTokens.TEXT_SECONDARY);
        p.setTextSize(Math.max(15f, Math.min(w, h) * 0.042f));
        String meta = sync.weatherAvailable
            ? (strDateLine + "  •  " + sync.weatherTemp + "° " + sync.weatherCond)
            : (strDateLine + (sync.isConnected() ? "" : "  •  PC offline"));
        c.drawText(meta, w / 2f, h * (portrait ? 0.59f : 0.63f), p);
    }

    private void drawCalendar(Canvas c, int w, int h, boolean portrait) {
        c.drawColor(Color.parseColor("#f6f7f9"));
        p.setTypeface(tfBold);
        p.setColor(Color.parseColor("#d92f22"));
        p.setTextSize(Math.max(18f, portrait ? w * 0.055f : h * 0.06f));
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(strMonthYear, w * 0.05f, h * (portrait ? 0.09f : 0.11f), p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(strFullTime, w - UiTokens.dp(getContext(), 104), h * (portrait ? 0.09f : 0.11f), p);

        float left = w * 0.05f;
        float colW = (w * 0.90f) / 7f;
        float top = h * (portrait ? 0.16f : 0.19f);
        float gridH = h * (portrait ? 0.64f : 0.68f);
        float rowH = gridH / 7f;

        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(Math.max(14f, Math.min(colW, rowH) * 0.34f));
        p.setColor(Color.parseColor("#4a5363"));
        for (int i = 0; i < 7; i++) {
            c.drawText(CAL_HDR[i], left + (i + 0.5f) * colW, top, p);
        }

        p.setTextSize(Math.max(15f, Math.min(colW, rowH) * 0.42f));
        for (int d = 1; d <= cachedCalDaysIn; d++) {
            int idx = cachedCalStartCol + d - 1;
            int r = idx / 7 + 1, col = idx % 7;
            float cx = left + (col + 0.5f) * colW;
            float cy = top + r * rowH;
            if (d == cachedCalToday) {
                p.setColor(Color.parseColor("#d92f22"));
                float bw = Math.max(colW * 0.72f, 44f);
                float bh = Math.max(rowH * 0.74f, 44f);
                rf.set(cx - bw / 2f, cy - bh * 0.60f, cx + bw / 2f, cy + bh * 0.40f);
                c.drawRoundRect(rf, 14f, 14f, p);
                p.setColor(Color.WHITE);
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText(String.valueOf(d), cx, rf.centerY() - (fm.ascent + fm.descent) / 2f, p);
            } else {
                p.setColor(Color.parseColor("#1848bd"));
                c.drawText(String.valueOf(d), cx, cy, p);
            }
        }
    }

    private void drawLiquid(Canvas c, int w, int h, boolean portrait, boolean staticEco, long nowMs) {
        p.setShader(liquidGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        if (bgBitmap != null && !bgBitmap.isRecycled()) {
            drawBitmapCover(c, bgBitmap, w, h, 165);
        }
        double tt = staticEco ? 0.8 : (nowMs * 0.0011);
        int cols = portrait ? 6 : 8;
        float colW = (float) w / cols;
        float wavePos = (float) (0.5 + 0.5 * Math.sin(tt * 0.7)) * w;
        for (int i = 0; i < cols; i++) {
            float x0 = i * colW, x1 = x0 + colW;
            float dist = Math.abs((x0 + colW * 0.5f) - wavePos) / (w * 0.55f);
            float lum = Math.max(0f, 1f - dist);
            p.setColor(LIQUID_STRIPE_COLS[i % LIQUID_STRIPE_COLS.length]);
            p.setAlpha(175 + Math.round(65f * lum));
            c.drawRect(x0, 0, x1, h, p);
            p.setColor(Color.argb(38 + Math.round(45f * lum), 255, 255, 255));
            c.drawRect(x0, 0, x0 + 2f, h, p);
        }
        p.setAlpha(255);
        p.setColor(Color.argb(242, 255, 255, 255));
        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        float sz = portrait ? Math.min(w * 0.36f, h * 0.25f) : Math.min(h * 0.34f, w * 0.26f);
        p.setTextSize(sz);
        c.drawText(strHr, w / 2f, h * 0.43f, p);
        c.drawText(strMin, w / 2f, h * 0.43f + sz * 0.86f, p);
        if (!use24h) {
            p.setTextSize(Math.max(18f, sz * 0.17f));
            c.drawText(strAp, w / 2f, h * 0.43f + sz * 1.07f, p);
        }
    }

    private void drawWeatherClock(Canvas c, int w, int h, boolean portrait) {
        p.setShader(skyGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        if (bgBitmap != null && !bgBitmap.isRecycled()) {
            drawBitmapCover(c, bgBitmap, w, h, 180);
        }
        p.setColor(Color.WHITE);
        p.setTypeface(tfBold);
        float titleSz = portrait ? Math.max(18f, w * 0.048f) : h * 0.052f;
        p.setTextSize(titleSz);
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(sync.weatherAvailable ? sync.weatherCond : "Weather", w * 0.06f, h * (portrait ? 0.09f : 0.11f), p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(strFullTime, w - UiTokens.dp(getContext(), 104), h * (portrait ? 0.09f : 0.11f), p);

        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(tfLight);
        p.setTextSize(portrait ? Math.min(w * 0.28f, 148f) : Math.min(h * 0.28f, 160f));
        c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", w * 0.06f, h * (portrait ? 0.34f : 0.44f), p);
        p.setTextSize(portrait ? Math.max(18f, w * 0.044f) : h * 0.044f);
        p.setTypeface(tfBold);
        String cityLabel = sync.weatherAvailable
            ? (sync.weatherCity.toUpperCase(Locale.US) + (sync.isConnected() ? "" : " · CACHED"))
            : (sync.isConnected() ? "SET CITY IN SETUP" : "PC OFFLINE");
        c.drawText(cityLabel, w * 0.06f, h * (portrait ? 0.42f : 0.53f), p);

        p.setColor(Color.argb(215, 255, 255, 255));
        p.setTextSize(portrait ? Math.max(15f, w * 0.036f) : Math.max(16f, h * 0.036f));
        String hl = "H/L: " + (sync.weatherAvailable ? (sync.weatherHigh + "°/" + sync.weatherLow + "°") : "--");
        String wd = "WIND: " + (sync.weatherAvailable ? sync.weatherWind + " km/h" : "--");
        String hm = "HUM: " + (sync.weatherAvailable ? sync.weatherHumidity + "%" : "--");
        String ss = "SUNSET: " + sync.weatherSunset;
        if (portrait) {
            c.drawText(hl, w * 0.06f, h * 0.65f, p);
            c.drawText(wd, w * 0.52f, h * 0.65f, p);
            c.drawText(hm, w * 0.06f, h * 0.72f, p);
            c.drawText(ss, w * 0.52f, h * 0.72f, p);
        } else {
            float y = h * 0.80f;
            c.drawText(hl, w * 0.06f, y, p);
            c.drawText(wd, w * 0.29f, y, p);
            c.drawText(hm, w * 0.55f, y, p);
            c.drawText(ss, w * 0.76f, y, p);
        }
    }

    private void drawWorld(Canvas c, int w, int h, boolean portrait, long nowMs) {
        c.drawColor(UiTokens.BASE_INK);
        float gap = portrait ? 14f : 18f;
        float padH = portrait ? 18f : 18f;
        float topInset = portrait ? h * 0.04f : h * 0.05f;
        float botInset = portrait ? h * 0.14f : h * 0.12f;

        for (int i = 0; i < 4; i++) {
            float[] b = ClockMetrics.worldCardBounds(i, w, h, padH, topInset, botInset, gap);
            float left = b[0], top = b[1], right = b[2], bottom = b[3];
            float cw = right - left, ch = bottom - top;
            p.setColor(UiTokens.RAISED_INK);
            rf.set(left, top, right, bottom);
            c.drawRoundRect(rf, 22f, 22f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(UiTokens.HAIRLINE_14);
            c.drawRoundRect(rf, 22f, 22f, p);
            p.setStyle(Paint.Style.FILL);

            tmpCal.setTimeZone(worldZones[i]);
            tmpCal.setTimeInMillis(nowMs);
            int zh = tmpCal.get(Calendar.HOUR_OF_DAY), zm = tmpCal.get(Calendar.MINUTE);
            String tStr = use24h
                ? (pad2(zh) + ":" + pad2(zm))
                : ((zh % 12 == 0 ? 12 : zh % 12) + ":" + pad2(zm) + (zh >= 12 ? " PM" : " AM"));

            if (portrait) {
                p.setTextAlign(Paint.Align.LEFT);
                p.setTypeface(tfBold);
                p.setColor(UiTokens.TEXT_PRIMARY);
                p.setTextSize(Math.max(16f, ch * 0.22f));
                c.drawText(WORLD_NAMES[i], left + 22f, top + ch * 0.44f, p);
                p.setTypeface(tfNorm);
                p.setColor(UiTokens.TEXT_SECONDARY);
                p.setTextSize(Math.max(13f, ch * 0.16f));
                c.drawText((zh >= 20 || zh < 6) ? "Night" : "Day", left + 22f, top + ch * 0.72f, p);
                p.setTypeface(tfBold);
                p.setTextAlign(Paint.Align.RIGHT);
                p.setColor(UiTokens.TEXT_PRIMARY);
                p.setTextSize(Math.min(cw * 0.18f, ch * 0.36f));
                c.drawText(tStr, right - 22f, top + ch * 0.62f, p);
            } else {
                p.setTextAlign(Paint.Align.LEFT);
                p.setTypeface(tfBold);
                p.setColor(UiTokens.TEXT_PRIMARY);
                p.setTextSize(Math.max(15f, ch * 0.14f));
                c.drawText(WORLD_NAMES[i], left + 22f, top + ch * 0.28f, p);
                p.setTextSize(ch * 0.30f);
                c.drawText(tStr, left + 22f, top + ch * 0.64f, p);
                p.setTypeface(tfNorm);
                p.setColor(UiTokens.TEXT_SECONDARY);
                p.setTextSize(Math.max(13f, ch * 0.11f));
                c.drawText((zh >= 20 || zh < 6) ? "Night" : "Day", left + 22f, top + ch * 0.83f, p);
            }
        }
    }

    private void drawModular(Canvas c, int w, int h, boolean portrait) {
        p.setShader(modGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        String mediaLine = sync.isConnected()
            ? (sync.mediaAvailable ? ("♪ " + sync.mediaTitle + (sync.mediaArtist.length() > 0 ? " — " + sync.mediaArtist : "")) : "No active session")
            : "Connect PC to control media";
        if (mediaLine.length() > 42) mediaLine = mediaLine.substring(0, 39) + "...";

        if (portrait) {
            float gap = 16f, pad = 18f, cw = w - pad * 2f;
            float tH = h * 0.28f, wH = h * 0.22f, bH = h * 0.28f;
            p.setColor(Color.argb(36, 255, 255, 255));
            rf.set(pad, gap * 2f, pad + cw, gap * 2f + tH); c.drawRoundRect(rf, 24f, 24f, p);
            rf.set(pad, gap * 3f + tH, pad + cw, gap * 3f + tH + wH); c.drawRoundRect(rf, 24f, 24f, p);
            rf.set(pad, gap * 4f + tH + wH, pad + cw, gap * 4f + tH + wH + bH); c.drawRoundRect(rf, 24f, 24f, p);

            p.setColor(Color.WHITE);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(tfBold);
            p.setTextSize(Math.min(tH * 0.34f, cw * 0.16f));
            c.drawText(strFullTime, pad + 22f, gap * 2f + tH * 0.52f, p);
            p.setTextSize(Math.max(16f, tH * 0.13f));
            p.setAlpha(215);
            c.drawText(strDateLine, pad + 22f, gap * 2f + tH * 0.78f, p);
            p.setAlpha(255);

            float wy = gap * 3f + tH;
            p.setTextSize(wH * 0.36f);
            c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", pad + 22f, wy + wH * 0.58f, p);
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTextSize(Math.max(16f, wH * 0.15f));
            c.drawText(sync.weatherAvailable ? sync.weatherCond : (sync.isConnected() ? "No city" : "PC offline"), pad + cw - 22f, wy + wH * 0.56f, p);

            float by = gap * 4f + tH + wH;
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(Math.max(17f, bH * 0.16f));
            c.drawText("Focus · " + formatFocusSub(), pad + 22f, by + bH * 0.38f, p);
            c.drawText(mediaLine, pad + 22f, by + bH * 0.70f, p);
        } else {
            float gap = 18f, topH = h * 0.50f, botH = h * 0.36f;
            p.setColor(Color.argb(34, 255, 255, 255));
            rf.set(gap, gap, w * 0.62f, topH); c.drawRoundRect(rf, 26f, 26f, p);
            rf.set(w * 0.64f, gap, w - gap, topH); c.drawRoundRect(rf, 26f, 26f, p);
            rf.set(gap, topH + gap, w - gap, topH + gap + botH); c.drawRoundRect(rf, 26f, 26f, p);

            p.setColor(Color.WHITE);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(tfBold);
            p.setTextSize(Math.min(topH * 0.36f, w * 0.105f));
            c.drawText(strFullTime, gap + 24f, topH * 0.58f, p);
            p.setTextSize(topH * 0.12f);
            p.setAlpha(210);
            c.drawText(strDateLine, gap + 24f, topH * 0.82f, p);
            p.setAlpha(255);

            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(topH * 0.36f);
            c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", w * 0.81f, topH * 0.54f, p);
            p.setTextSize(topH * 0.12f);
            c.drawText(sync.weatherAvailable ? sync.weatherCond : "PC offline", w * 0.81f, topH * 0.78f, p);

            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(Math.max(16f, botH * 0.19f));
            c.drawText("Focus · " + formatFocusSub(), gap + 24f, topH + gap + botH * 0.40f, p);
            c.drawText(mediaLine, gap + 24f, topH + gap + botH * 0.74f, p);
        }
    }

    private void drawPlayful(Canvas c, int w, int h, boolean portrait) {
        c.drawColor(Color.parseColor("#17181d"));
        p.setColor(Color.argb(225, 255, 255, 255));
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(tfBold);
        p.setTextSize(portrait ? Math.max(18f, w * 0.055f) : h * 0.055f);
        c.drawText(strFullDowCaps, w / 2f, h * 0.12f, p);

        if (portrait) {
            p.setColor(Color.WHITE);
            p.setTextSize(Math.min(w * 0.42f, h * 0.24f));
            c.drawText(strDayOfMonth, w / 2f, h * 0.40f, p);

            float bx = w * 0.48f, by = h * 0.62f, sc = Math.min(w, h) / 480f;
            p.setColor(Color.WHITE);
            rf.set(bx - 36 * sc, by - 8 * sc, bx + 36 * sc, by + 76 * sc); c.drawOval(rf, p);
            c.drawCircle(bx - 4 * sc, by - 40 * sc, 34 * sc, p);
            p.setColor(Color.parseColor("#18191c"));
            rf.set(bx - 44 * sc, by - 58 * sc, bx - 22 * sc, by - 14 * sc); c.drawOval(rf, p);
            c.drawCircle(bx + 18 * sc, by - 46 * sc, 5 * sc, p);
            p.setColor(Color.parseColor("#f7c838"));
            c.drawCircle(bx + 72 * sc, by + 26 * sc, 22 * sc, p);

            p.setColor(Color.argb(230, 255, 255, 255));
            p.setTextSize(Math.max(20f, w * 0.06f));
            c.drawText(strFullTime, w / 2f, h * 0.84f, p);
        } else {
            p.setColor(Color.WHITE);
            p.setTextSize(Math.min(h * 0.44f, w * 0.24f));
            c.drawText(strDayOfMonth, w * 0.36f, h * 0.62f, p);

            float bx = w * 0.65f, by = h * 0.48f, sc = Math.min(w, h) / 480f;
            p.setColor(Color.WHITE);
            rf.set(bx - 36 * sc, by - 8 * sc, bx + 36 * sc, by + 76 * sc); c.drawOval(rf, p);
            c.drawCircle(bx - 4 * sc, by - 40 * sc, 34 * sc, p);
            p.setColor(Color.parseColor("#18191c"));
            rf.set(bx - 44 * sc, by - 58 * sc, bx - 22 * sc, by - 14 * sc); c.drawOval(rf, p);
            c.drawCircle(bx + 18 * sc, by - 46 * sc, 5 * sc, p);
            p.setColor(Color.parseColor("#f7c838"));
            c.drawCircle(bx + 72 * sc, by + 26 * sc, 22 * sc, p);

            p.setColor(Color.argb(225, 255, 255, 255));
            p.setTextSize(h * 0.06f);
            c.drawText(strFullTime, w / 2f, h * 0.85f, p);
        }
    }

    private void drawNight(Canvas c, int w, int h, boolean portrait) {
        c.drawColor(Color.BLACK);
        int burnShift = (cal.get(Calendar.MINUTE) % 5) - 2;
        float ox = burnShift * 3f, oy = burnShift * 2f;
        p.setTypeface(tfBold);
        p.setColor(Color.parseColor("#ff453a"));
        p.setAlpha(204);
        p.setTextAlign(Paint.Align.CENTER);
        float sz = portrait ? Math.min(w * 0.30f, h * 0.24f) : Math.min(h * 0.54f, w * 0.30f);
        p.setTextSize(sz);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(strCompact, w / 2f + ox, h * 0.50f - (fm.ascent + fm.descent) / 2f + oy, p);
        p.setAlpha(155);
        p.setTextSize(Math.max(15f, Math.min(w, h) * 0.042f));
        c.drawText(strNightSub, w / 2f + ox, h * 0.11f + oy, p);
        p.setAlpha(255);
    }

    private void drawNightGlass(Canvas c, int w, int h, boolean portrait, boolean staticEco, long nowMs) {
        p.setShader(ngGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        double nt = staticEco ? 0.5 : (nowMs * 0.0011);
        float baseMin = Math.min(w, h);
        float pulseR = baseMin * (0.30f + 0.03f * (float) Math.sin(nt));
        p.setColor(Color.argb(30, 255, 92, 106));
        c.drawCircle(w * (0.48f + 0.04f * (float) Math.cos(nt * 0.7)), h * 0.45f, pulseR, p);
        p.setColor(Color.argb(22, 94, 247, 197));
        c.drawCircle(w * (0.56f + 0.05f * (float) Math.sin(nt * 0.9)), h * 0.52f, baseMin * 0.22f, p);

        p.setColor(Color.argb(145, 28, 22, 28));
        rf.set(w * 0.05f, h * 0.10f, w * 0.95f, h * 0.86f);
        c.drawRoundRect(rf, 36f, 36f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(Color.argb(74, 255, 255, 255));
        c.drawRoundRect(rf, 36f, 36f, p);
        p.setStyle(Paint.Style.FILL);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.argb(232, 255, 222, 216));
        float sz = portrait ? Math.min(w * 0.28f, h * 0.22f) : Math.min(h * 0.46f, w * 0.28f);
        p.setTextSize(sz);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(strCompact, w / 2f, h * 0.47f - (fm.ascent + fm.descent) / 2f, p);

        p.setColor(Color.argb(200, 255, 180, 174));
        p.setTextSize(Math.max(15f, Math.min(w, h) * 0.042f));
        c.drawText((use24h ? "24H" : strAp) + "   " + strDateLine, w / 2f, h * 0.76f, p);
    }

    private void drawNightCurve(Canvas c, int w, int h, boolean portrait, boolean staticEco, long nowMs) {
        p.setShader(ncGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        double ct = staticEco ? 0.5 : (nowMs * 0.0009);
        float baseMin = Math.min(w, h);
        p.setColor(Color.argb(26, 128, 114, 255));
        c.drawCircle(w * (0.34f + 0.05f * (float) Math.sin(ct)), h * 0.36f, baseMin * 0.24f, p);
        p.setColor(Color.argb(22, 94, 247, 197));
        c.drawCircle(w * (0.68f + 0.04f * (float) Math.cos(ct * 1.2)), h * 0.62f, baseMin * 0.19f, p);

        p.setColor(Color.argb(135, 22, 24, 40));
        rf.set(w * 0.05f, h * 0.08f, w * 0.95f, h * 0.87f);
        c.drawRoundRect(rf, 40f, 40f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(Color.argb(72, 255, 255, 255));
        c.drawRoundRect(rf, 40f, 40f, p);
        p.setStyle(Paint.Style.FILL);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.argb(195, 220, 214, 255));
        p.setTextSize(Math.max(15f, Math.min(w, h) * 0.042f));
        arcPath.reset();
        arcPath.moveTo(w * 0.14f, h * (portrait ? 0.24f : 0.22f));
        arcPath.quadTo(w * 0.50f, h * (portrait ? 0.17f : 0.11f), w * 0.86f, h * (portrait ? 0.24f : 0.22f));
        c.drawTextOnPath(strDateLineCaps, arcPath, 0, 0, p);

        p.setShader(ncTextGrad);
        float sz = portrait ? Math.min(w * 0.25f, h * 0.18f) : Math.min(h * 0.36f, w * 0.22f);
        p.setTextSize(sz);
        arcPath.reset();
        arcPath.moveTo(w * 0.08f, h * (portrait ? 0.62f : 0.76f));
        arcPath.quadTo(w * 0.50f, h * (portrait ? 0.44f : 0.48f), w * 0.92f, h * (portrait ? 0.62f : 0.76f));
        c.drawTextOnPath(strCompact, arcPath, 0, 0, p);
        p.setShader(null);

        p.setColor(Color.parseColor("#d7d0ff"));
        p.setTextSize(Math.max(14f, Math.min(w, h) * 0.036f));
        c.drawText(strNightCurveBadge, w / 2f, h * 0.80f, p);
    }

    private void drawKinetic(Canvas c, int w, int h, boolean portrait, boolean staticEco, long nowMs) {
        c.drawColor(Color.parseColor("#0A1D36"));
        double t = staticEco ? 0.6 : (nowMs * 0.0012);
        int cols = 5;
        float cw = (float) w / cols;
        for (int i = 0; i < cols; i++) {
            float shift = h * 0.20f * (float) Math.sin(t + i * 1.15);
            Shader s = kinShaders[i];
            if (s != null) {
                kinMatrix.setTranslate(0f, shift);
                s.setLocalMatrix(kinMatrix);
            }
            p.setShader(s);
            c.drawRect(i * cw, 0, (i + 1) * cw + 1f, h, p);
        }
        p.setShader(null);
        p.setColor(Color.argb(30, 0, 0, 0));
        c.drawRect(0, 0, w, h, p);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.WHITE);
        float sz = portrait ? Math.min(w * 0.36f, h * 0.24f) : Math.min(h * 0.36f, w * 0.27f);
        p.setTextSize(sz);
        c.drawText(strHr, w * 0.5f, h * 0.44f, p);
        c.drawText(strMin, w * 0.5f, h * 0.44f + sz * 0.85f, p);
        p.setTextSize(Math.max(16f, Math.min(w, h) * 0.042f));
        p.setColor(Color.argb(230, 255, 255, 255));
        c.drawText((use24h ? "24H" : strAp) + "  ·  " + strDateLine, w * 0.5f, h * 0.84f, p);
    }

    private void drawMatrix(Canvas c, int w, int h, boolean portrait, boolean staticEco, long nowMs) {
        c.drawColor(Color.BLACK);
        double t = staticEco ? 0.5 : (nowMs * 0.0018);
        int gCols = portrait ? 4 : 6, gRows = portrait ? 6 : 4;
        float dx = w / (float) (gCols + 1), dy = h / (float) (gRows + 1);
        for (int r = 1; r <= gRows; r++) {
            for (int col = 1; col <= gCols; col++) {
                float px = col * dx, py = r * dy;
                double pulse = 0.5 + 0.5 * Math.sin(t + col * 0.7 + r * 0.9);
                p.setColor(Color.argb(70 + Math.round(165f * (float) pulse), 255, 255, 255));
                c.save();
                c.rotate(45f, px, py);
                float sz = 4.2f + 2.5f * (float) pulse;
                rf.set(px - sz, py - sz, px + sz, py + sz);
                c.drawRect(rf, p);
                c.restore();
            }
        }
        p.setColor(Color.argb(232, 12, 14, 18));
        float bx0 = portrait ? w * 0.08f : w * 0.22f;
        float bx1 = portrait ? w * 0.92f : w * 0.78f;
        float by0 = portrait ? h * 0.34f : h * 0.28f;
        float by1 = portrait ? h * 0.64f : h * 0.70f;
        rf.set(bx0, by0, bx1, by1);
        c.drawRoundRect(rf, 24f, 24f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(Color.argb(75, 255, 255, 255));
        c.drawRoundRect(rf, 24f, 24f, p);
        p.setStyle(Paint.Style.FILL);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.WHITE);
        p.setTextSize(portrait ? Math.min(w * 0.16f, (by1 - by0) * 0.38f) : Math.min(h * 0.19f, w * 0.12f));
        c.drawText(strFullTime, w * 0.5f, (by0 + by1) * 0.5f, p);
        p.setColor(UiTokens.TEXT_SECONDARY);
        p.setTextSize(Math.max(14f, Math.min(w, h) * 0.036f));
        c.drawText(strDateLine + "  ·  © Dhruv Aggarwal", w * 0.5f, by1 - (by1 - by0) * 0.18f, p);
    }

    private void drawClockHands(Canvas c, float cx, float cy, float rad, int hCol, int mCol, int sCol, int hubCol, boolean showSecond) {
        int hr = cal.get(Calendar.HOUR_OF_DAY) % 12, min = cal.get(Calendar.MINUTE), sec = cal.get(Calendar.SECOND);
        float ha = (float) Math.toRadians((hr * 30f + min * 0.5f) - 90f);
        float ma = (float) Math.toRadians((min * 6f) - 90f);
        float sa = (float) Math.toRadians((sec * 6f) - 90f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(hCol); p.setStrokeWidth(Math.max(4f, rad * 0.045f));
        c.drawLine(cx, cy, cx + (float) Math.cos(ha) * rad * 0.48f, cy + (float) Math.sin(ha) * rad * 0.48f, p);
        p.setColor(mCol); p.setStrokeWidth(Math.max(3f, rad * 0.034f));
        c.drawLine(cx, cy, cx + (float) Math.cos(ma) * rad * 0.70f, cy + (float) Math.sin(ma) * rad * 0.70f, p);
        if (showSecond) {
            p.setColor(sCol); p.setStrokeWidth(Math.max(1.5f, rad * 0.012f));
            c.drawLine(cx, cy, cx + (float) Math.cos(sa) * rad * 0.78f, cy + (float) Math.sin(sa) * rad * 0.78f, p);
        }
        p.setColor(hubCol);
        c.drawCircle(cx, cy, Math.max(4f, rad * 0.04f), p);
    }

    private void drawBitmapCover(Canvas c, Bitmap b, int w, int h, int alpha) {
        float bw = b.getWidth(), bh = b.getHeight();
        if (bw <= 0 || bh <= 0) return;
        float sc = Math.max(w / bw, h / bh), dw = bw * sc, dh = bh * sc;
        rf.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
        p.setAlpha(alpha);
        c.drawBitmap(b, null, rf, p);
        p.setAlpha(255);
    }

    private String formatFocusSub() {
        long left = sync.focusEndMs > 0 ? Math.max(0L, (sync.focusEndMs - System.currentTimeMillis() + 999L) / 1000L) : sync.focusLeft;
        return sync.focusEndMs > 0
            ? (pad2((int) (left / 60)) + ":" + pad2((int) (left % 60)))
            : (sync.weatherAvailable ? sync.weatherSunset : pad2((int) (left / 60)) + ":" + pad2((int) (left % 60)));
    }

    private static String pad2(int n) {
        return (n >= 0 && n < 60) ? NUM_STRINGS[n] : String.valueOf(n);
    }
}
