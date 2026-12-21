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
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure native Android Canvas renderer (API 17+) for all 14 PhoneBox clock faces.
 * Calculates time, hands, calendar, and timezones locally with zero desktop load.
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

    private final SyncEngine sync;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rf = new RectF();
    private final Path arcPath = new Path();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Typeface tfBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface tfNorm = Typeface.SANS_SERIF;
    private final Typeface tfLight = safeTypeface("sans-serif-light", Typeface.SANS_SERIF);

    private static Typeface safeTypeface(String family, Typeface fallback) {
        try {
            Typeface tf = Typeface.create(family, Typeface.NORMAL);
            return tf != null ? tf : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
    private final SimpleDateFormat sdfDateLine = new SimpleDateFormat("EEE, MMM d", Locale.US);
    private final SimpleDateFormat sdfDow = new SimpleDateFormat("EEE d", Locale.US);
    private final SimpleDateFormat sdfHubDow = new SimpleDateFormat("EEE MMM", Locale.US);
    private final SimpleDateFormat sdfMonthYear = new SimpleDateFormat("MMMM yyyy", Locale.US);
    private final SimpleDateFormat sdfFullDow = new SimpleDateFormat("EEEE", Locale.US);
    private final Calendar cal = Calendar.getInstance();

    private Shader orangeGrad, greenGrad, blushRad, hubGrad, liquidGrad, skyGrad, modGrad, ngGrad, ncGrad, ncTextGrad;
    private final Shader[] kinShaders = new Shader[5];
    private final Matrix kinMatrix = new Matrix();

    private String face = "orange";
    private boolean use24h = false;
    private boolean dynamicDay = false;
    private Bitmap bgBitmap;
    private boolean running = false;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            invalidate();
            long interval = ("green".equals(face) || "hub".equals(face) || "blush".equals(face))
                && !"eco".equals(sync.getPerfMode()) ? 1000L
                : (("liquid".equals(face) || "minimal".equals(face) || "kinetic".equals(face) || "matrix".equals(face) || "nightglass".equals(face) || "nightcurve".equals(face))
                    && !"eco".equals(sync.getPerfMode()) ? 70L : 5000L);
            handler.postDelayed(this, interval);
        }
    };

    public ClockCanvasView(Context ctx, SyncEngine sync) {
        super(ctx);
        this.sync = sync;
        this.face = sync.getPrefs().getString("clock_face", "orange");
        this.use24h = sync.getPrefs().getBoolean("time_24h", false);
        updateLayerForFace();
    }

    private void updateLayerForFace() {
        // drawTextOnPath lacks full HW acceleration support on Android 4.2.2 (API 17)
        try {
            setLayerType("nightcurve".equals(face) ? View.LAYER_TYPE_SOFTWARE : View.LAYER_TYPE_NONE, null);
        } catch (Throwable ignored) {}
    }

    public String getFace() { return face; }
    public boolean is24h() { return use24h; }

    public void setFace(String f) {
        this.face = f != null ? f : "orange";
        sync.getPrefs().edit().putString("clock_face", this.face).apply();
        updateLayerForFace();
        invalidate();
    }

    public void set24h(boolean v) {
        this.use24h = v;
        sync.getPrefs().edit().putBoolean("time_24h", v).apply();
        invalidate();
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
        int[][] kinGrads = {
            {Color.parseColor("#1D84DF"), Color.parseColor("#6AC0FF")},
            {Color.parseColor("#0B2A4F"), Color.parseColor("#3596EE")},
            {Color.parseColor("#D6EAFF"), Color.parseColor("#3B9BF4")},
            {Color.parseColor("#1B7DD8"), Color.parseColor("#07162A")},
            {Color.parseColor("#54AFF8"), Color.parseColor("#DFF1FF")}
        };
        for (int ki = 0; ki < kinGrads.length; ki++) {
            kinShaders[ki] = new LinearGradient(0, -h * 0.25f, 0, h + h * 0.25f, kinGrads[ki][0], kinGrads[ki][1], Shader.TileMode.CLAMP);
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
        cal.setTimeInMillis(System.currentTimeMillis());
        int hr24 = cal.get(Calendar.HOUR_OF_DAY);
        int min = cal.get(Calendar.MINUTE);
        int sec = cal.get(Calendar.SECOND);
        int hr12 = hr24 % 12; if (hr12 == 0) hr12 = 12;
        String ap = hr24 >= 12 ? "PM" : "AM";
        String compact = (use24h ? pad2(hr24) : String.valueOf(hr12)) + ":" + pad2(min);
        String fullTime = compact + (use24h ? "" : " " + ap);
        String dateLine = sdfDateLine.format(cal.getTime());

        if ("green".equals(face)) drawAnalogGreen(c, w, h, cal);
        else if ("hub".equals(face)) drawHub(c, w, h, cal);
        else if ("minimal".equals(face)) drawMinimal(c, w, h, fullTime, dateLine);
        else if ("cal".equals(face)) drawCalendar(c, w, h, cal, fullTime);
        else if ("liquid".equals(face)) drawLiquid(c, w, h, hr12, hr24, min, ap);
        else if ("sky".equals(face)) drawWeatherClock(c, w, h, fullTime);
        else if ("world".equals(face)) drawWorld(c, w, h, cal);
        else if ("blush".equals(face)) drawBlush(c, w, h, cal);
        else if ("modular".equals(face)) drawModular(c, w, h, fullTime, dateLine);
        else if ("playful".equals(face)) drawPlayful(c, w, h, cal, fullTime);
        else if ("nightface".equals(face)) drawNight(c, w, h, compact, (use24h ? "24H" : ap) + "  •  " + dateLine);
        else if ("nightglass".equals(face)) drawNightGlass(c, w, h, compact, use24h ? "24H" : ap, dateLine);
        else if ("nightcurve".equals(face)) drawNightCurve(c, w, h, compact, use24h ? "NIGHT • 24H" : "NIGHT • " + ap, dateLine.toUpperCase(Locale.US));
        else if ("kinetic".equals(face)) drawKinetic(c, w, h, use24h ? pad2(hr24) : String.valueOf(hr12), pad2(min), use24h ? "24H" : ap, dateLine);
        else if ("matrix".equals(face)) drawMatrix(c, w, h, fullTime, dateLine);
        else drawOrange(c, w, h, hr12, hr24, min, ap, cal);
    }

    private void drawOrange(Canvas c, int w, int h, int hr12, int hr24, int min, String ap, Calendar cal) {
        p.setShader(orangeGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        p.setColor(Color.parseColor("#fff0db"));
        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(Math.min(h * 0.042f, 26f));
        String dow = sdfDow.format(cal.getTime()).toUpperCase(Locale.US);
        c.drawText(dow, w * 0.04f, h * 0.09f, p);
        p.setAlpha(200);
        c.drawText(sync.isConnected() ? "PC connected" : (sync.weatherAvailable ? sync.weatherCond : "Offline clock"), w * 0.04f, h * 0.145f, p);
        c.drawText(formatFocusSub(), w * 0.04f, h * 0.92f, p);
        p.setAlpha(255);

        float sz = Math.min(h * 0.42f, w * 0.25f);
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTextSize(sz);
        String hhStr = use24h ? pad2(hr24) : String.valueOf(hr12);
        c.drawText(hhStr, w * 0.93f, h * 0.47f, p);
        c.drawText(":" + pad2(min), w * 0.93f, h * 0.47f + sz * 0.88f, p);
        if (!use24h) {
            p.setTextSize(sz * 0.16f);
            p.setAlpha(210);
            c.drawText(ap, w * 0.93f, h * 0.47f + sz * 1.07f, p);
            p.setAlpha(255);
        }
    }

    private void drawAnalogGreen(Canvas c, int w, int h, Calendar cal) {
        p.setShader(greenGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        float cx = w / 2f, cy = h / 2f, rad = Math.min(w, h) * 0.44f;
        p.setColor(Color.parseColor("#050a07"));
        p.setTypeface(tfNorm);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(rad * 0.56f);
        Paint.FontMetrics fm = p.getFontMetrics();
        float midY = -(fm.ascent + fm.descent) / 2f;
        c.drawText("12", cx, h * 0.22f + midY, p);
        c.drawText("6", cx, h * 0.78f + midY, p);
        c.drawText("9", cx - rad * 0.74f, cy + midY, p);
        c.drawText("3", cx + rad * 0.74f, cy + midY, p);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(Math.max(14f, h * 0.036f));
        c.drawText(sdfDow.format(cal.getTime()).toUpperCase(Locale.US), w * 0.04f, h * 0.92f, p);

        drawClockHands(c, cx, cy, rad, cal, Color.parseColor("#f4fff9"), Color.parseColor("#f4fff9"), Color.parseColor("#e8fff2"), Color.parseColor("#24c77b"));
    }

    private void drawBlush(Canvas c, int w, int h, Calendar cal) {
        c.drawColor(Color.parseColor("#d9bec4"));
        float cx = w / 2f, cy = h / 2f, rad = Math.min(w, h) * 0.42f;
        p.setShader(blushRad);
        c.drawCircle(cx, cy, rad, p);
        p.setShader(null);
        p.setColor(Color.argb(175, 42, 18, 28));
        p.setTextSize(rad * 0.19f);
        p.setTextAlign(Paint.Align.CENTER);
        for (int n = 1; n <= 12; n++) {
            if (n <= 4 || n == 12) {
                double ang = Math.toRadians(n * 30 - 90);
                c.drawText(String.valueOf(n), cx + (float) Math.cos(ang) * rad * 0.8f, cy + (float) Math.sin(ang) * rad * 0.8f + rad * 0.06f, p);
            }
        }
        drawClockHands(c, cx, cy, rad, cal, Color.parseColor("#4a1724"), Color.parseColor("#4a1724"), Color.parseColor("#eb3d7e"), Color.parseColor("#f7dee5"));
    }

    private void drawHub(Canvas c, int w, int h, Calendar cal) {
        p.setShader(hubGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(Color.WHITE);
        p.setTextSize(h * 0.056f);
        c.drawText(sdfHubDow.format(cal.getTime()), w * 0.06f, h * 0.115f, p);
        p.setColor(Color.parseColor("#101215"));
        p.setTextSize(h * 0.24f);
        c.drawText(String.valueOf(cal.get(Calendar.DAY_OF_MONTH)), w * 0.06f, h * 0.405f, p);

        // Analog dial top-right with crisp minute ticks
        float dialR = Math.min(w, h) * 0.17f;
        float dcx = w * 0.72f, dcy = h * 0.26f;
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
        drawClockHands(c, dcx, dcy, dialR, cal, Color.parseColor("#101215"), Color.parseColor("#101215"), Color.WHITE, Color.parseColor("#a7c0da"));

        // Bottom-left 2x2 translucent HomeView shortcut tiles
        String[] tileNames = {"Browser", "Files", "Calculator", "Notepad"};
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
            c.drawText(tileNames[i], x + tw * 0.12f, y + th * 0.72f, p);
        }

        // Bottom-right Weather
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(Color.WHITE);
        p.setTextSize(h * 0.045f);
        c.drawText(sync.weatherAvailable ? sync.weatherCity : "Local Weather", w * 0.56f, h * 0.58f, p);
        p.setColor(Color.parseColor("#101215"));
        p.setTextSize(h * 0.20f);
        c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", w * 0.56f, h * 0.77f, p);
        p.setTextSize(h * 0.042f);
        c.drawText(sync.weatherAvailable ? sync.weatherCond : "Connecting...", w * 0.56f, h * 0.85f, p);
    }

    private void drawMinimal(Canvas c, int w, int h, String timeStr, String dateLine) {
        c.drawColor(Color.parseColor("#0D1017"));
        // Kinetic concentric pulse rings (v2 motion reference)
        double pt = "eco".equals(sync.getPerfMode()) ? 0.35 : ((System.currentTimeMillis() * 0.00055) % 1.0);
        p.setStyle(Paint.Style.STROKE);
        float maxR = Math.max(w, h) * 0.56f;
        for (int r = 0; r < 4; r++) {
            float phase = (float) ((pt + r * 0.25) % 1.0);
            float rad = maxR * (0.18f + 0.82f * phase);
            int alpha = Math.max(0, Math.round(78f * (1f - phase)));
            p.setColor(Color.argb(alpha, 122, 224, 255));
            p.setStrokeWidth(Math.max(2f, 10f * phase));
            c.drawCircle(w * 0.5f, h * 0.5f, rad, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.parseColor("#f5f5f7"));
        p.setTypeface(tfLight);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(Math.min(h * 0.30f, w * 0.17f));
        c.drawText(timeStr, w / 2f, h * 0.53f, p);
        p.setColor(Color.parseColor("#b8bec8"));
        p.setTextSize(Math.min(h * 0.045f, 24f));
        c.drawText(dateLine + (sync.weatherAvailable ? ("  •  " + sync.weatherTemp + "° " + sync.weatherCond) : ""), w / 2f, h * 0.64f, p);
    }

    private void drawCalendar(Canvas c, int w, int h, Calendar cal, String timeStr) {
        c.drawColor(Color.parseColor("#f6f7f9"));
        p.setTypeface(tfBold);
        p.setColor(Color.parseColor("#e83b2e"));
        p.setTextSize(h * 0.06f);
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(sdfMonthYear.format(cal.getTime()), w * 0.05f, h * 0.11f, p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(timeStr, w * 0.95f, h * 0.11f, p);

        Calendar first = (Calendar) cal.clone();
        first.set(Calendar.DAY_OF_MONTH, 1);
        int startCol = first.get(Calendar.DAY_OF_WEEK) - 1;
        int daysIn = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
        int today = cal.get(Calendar.DAY_OF_MONTH);
        String[] hdr = {"S", "M", "T", "W", "T", "F", "S"};
        float left = w * 0.06f, colW = (w * 0.88f) / 7f, top = h * 0.19f, rowH = (h * 0.68f) / 7f;
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(rowH * 0.38f);
        p.setColor(Color.parseColor("#677082"));
        for (int i = 0; i < 7; i++) c.drawText(hdr[i], left + (i + 0.5f) * colW, top, p);
        p.setTextSize(rowH * 0.45f);
        for (int d = 1; d <= daysIn; d++) {
            int idx = startCol + d - 1;
            int r = idx / 7 + 1, col = idx % 7;
            float cx = left + (col + 0.5f) * colW, cy = top + r * rowH;
            if (d == today) {
                p.setColor(Color.parseColor("#eb3c2e"));
                rf.set(cx - colW * 0.32f, cy - rowH * 0.50f, cx + colW * 0.32f, cy + rowH * 0.30f);
                c.drawRoundRect(rf, 14f, 14f, p);
                p.setColor(Color.WHITE);
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText(String.valueOf(d), cx, rf.centerY() - (fm.ascent + fm.descent) / 2f, p);
            } else {
                p.setColor(Color.parseColor("#1b52d6"));
                c.drawText(String.valueOf(d), cx, cy, p);
            }
        }
    }

    private void drawLiquid(Canvas c, int w, int h, int hr12, int hr24, int min, String ap) {
        p.setShader(liquidGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        if (bgBitmap != null && !bgBitmap.isRecycled()) {
            drawBitmapCover(c, bgBitmap, w, h, 165);
        }
        // Vertical fluted reeded glass panes with moving prism sheen (v1 motion reference)
        double tt = "eco".equals(sync.getPerfMode()) ? 0.8 : (System.currentTimeMillis() * 0.0011);
        int cols = 8;
        float colW = (float) w / cols;
        int[] stripeCols = {
            Color.parseColor("#0C1966"), Color.parseColor("#1D39BA"), Color.parseColor("#3556DE"),
            Color.parseColor("#576BF0"), Color.parseColor("#8874FF"), Color.parseColor("#B593FF"),
            Color.parseColor("#D4B8FF"), Color.parseColor("#9B86F5")
        };
        float wavePos = (float) (0.5 + 0.5 * Math.sin(tt * 0.7)) * w;
        for (int i = 0; i < cols; i++) {
            float x0 = i * colW, x1 = x0 + colW;
            float dist = Math.abs((x0 + colW * 0.5f) - wavePos) / (w * 0.55f);
            float lum = Math.max(0f, 1f - dist);
            p.setColor(stripeCols[i % stripeCols.length]);
            p.setAlpha(175 + Math.round(65f * lum));
            c.drawRect(x0, 0, x1, h, p);
            p.setColor(Color.argb(38 + Math.round(45f * lum), 255, 255, 255));
            c.drawRect(x0, 0, x0 + 2f, h, p);
        }
        p.setAlpha(255);
        p.setColor(Color.argb(238, 255, 255, 255));
        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        float sz = Math.min(h * 0.34f, w * 0.26f);
        p.setTextSize(sz);
        c.drawText(use24h ? pad2(hr24) : String.valueOf(hr12), w / 2f, h * 0.43f, p);
        c.drawText(pad2(min), w / 2f, h * 0.43f + sz * 0.86f, p);
        if (!use24h) {
            p.setTextSize(sz * 0.17f);
            c.drawText(ap, w / 2f, h * 0.43f + sz * 1.07f, p);
        }
    }

    private void drawWeatherClock(Canvas c, int w, int h, String timeStr) {
        p.setShader(skyGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        if (bgBitmap != null && !bgBitmap.isRecycled()) {
            drawBitmapCover(c, bgBitmap, w, h, 180);
        }
        p.setColor(Color.WHITE);
        p.setTypeface(tfBold);
        p.setTextSize(h * 0.052f);
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(sync.weatherAvailable ? sync.weatherCond : "Weather", w * 0.05f, h * 0.11f, p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(timeStr, w * 0.95f, h * 0.11f, p);

        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(tfLight);
        p.setTextSize(Math.min(h * 0.28f, 160f));
        c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", w * 0.05f, h * 0.44f, p);
        p.setTextSize(h * 0.044f);
        p.setTypeface(tfBold);
        c.drawText(sync.weatherAvailable ? sync.weatherCity.toUpperCase(Locale.US) : "SET CITY IN SETUP", w * 0.05f, h * 0.53f, p);

        p.setColor(Color.argb(190, 255, 255, 255));
        p.setTextSize(h * 0.036f);
        float y = h * 0.80f;
        c.drawText("H/L: " + (sync.weatherAvailable ? (sync.weatherHigh + "°/" + sync.weatherLow + "°") : "--"), w * 0.05f, y, p);
        c.drawText("WIND: " + (sync.weatherAvailable ? sync.weatherWind + " km/h" : "--"), w * 0.29f, y, p);
        c.drawText("HUM: " + (sync.weatherAvailable ? sync.weatherHumidity + "%" : "--"), w * 0.55f, y, p);
        c.drawText("SUNSET: " + sync.weatherSunset, w * 0.76f, y, p);
    }

    private void drawWorld(Canvas c, int w, int h, Calendar cal) {
        c.drawColor(Color.parseColor("#0d1118"));
        String[] names = {"New Delhi", "London", "Tokyo", "New York"};
        String[] tz = {"Asia/Kolkata", "Europe/London", "Asia/Tokyo", "America/New_York"};
        float gap = 18f, cw = (w - gap * 3f) / 2f, ch = (h * 0.90f - gap * 3f) / 2f;
        for (int i = 0; i < 4; i++) {
            int col = i % 2, row = i / 2;
            float left = gap + col * (cw + gap), top = h * 0.05f + row * (ch + gap);
            p.setColor(Color.parseColor("#171d29"));
            rf.set(left, top, left + cw, top + ch);
            c.drawRoundRect(rf, 24f, 24f, p);
            Calendar zc = Calendar.getInstance(TimeZone.getTimeZone(tz[i]));
            zc.setTimeInMillis(cal.getTimeInMillis());
            int zh = zc.get(Calendar.HOUR_OF_DAY), zm = zc.get(Calendar.MINUTE);
            String tStr = use24h ? (pad2(zh) + ":" + pad2(zm)) : ((zh % 12 == 0 ? 12 : zh % 12) + ":" + pad2(zm) + (zh >= 12 ? " PM" : " AM"));
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(Color.WHITE);
            p.setTextSize(ch * 0.14f);
            c.drawText(names[i], left + 22f, top + ch * 0.28f, p);
            p.setTextSize(ch * 0.30f);
            c.drawText(tStr, left + 22f, top + ch * 0.64f, p);
            p.setColor(Color.parseColor("#b8bec8"));
            p.setTextSize(ch * 0.11f);
            c.drawText((zh >= 20 || zh < 6) ? "Night" : "Day", left + 22f, top + ch * 0.83f, p);
        }
    }

    private void drawModular(Canvas c, int w, int h, String timeStr, String dateLine) {
        p.setShader(modGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        float gap = 18f, topH = h * 0.50f, botH = h * 0.40f;
        p.setColor(Color.argb(34, 255, 255, 255));
        rf.set(gap, gap, w * 0.62f, topH); c.drawRoundRect(rf, 26f, 26f, p);
        rf.set(w * 0.64f, gap, w - gap, topH); c.drawRoundRect(rf, 26f, 26f, p);
        rf.set(gap, topH + gap, w - gap, topH + gap + botH); c.drawRoundRect(rf, 26f, 26f, p);

        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(tfBold);
        p.setTextSize(Math.min(topH * 0.36f, w * 0.105f));
        c.drawText(timeStr, gap + 24f, topH * 0.58f, p);
        p.setTextSize(topH * 0.12f);
        p.setAlpha(210);
        c.drawText(dateLine, gap + 24f, topH * 0.82f, p);
        p.setAlpha(255);

        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(topH * 0.36f);
        c.drawText(sync.weatherAvailable ? (sync.weatherTemp + "°") : "--°", w * 0.81f, topH * 0.54f, p);
        p.setTextSize(topH * 0.12f);
        c.drawText(sync.weatherAvailable ? sync.weatherCond : "Offline", w * 0.81f, topH * 0.78f, p);

        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(botH * 0.19f);
        c.drawText("Focus: " + formatFocusSub(), gap + 24f, topH + gap + botH * 0.40f, p);
        String mediaLine = sync.mediaAvailable ? ("♪ " + sync.mediaTitle + (sync.mediaArtist.length() > 0 ? " — " + sync.mediaArtist : "")) : "Music ready";
        if (mediaLine.length() > 48) mediaLine = mediaLine.substring(0, 45) + "...";
        c.drawText(mediaLine, gap + 24f, topH + gap + botH * 0.74f, p);
    }

    private void drawPlayful(Canvas c, int w, int h, Calendar cal, String timeStr) {
        c.drawColor(Color.parseColor("#17181d"));
        p.setColor(Color.argb(215, 255, 255, 255));
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(tfBold);
        p.setTextSize(h * 0.055f);
        c.drawText(sdfFullDow.format(cal.getTime()).toUpperCase(Locale.US), w / 2f, h * 0.12f, p);

        p.setColor(Color.WHITE);
        p.setTextSize(Math.min(h * 0.44f, w * 0.24f));
        c.drawText(String.valueOf(cal.get(Calendar.DAY_OF_MONTH)), w * 0.36f, h * 0.62f, p);

        // Cute white buddy + golden chick character right of date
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
        c.drawText(timeStr, w / 2f, h * 0.85f, p);
    }

    private void drawNight(Canvas c, int w, int h, String compact, String sub) {
        c.drawColor(Color.BLACK);
        p.setTypeface(tfBold);
        p.setColor(Color.parseColor("#ff453a"));
        p.setAlpha(224);
        p.setTextAlign(Paint.Align.CENTER);
        float sz = Math.min(h * 0.56f, w * 0.30f);
        p.setTextSize(sz);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(compact, w / 2f, h * 0.50f - (fm.ascent + fm.descent) / 2f, p);
        p.setAlpha(155);
        p.setTextSize(Math.min(h * 0.05f, 24f));
        c.drawText(sub, w / 2f, h * 0.11f, p);
        p.setAlpha(255);
    }

    private void drawNightGlass(Canvas c, int w, int h, String compact, String ap, String dateLine) {
        p.setShader(ngGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // Breathing coral-mint glass orb glow behind frosted bezel
        double nt = "eco".equals(sync.getPerfMode()) ? 0.5 : (System.currentTimeMillis() * 0.0011);
        float pulseR = h * (0.30f + 0.03f * (float) Math.sin(nt));
        p.setColor(Color.argb(34, 255, 92, 106));
        c.drawCircle(w * (0.48f + 0.04f * (float) Math.cos(nt * 0.7)), h * 0.45f, pulseR, p);
        p.setColor(Color.argb(24, 94, 247, 197));
        c.drawCircle(w * (0.56f + 0.05f * (float) Math.sin(nt * 0.9)), h * 0.52f, h * 0.22f, p);

        p.setColor(Color.argb(145, 28, 22, 28));
        rf.set(w * 0.04f, h * 0.10f, w * 0.96f, h * 0.86f);
        c.drawRoundRect(rf, 44f, 44f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(Color.argb(82, 255, 255, 255));
        c.drawRoundRect(rf, 44f, 44f, p);
        p.setStyle(Paint.Style.FILL);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.argb(232, 255, 222, 216));
        float sz = Math.min(h * 0.46f, w * 0.28f);
        p.setTextSize(sz);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(compact, w / 2f, h * 0.46f - (fm.ascent + fm.descent) / 2f, p);

        p.setColor(Color.argb(200, 255, 180, 174));
        p.setTextSize(Math.min(h * 0.045f, 22f));
        c.drawText(ap + "   " + dateLine, w / 2f, h * 0.78f, p);
    }

    private void drawNightCurve(Canvas c, int w, int h, String compact, String badge, String dateCaps) {
        p.setShader(ncGrad);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        double ct = "eco".equals(sync.getPerfMode()) ? 0.5 : (System.currentTimeMillis() * 0.0009);
        p.setColor(Color.argb(28, 128, 114, 255));
        c.drawCircle(w * (0.34f + 0.05f * (float) Math.sin(ct)), h * 0.36f, h * 0.24f, p);
        p.setColor(Color.argb(24, 94, 247, 197));
        c.drawCircle(w * (0.68f + 0.04f * (float) Math.cos(ct * 1.2)), h * 0.62f, h * 0.19f, p);

        p.setColor(Color.argb(135, 22, 24, 40));
        rf.set(w * 0.04f, h * 0.08f, w * 0.96f, h * 0.88f);
        c.drawRoundRect(rf, 48f, 48f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(Color.argb(74, 255, 255, 255));
        c.drawRoundRect(rf, 48f, 48f, p);
        p.setStyle(Paint.Style.FILL);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.argb(190, 220, 214, 255));
        p.setTextSize(Math.min(h * 0.042f, 22f));
        arcPath.reset();
        arcPath.moveTo(w * 0.14f, h * 0.22f);
        arcPath.quadTo(w * 0.50f, h * 0.11f, w * 0.86f, h * 0.22f);
        c.drawTextOnPath(dateCaps, arcPath, 0, 0, p);

        p.setShader(ncTextGrad);
        float sz = Math.min(h * 0.36f, w * 0.22f);
        p.setTextSize(sz);
        arcPath.reset();
        arcPath.moveTo(w * 0.08f, h * 0.76f);
        arcPath.quadTo(w * 0.50f, h * 0.48f, w * 0.92f, h * 0.76f);
        c.drawTextOnPath(compact, arcPath, 0, 0, p);
        p.setShader(null);

        p.setColor(Color.parseColor("#d7d0ff"));
        p.setTextSize(Math.min(h * 0.036f, 18f));
        c.drawText(badge, w / 2f, h * 0.84f, p);
    }

    private void drawKinetic(Canvas c, int w, int h, String hrStr, String minStr, String ap, String dateLine) {
        c.drawColor(Color.parseColor("#0A1D36"));
        // 5 kinetic vertical gradient louvers gliding behind bold editorial numerals (v5 motion reference)
        double t = "eco".equals(sync.getPerfMode()) ? 0.6 : (System.currentTimeMillis() * 0.0012);
        int cols = 5;
        float cw = (float) w / cols;
        for (int i = 0; i < cols; i++) {
            float shift = h * 0.24f * (float) Math.sin(t + i * 1.15);
            Shader s = kinShaders[i];
            if (s != null) {
                kinMatrix.setTranslate(0f, shift);
                s.setLocalMatrix(kinMatrix);
            }
            p.setShader(s);
            c.drawRect(i * cw, 0, (i + 1) * cw + 1f, h, p);
        }
        p.setShader(null);
        p.setColor(Color.argb(26, 0, 0, 0));
        c.drawRect(0, 0, w, h, p);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.WHITE);
        float sz = Math.min(h * 0.36f, w * 0.27f);
        p.setTextSize(sz);
        c.drawText(hrStr, w * 0.5f, h * 0.44f, p);
        c.drawText(minStr, w * 0.5f, h * 0.44f + sz * 0.85f, p);
        p.setTextSize(Math.min(h * 0.044f, 22f));
        p.setColor(Color.argb(225, 255, 255, 255));
        c.drawText(ap + "  ·  " + dateLine, w * 0.5f, h * 0.86f, p);
    }

    private void drawMatrix(Canvas c, int w, int h, String fullTime, String dateLine) {
        c.drawColor(Color.BLACK);
        // Pitch-black Swiss geometric diamond marker grid (v3 motion reference)
        double t = "eco".equals(sync.getPerfMode()) ? 0.5 : (System.currentTimeMillis() * 0.0018);
        int gCols = 6, gRows = 4;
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
        // Center Swiss frosted obsidian tile + corner hairline watermark
        p.setColor(Color.argb(228, 12, 14, 18));
        rf.set(w * 0.24f, h * 0.28f, w * 0.76f, h * 0.70f);
        c.drawRoundRect(rf, 24f, 24f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(Color.argb(75, 255, 255, 255));
        c.drawRoundRect(rf, 24f, 24f, p);
        p.setStyle(Paint.Style.FILL);

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Color.WHITE);
        p.setTextSize(Math.min(h * 0.19f, w * 0.12f));
        c.drawText(fullTime, w * 0.5f, h * 0.51f, p);
        p.setColor(Color.parseColor("#B8BEC8"));
        p.setTextSize(Math.min(h * 0.042f, 20f));
        c.drawText(dateLine + "  ·  © Dhruv Aggarwal", w * 0.5f, h * 0.62f, p);
    }

    private void drawClockHands(Canvas c, float cx, float cy, float rad, Calendar cal, int hCol, int mCol, int sCol, int hubCol) {
        int hr = cal.get(Calendar.HOUR_OF_DAY) % 12, min = cal.get(Calendar.MINUTE), sec = cal.get(Calendar.SECOND);
        float ha = (float) Math.toRadians((hr * 30f + min * 0.5f) - 90f);
        float ma = (float) Math.toRadians((min * 6f) - 90f);
        float sa = (float) Math.toRadians((sec * 6f) - 90f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(hCol); p.setStrokeWidth(Math.max(4f, rad * 0.045f));
        c.drawLine(cx, cy, cx + (float) Math.cos(ha) * rad * 0.48f, cy + (float) Math.sin(ha) * rad * 0.48f, p);
        p.setColor(mCol); p.setStrokeWidth(Math.max(3f, rad * 0.034f));
        c.drawLine(cx, cy, cx + (float) Math.cos(ma) * rad * 0.70f, cy + (float) Math.sin(ma) * rad * 0.70f, p);
        p.setColor(sCol); p.setStrokeWidth(Math.max(1.5f, rad * 0.012f));
        c.drawLine(cx, cy, cx + (float) Math.cos(sa) * rad * 0.78f, cy + (float) Math.sin(sa) * rad * 0.78f, p);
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
        return sync.focusEndMs > 0 ? (pad2((int) (left / 60)) + ":" + pad2((int) (left % 60))) : (sync.weatherAvailable ? sync.weatherSunset : pad2((int) (left / 60)) + ":" + pad2((int) (left % 60)));
    }

    private static String pad2(int n) { return n < 10 ? ("0" + n) : String.valueOf(n); }
}
