package com.phonebox.lite;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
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
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Native Android API 17 views replicating the Apple HomeView / PhoneBox Lite visual design:
 * - 2x2 Home Grid (Hero Tick-Ring Clock | 4 Stat Cards with white CPU card | Photo Tile | Crimson Music Card)
 * - Full-screen Photo + Depth Clock (clock rendered behind foreground cutout)
 * - Apple Music Dynamic Ambient Backdrop + Giant Synchronized Lyrics
 * - 4x3 Squircle Stream Deck Apps Launcher + Macros
 * - Calm Emerald Focus Timer & Separate Notes/Checklist Tabs
 * - Settings, Migration & Live Companion Diagnostics
 */
public final class DashboardViews {

    public interface NavCallback {
        void onNavigate(String tab);
        void onShowPairDialog();
        void onWallpaperSelected(String url, String fgUrl);
        void onRevealDock();
        void onThemeChanged();
    }

    private final Context ctx;
    private final SyncEngine sync;
    private final AssetCache cache;
    private final NavCallback nav;
    private final float density;

    public DashboardViews(Context ctx, SyncEngine sync, AssetCache cache, NavCallback nav) {
        this.ctx = ctx;
        this.sync = sync;
        this.cache = cache;
        this.nav = nav;
        this.density = ctx.getResources().getDisplayMetrics().density;
    }

    public int dp(int v) {
        return Math.max(1, Math.round(v * density));
    }

    private static final class Api21Compat {
        static void setLetterSpacing(TextView tv, float val) {
            tv.setLetterSpacing(val);
        }
    }

    public static GradientDrawable roundRect(int fillColor, int strokeColor, int radiusPx, int strokePx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fillColor);
        g.setCornerRadius(radiusPx);
        if (strokePx > 0) g.setStroke(strokePx, strokeColor);
        return g;
    }

    public static GradientDrawable gradientRect(int cTopLeft, int cBotRight, int strokeColor, int radiusPx, int strokePx) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{cTopLeft, cBotRight});
        g.setCornerRadius(radiusPx);
        if (strokePx > 0) g.setStroke(strokePx, strokeColor);
        return g;
    }

    public int[] getThemeColors() {
        String th = sync.getPrefs().getString("theme", "midnight");
        if ("silver".equals(th) || "cream".equals(th)) {
            int bg = "cream".equals(th) ? Color.parseColor("#FBF7F0") : Color.parseColor("#F5F5F7");
            return new int[]{ bg, Color.parseColor("#FFFFFF"), Color.parseColor("#1D1D1F"), Color.parseColor("#6E6E73"), Color.parseColor("#007AFF"), Color.parseColor("#1C1D1D1F") };
        } else if ("ocean".equals(th)) {
            return new int[]{ Color.parseColor("#081626"), Color.parseColor("#0F243D"), Color.parseColor("#F5F7FA"), Color.parseColor("#9FB4CF"), Color.parseColor("#38BDF8"), Color.parseColor("#24FFFFFF") };
        } else if ("sage".equals(th)) {
            return new int[]{ Color.parseColor("#101D18"), Color.parseColor("#162821"), Color.parseColor("#F2F7F4"), Color.parseColor("#9BB8AA"), Color.parseColor("#4AD998"), Color.parseColor("#24FFFFFF") };
        } else if ("warm".equals(th)) {
            return new int[]{ Color.parseColor("#181310"), Color.parseColor("#221B17"), Color.parseColor("#FFF8F2"), Color.parseColor("#D4B499"), Color.parseColor("#FB923C"), Color.parseColor("#24FFFFFF") };
        } else if ("blush".equals(th)) {
            return new int[]{ Color.parseColor("#221319"), Color.parseColor("#301A23"), Color.parseColor("#FFF4F7"), Color.parseColor("#CFA8B6"), Color.parseColor("#F472B6"), Color.parseColor("#24FFFFFF") };
        }
        return new int[]{ Color.parseColor("#101217"), Color.parseColor("#151820"), Color.parseColor("#F5F5F7"), Color.parseColor("#B8BEC8"), Color.parseColor("#5AC8FA"), Color.parseColor("#1CFFFFFF") };
    }

    private LinearLayout makeCard(int bg, int stroke) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setBackground(roundRect(bg, stroke, dp(22), dp(1)));
        return box;
    }

    private Button makePillBtn(String label, int bg, int fg) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setSingleLine(true);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setBackground(roundRect(bg, Color.parseColor("#26FFFFFF"), dp(999), dp(1)));
        return b;
    }

    private TextView makeLabel(String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static String fmtSec(double s) {
        int total = Math.max(0, (int) Math.round(s));
        int m = total / 60;
        int sec = total % 60;
        return String.format(Locale.US, "%d:%02d", m, sec);
    }

    public static String fmtSpeed(long bps) {
        if (bps < 0) return "--";
        if (bps < 1024) return bps + " B/s";
        if (bps < 1024 * 1024) return String.format(Locale.US, "%.0f KB/s", bps / 1024.0);
        return String.format(Locale.US, "%.1f MB/s", bps / 1048576.0);
    }

    public static String fmtBytes(long b) {
        if (b < 0) return "--";
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1073741824L) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
        return String.format(Locale.US, "%.2f GB", b / 1073741824.0);
    }

    /** Sample dark tinted ambient background color directly from album artwork pixels. */
    public static int sampleAmbientColor(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return Color.parseColor("#182220");
        int w = bmp.getWidth(), h = bmp.getHeight();
        long r = 0, g = 0, b = 0, count = 0;
        int stepX = Math.max(1, w / 8), stepY = Math.max(1, h / 8);
        for (int y = stepY / 2; y < h; y += stepY) {
            for (int x = stepX / 2; x < w; x += stepX) {
                int c = bmp.getPixel(x, y);
                r += Color.red(c);
                g += Color.green(c);
                b += Color.blue(c);
                count++;
            }
        }
        if (count == 0) return Color.parseColor("#182220");
        int ar = Math.min(92, Math.max(16, (int) ((r / count) * 0.42)));
        int ag = Math.min(92, Math.max(18, (int) ((g / count) * 0.42)));
        int ab = Math.min(96, Math.max(20, (int) ((b / count) * 0.45)));
        return Color.rgb(ar, ag, ab);
    }

    /** Minimal vector icon view drawn cleanly on Canvas (API 17 safe). */
    public static final class GlyphView extends View {
        public static final int PLAY = 1, PAUSE = 2, PREV = 3, NEXT = 4, SPEAKER = 5, LYRICS = 6,
            HOME = 7, EXPAND = 8, CLOSE = 9, CPU = 10, RAM = 11, DISK = 12, NET = 13, MUSIC = 14,
            SHUFFLE = 15, REPEAT = 16;
        private int kind;
        private int color;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rf = new RectF();

        public GlyphView(Context ctx, int kind, int color) {
            super(ctx);
            this.kind = kind;
            this.color = color;
        }

        public void setGlyph(int kind, int color) {
            this.kind = kind;
            this.color = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), s = Math.min(w, h);
            if (s <= 0) return;
            float cx = w / 2f, cy = h / 2f;
            p.setColor(color);
            if (kind == PLAY) {
                p.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(cx - s * 0.20f, cy - s * 0.28f);
                path.lineTo(cx + s * 0.30f, cy);
                path.lineTo(cx - s * 0.20f, cy + s * 0.28f);
                path.close();
                c.drawPath(path, p);
            } else if (kind == PAUSE) {
                p.setStyle(Paint.Style.FILL);
                rf.set(cx - s * 0.22f, cy - s * 0.26f, cx - s * 0.06f, cy + s * 0.26f);
                c.drawRoundRect(rf, 3f, 3f, p);
                rf.set(cx + s * 0.06f, cy - s * 0.26f, cx + s * 0.22f, cy + s * 0.26f);
                c.drawRoundRect(rf, 3f, 3f, p);
            } else if (kind == PREV) {
                p.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 2; i++) {
                    float off = i == 0 ? 0f : -s * 0.23f;
                    path.reset();
                    path.moveTo(cx + s * 0.22f + off, cy - s * 0.22f);
                    path.lineTo(cx - s * 0.02f + off, cy);
                    path.lineTo(cx + s * 0.22f + off, cy + s * 0.22f);
                    path.close();
                    c.drawPath(path, p);
                }
            } else if (kind == NEXT) {
                p.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 2; i++) {
                    float off = i == 0 ? -s * 0.22f : s * 0.02f;
                    path.reset();
                    path.moveTo(cx + off, cy - s * 0.22f);
                    path.lineTo(cx + off + s * 0.24f, cy);
                    path.lineTo(cx + off, cy + s * 0.22f);
                    path.close();
                    c.drawPath(path, p);
                }
            } else if (kind == SPEAKER) {
                p.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(cx - s * 0.28f, cy - s * 0.12f);
                path.lineTo(cx - s * 0.12f, cy - s * 0.12f);
                path.lineTo(cx + s * 0.06f, cy - s * 0.26f);
                path.lineTo(cx + s * 0.06f, cy + s * 0.26f);
                path.lineTo(cx - s * 0.12f, cy + s * 0.12f);
                path.lineTo(cx - s * 0.28f, cy + s * 0.12f);
                path.close();
                c.drawPath(path, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.08f));
                rf.set(cx + s * 0.02f, cy - s * 0.16f, cx + s * 0.24f, cy + s * 0.16f);
                c.drawArc(rf, -50f, 100f, false, p);
            } else if (kind == LYRICS) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.08f));
                rf.set(cx - s * 0.28f, cy - s * 0.22f, cx + s * 0.28f, cy + s * 0.16f);
                c.drawRoundRect(rf, s * 0.10f, s * 0.10f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - s * 0.12f, cy - s * 0.03f, s * 0.04f, p);
                c.drawCircle(cx, cy - s * 0.03f, s * 0.04f, p);
                c.drawCircle(cx + s * 0.12f, cy - s * 0.03f, s * 0.04f, p);
            } else if (kind == HOME) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.09f));
                path.reset();
                path.moveTo(cx - s * 0.28f, cy - s * 0.02f);
                path.lineTo(cx, cy - s * 0.28f);
                path.lineTo(cx + s * 0.28f, cy - s * 0.02f);
                path.lineTo(cx + s * 0.28f, cy + s * 0.26f);
                path.lineTo(cx - s * 0.28f, cy + s * 0.26f);
                path.close();
                c.drawPath(path, p);
            } else if (kind == EXPAND) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.09f));
                c.drawLine(cx - s * 0.20f, cy + s * 0.20f, cx + s * 0.20f, cy - s * 0.20f, p);
                c.drawLine(cx + s * 0.02f, cy - s * 0.20f, cx + s * 0.20f, cy - s * 0.20f, p);
                c.drawLine(cx + s * 0.20f, cy - s * 0.20f, cx + s * 0.20f, cy - s * 0.02f, p);
            } else if (kind == CLOSE) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.09f));
                c.drawLine(cx - s * 0.18f, cy - s * 0.18f, cx + s * 0.18f, cy + s * 0.18f, p);
                c.drawLine(cx + s * 0.18f, cy - s * 0.18f, cx - s * 0.18f, cy + s * 0.18f, p);
            } else if (kind == MUSIC) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.09f));
                c.drawLine(cx - s * 0.08f, cy + s * 0.18f, cx - s * 0.08f, cy - s * 0.20f, p);
                c.drawLine(cx - s * 0.08f, cy - s * 0.20f, cx + s * 0.20f, cy - s * 0.24f, p);
                c.drawLine(cx + s * 0.20f, cy - s * 0.24f, cx + s * 0.20f, cy + s * 0.12f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - s * 0.16f, cy + s * 0.18f, s * 0.09f, p);
                c.drawCircle(cx + s * 0.12f, cy + s * 0.12f, s * 0.09f, p);
            } else if (kind == CPU) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.8f, s * 0.08f));
                rf.set(cx - s * 0.20f, cy - s * 0.20f, cx + s * 0.20f, cy + s * 0.20f);
                c.drawRoundRect(rf, s * 0.06f, s * 0.06f, p);
                rf.set(cx - s * 0.08f, cy - s * 0.08f, cx + s * 0.08f, cy + s * 0.08f);
                p.setStyle(Paint.Style.FILL);
                c.drawRect(rf, p);
            } else if (kind == RAM) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.8f, s * 0.08f));
                rf.set(cx - s * 0.28f, cy - s * 0.16f, cx + s * 0.28f, cy + s * 0.14f);
                c.drawRoundRect(rf, s * 0.05f, s * 0.05f, p);
                c.drawLine(cx - s * 0.14f, cy - s * 0.06f, cx - s * 0.14f, cy + s * 0.06f, p);
                c.drawLine(cx, cy - s * 0.06f, cx, cy + s * 0.06f, p);
                c.drawLine(cx + s * 0.14f, cy - s * 0.06f, cx + s * 0.14f, cy + s * 0.06f, p);
            } else if (kind == DISK) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.8f, s * 0.08f));
                rf.set(cx - s * 0.24f, cy - s * 0.24f, cx + s * 0.24f, cy + s * 0.24f);
                c.drawRoundRect(rf, s * 0.07f, s * 0.07f, p);
                c.drawLine(cx - s * 0.24f, cy + s * 0.08f, cx + s * 0.24f, cy + s * 0.08f, p);
            } else if (kind == NET) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.8f, s * 0.08f));
                c.drawLine(cx - s * 0.12f, cy - s * 0.22f, cx - s * 0.12f, cy + s * 0.22f, p);
                c.drawLine(cx + s * 0.12f, cy - s * 0.22f, cx + s * 0.12f, cy + s * 0.22f, p);
                c.drawLine(cx - s * 0.22f, cy + s * 0.12f, cx - s * 0.12f, cy + s * 0.22f, p);
                c.drawLine(cx - s * 0.02f, cy + s * 0.12f, cx - s * 0.12f, cy + s * 0.22f, p);
            } else if (kind == SHUFFLE) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.085f));
                c.drawLine(cx - s * 0.26f, cy - s * 0.16f, cx + s * 0.24f, cy + s * 0.16f, p);
                c.drawLine(cx - s * 0.26f, cy + s * 0.16f, cx + s * 0.24f, cy - s * 0.16f, p);
                c.drawLine(cx + s * 0.14f, cy - s * 0.22f, cx + s * 0.26f, cy - s * 0.16f, p);
                c.drawLine(cx + s * 0.14f, cy + s * 0.22f, cx + s * 0.26f, cy + s * 0.16f, p);
            } else if (kind == REPEAT) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, s * 0.085f));
                rf.set(cx - s * 0.24f, cy - s * 0.16f, cx + s * 0.24f, cy + s * 0.16f);
                c.drawRoundRect(rf, s * 0.12f, s * 0.12f, p);
                c.drawLine(cx + s * 0.10f, cy - s * 0.25f, cx + s * 0.22f, cy - s * 0.16f, p);
            }
        }
    }

    /** Subtle 60-tick circular dial behind the Home Hero Clock (matches homeview.html tick-ring). */
    private static final class TickRingView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int tickColor = Color.argb(65, 255, 255, 255);

        public TickRingView(Context ctx) { super(ctx); }
        public void setTickColor(int c) { tickColor = c; invalidate(); }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float r = Math.min(w, h) * 0.45f;
            float cx = w / 2f, cy = h / 2f;
            p.setColor(tickColor);
            for (int i = 0; i < 60; i++) {
                double a = Math.toRadians(i * 6 - 90);
                boolean major = i % 5 == 0;
                p.setStrokeWidth(major ? 2.8f : 1.4f);
                p.setAlpha(major ? 140 : 65);
                float r1 = r * (major ? 0.87f : 0.91f);
                float r2 = r * 0.98f;
                c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                           cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, p);
            }
        }
    }

    /** Hardware-lightweight Canvas equalizer bars (zero setLayoutParams / zero relayout). */
    private static final class EqualizerView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private boolean playing = false;

        public EqualizerView(Context ctx) {
            super(ctx);
            p.setColor(Color.parseColor("#99FFFFFF"));
        }

        public void setPlaying(boolean on) {
            playing = on;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float bw = Math.max(3f, w / 22f);
            float gap = (w - bw * 10f) / 9f;
            double t = System.currentTimeMillis() * 0.006;
            for (int i = 0; i < 10; i++) {
                float frac = playing ? (float) Math.abs(Math.sin(t + i * 0.72)) : 0.12f;
                float bh = Math.max(3f, h * (0.18f + 0.82f * frac));
                float x = i * (bw + gap);
                rf.set(x, h - bh, x + bw, h);
                c.drawRoundRect(rf, bw / 2f, bw / 2f, p);
            }
        }
    }

    /** Zero-relayout Focus Progress track drawn directly on Canvas. */
    private static final class FocusProgressView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private float frac = 1f;

        public FocusProgressView(Context ctx) { super(ctx); }

        public void setProgressFrac(float f) {
            float cl = Math.max(0.01f, Math.min(1f, f));
            if (Math.abs(cl - frac) > 0.005f) {
                frac = cl;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            p.setColor(Color.parseColor("#25362E"));
            rf.set(0, 0, w, h);
            c.drawRoundRect(rf, h / 2f, h / 2f, p);
            p.setColor(Color.parseColor("#43D8A0"));
            rf.set(0, 0, Math.max(h, w * frac), h);
            c.drawRoundRect(rf, h / 2f, h / 2f, p);
        }
    }

    private static HorizontalScrollView wrapScrollRow(Context ctx, LinearLayout inner) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hsv.addView(inner);
        return hsv;
    }

    private static void setIfDiff(TextView tv, String val) {
        if (val != null && !val.contentEquals(tv.getText())) {
            tv.setText(val);
        }
    }

    /** True anti-aliased rounded cover-crop ImageView compatible with Android 4.2.2 (API 17). */
    private static final class RoundedImageView extends View {
        private Bitmap bmp;
        private BitmapShader shader;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF rf = new RectF();
        private final Matrix m = new Matrix();
        private final float radiusPx;

        public RoundedImageView(Context ctx, float radiusPx) {
            super(ctx);
            this.radiusPx = radiusPx;
        }

        public void setBitmap(Bitmap b) {
            this.bmp = b;
            this.shader = (b != null && !b.isRecycled()) ? new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) : null;
            updateMatrix();
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            updateMatrix();
        }

        private void updateMatrix() {
            if (shader == null || bmp == null || bmp.isRecycled()) return;
            float vw = getWidth(), vh = getHeight();
            if (vw <= 0 || vh <= 0) return;
            float bw = bmp.getWidth(), bh = bmp.getHeight();
            float scale = Math.max(vw / bw, vh / bh);
            float dx = (vw - bw * scale) * 0.5f;
            float dy = (vh - bh * scale) * 0.5f;
            m.reset();
            m.setScale(scale, scale);
            m.postTranslate(dx, dy);
            shader.setLocalMatrix(m);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (shader == null) return;
            p.setShader(shader);
            rf.set(0, 0, getWidth(), getHeight());
            c.drawRoundRect(rf, radiusPx, radiusPx, p);
        }
    }

    /** Sleek capsule Apple Music scrubber replacing Holo cyan SeekBar on API 17. */
    private static final class AppleSeekView extends View {
        public interface SeekListener { void onSeekFraction(float frac); }
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private float frac = 0f;
        private boolean dragging = false;
        private SeekListener listener;

        public AppleSeekView(Context ctx) { super(ctx); }
        public void setSeekListener(SeekListener l) { this.listener = l; }
        public boolean isDragging() { return dragging; }

        public void setFraction(float f) {
            if (dragging) return;
            float cl = Math.max(0f, Math.min(1f, f));
            if (Math.abs(cl - frac) > 0.002f) {
                frac = cl;
                invalidate();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float w = Math.max(1f, getWidth());
            int a = e.getAction();
            if (a == MotionEvent.ACTION_DOWN) {
                dragging = true;
                frac = Math.max(0f, Math.min(1f, e.getX() / w));
                invalidate();
                return true;
            } else if (a == MotionEvent.ACTION_MOVE) {
                frac = Math.max(0f, Math.min(1f, e.getX() / w));
                invalidate();
                return true;
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                frac = Math.max(0f, Math.min(1f, e.getX() / w));
                invalidate();
                if (listener != null && a == MotionEvent.ACTION_UP) listener.onSeekFraction(frac);
                return true;
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float barH = dragging ? Math.max(6f, h * 0.42f) : Math.max(5f, h * 0.28f);
            float cy = h / 2f;
            p.setColor(Color.argb(58, 255, 255, 255));
            rf.set(0, cy - barH / 2f, w, cy + barH / 2f);
            c.drawRoundRect(rf, barH / 2f, barH / 2f, p);
            p.setColor(Color.WHITE);
            float fw = Math.max(barH, w * frac);
            rf.set(0, cy - barH / 2f, fw, cy + barH / 2f);
            c.drawRoundRect(rf, barH / 2f, barH / 2f, p);
        }
    }

    /** Bioluminescent mint-aqua orbital droplet & breathing ring animation inspired by user reference. */
    private static final class MintOrbitView extends View {
        private final SyncEngine sync;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Handler h = new Handler(Looper.getMainLooper());
        private final RectF ov = new RectF();
        private boolean active = false;
        private boolean intense = false;

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (!active || "eco".equals(sync.getPerfMode())) return;
                invalidate();
                h.postDelayed(this, 48L);
            }
        };

        public MintOrbitView(Context ctx, SyncEngine sync) {
            super(ctx);
            this.sync = sync;
        }

        public void setActive(boolean on) {
            this.active = on;
            h.removeCallbacks(frame);
            invalidate();
            if (on && !"eco".equals(sync.getPerfMode())) h.postDelayed(frame, 48L);
        }

        public void setIntense(boolean intense) {
            this.intense = intense;
        }

        @Override
        protected void onDetachedFromWindow() {
            setActive(false);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hPx = getHeight();
            if (w <= 0 || hPx <= 0) return;
            c.drawColor(Color.parseColor("#040B07"));
            double t = "eco".equals(sync.getPerfMode()) ? 0.65 : (System.currentTimeMillis() * (intense ? 0.0022 : 0.0012));
            float cx = w * 0.5f, cy = hPx * 0.44f;
            float baseR = Math.min(w, hPx) * 0.31f;

            // Soft obsidian-emerald core aura
            p.setColor(Color.argb(42, 48, 224, 156));
            c.drawCircle(cx, cy, baseR * 1.42f, p);

            // 10 main bioluminescent mint-aqua orbiting blobs (exact aesthetic from reference)
            int[] cols = {
                Color.parseColor("#5EF7C5"), Color.parseColor("#52D8DD"), Color.parseColor("#4CF19E"),
                Color.parseColor("#45DFB5"), Color.parseColor("#6BFFCD"), Color.parseColor("#49D4C9")
            };
            for (int i = 0; i < 10; i++) {
                double ang = t + i * (Math.PI * 2.0 / 10.0);
                double wave = 0.5 + 0.5 * Math.sin(t * 1.7 + i * 0.85);
                float orbitR = baseR * (0.86f + 0.14f * (float) Math.sin(t * 0.9 + i));
                float bx = cx + (float) Math.cos(ang) * orbitR;
                float by = cy + (float) Math.sin(ang) * orbitR * 0.88f;
                float rx = (12f + 16f * (float) wave) * (w / 1024f);
                float ry = rx * (0.82f + 0.28f * (float) Math.cos(ang * 2.0));
                p.setColor(cols[i % cols.length]);
                p.setAlpha(45 + Math.round(135f * (float) wave));
                ov.set(bx - rx, by - ry, bx + rx, by + ry);
                c.save();
                c.rotate((float) Math.toDegrees(ang) + 25f, bx, by);
                c.drawOval(ov, p);
                c.restore();
            }

            // 6 drifting satellite outer droplets
            for (int d = 0; d < 6; d++) {
                double ang = -t * 0.65 + d * (Math.PI * 2.0 / 6.0);
                float spread = (float) ((t * 0.35 + d * 0.19) % 1.0);
                float sr = baseR * (1.10f + 0.62f * spread);
                float sx = cx + (float) Math.cos(ang) * sr;
                float sy = cy + (float) Math.sin(ang) * sr * 0.85f;
                float rad = Math.max(4f, (20f - 14f * spread) * (w / 1024f));
                p.setColor(Color.parseColor(d % 2 == 0 ? "#5EF7C5" : "#52D8DD"));
                p.setAlpha(Math.round(125f * (1f - spread)));
                c.drawCircle(sx, sy, rad, p);
            }
            p.setAlpha(255);
        }
    }

    /** Unified lightweight motion-graphics layer for Music, Horoscope, Home, and Apps. */
    private static final class AmbientGlowView extends View {
        public static final int MODE_HALO = 0;
        public static final int MODE_COSMIC = 1;
        public static final int MODE_REEDED = 2;
        public static final int MODE_RESONANCE = 3;
        public static final int MODE_MATRIX = 4;

        private final SyncEngine sync;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Handler h = new Handler(Looper.getMainLooper());
        private final int mode;
        private int accentColor = Color.parseColor("#5EF7C5");
        private Shader cosmicGlowA, cosmicGlowB;
        private boolean active = false;

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (!active || "eco".equals(sync.getPerfMode())) return;
                invalidate();
                long interval = (mode == MODE_COSMIC) ? 120L : (mode == MODE_HALO ? 80L : 65L);
                h.postDelayed(this, interval);
            }
        };

        public AmbientGlowView(Context ctx, SyncEngine sync, boolean cosmicMode) {
            this(ctx, sync, cosmicMode ? MODE_COSMIC : MODE_HALO);
        }

        public AmbientGlowView(Context ctx, SyncEngine sync, int mode) {
            super(ctx);
            this.sync = sync;
            this.mode = mode;
        }

        public void setAccentColor(int col) {
            this.accentColor = col;
            invalidate();
        }

        public void setActive(boolean on) {
            this.active = on;
            h.removeCallbacks(frame);
            invalidate();
            if (on && !"eco".equals(sync.getPerfMode())) {
                long interval = (mode == MODE_COSMIC) ? 120L : (mode == MODE_HALO ? 80L : 65L);
                h.postDelayed(frame, interval);
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (mode == MODE_COSMIC && w > 0 && h > 0) {
                float glowR = Math.min(w, h) * 0.44f;
                cosmicGlowA = new RadialGradient(w * 0.72f, h * 0.32f, glowR, Color.argb(44, 255, 118, 88), Color.TRANSPARENT, Shader.TileMode.CLAMP);
                cosmicGlowB = new RadialGradient(w * 0.18f, h * 0.76f, glowR * 0.85f, Color.argb(38, 168, 120, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            setActive(false);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hPx = getHeight();
            if (w <= 0 || hPx <= 0) return;
            double t = "eco".equals(sync.getPerfMode()) ? 0.65 : (System.currentTimeMillis() * 0.0014);
            if (mode == MODE_COSMIC) {
                float glowR = Math.min(w, hPx) * 0.44f;
                p.setStyle(Paint.Style.FILL);
                p.setShader(cosmicGlowA);
                c.drawCircle(w * 0.72f, hPx * 0.32f, glowR, p);
                p.setShader(cosmicGlowB);
                c.drawCircle(w * 0.18f, hPx * 0.76f, glowR * 0.85f, p);
                p.setShader(null);

                // Scorpius constellation star map across the sky
                float[][] scStars = {
                    {0.16f, 0.22f}, {0.21f, 0.34f}, {0.24f, 0.48f},
                    {0.34f, 0.38f}, {0.46f, 0.44f}, {0.58f, 0.56f},
                    {0.65f, 0.70f}, {0.74f, 0.77f}, {0.83f, 0.73f}, {0.86f, 0.62f}
                };
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.6f);
                p.setColor(Color.argb(46, 255, 213, 132));
                c.drawLine(scStars[0][0] * w, scStars[0][1] * hPx, scStars[3][0] * w, scStars[3][1] * hPx, p);
                c.drawLine(scStars[1][0] * w, scStars[1][1] * hPx, scStars[3][0] * w, scStars[3][1] * hPx, p);
                c.drawLine(scStars[2][0] * w, scStars[2][1] * hPx, scStars[3][0] * w, scStars[3][1] * hPx, p);
                for (int si = 3; si < scStars.length - 1; si++) {
                    c.drawLine(scStars[si][0] * w, scStars[si][1] * hPx, scStars[si + 1][0] * w, scStars[si + 1][1] * hPx, p);
                }

                p.setStyle(Paint.Style.FILL);
                for (int si = 0; si < scStars.length; si++) {
                    float pulse = 0.5f + 0.5f * (float) Math.sin(t * 1.9 + si * 0.9);
                    boolean antares = (si == 4);
                    p.setColor(antares ? Color.argb(Math.round(170 + 80 * pulse), 255, 146, 102) : Color.argb(Math.round(120 + 95 * pulse), 255, 224, 165));
                    c.drawCircle(scStars[si][0] * w, scStars[si][1] * hPx, antares ? (4.4f + 1.4f * pulse) : (2.2f + 0.8f * pulse), p);
                }
                for (int i = 0; i < 18; i++) {
                    float sx = ((i * 197 + 43) % 100) / 100f * w;
                    float sy = ((i * 131 + 19) % 100) / 100f * hPx;
                    int alpha = 45 + Math.round(125f * (float) (0.5 + 0.5 * Math.sin(t * 1.7 + i * 1.3)));
                    p.setColor(Color.argb(alpha, (i % 3 == 0) ? 255 : 210, (i % 3 == 0) ? 215 : 195, (i % 3 == 0) ? 160 : 255));
                    c.drawCircle(sx, sy, (i % 4 == 0) ? 2.6f : 1.6f, p);
                }
            } else if (mode == MODE_REEDED) {
                float ox = w * (0.28f + 0.12f * (float) Math.sin(t * 0.55));
                float oy = hPx * (0.34f + 0.10f * (float) Math.cos(t * 0.48));
                float ox2 = w * (0.76f + 0.10f * (float) Math.cos(t * 0.42));
                float oy2 = hPx * (0.68f + 0.12f * (float) Math.sin(t * 0.52));
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb(38, 120, 240, 200));
                c.drawCircle(ox, oy, Math.min(w, hPx) * 0.44f, p);
                p.setColor(Color.argb(32, 92, 165, 255));
                c.drawCircle(ox2, oy2, Math.min(w, hPx) * 0.38f, p);
                int cols = 14;
                float bw = w / (float) cols;
                for (int i = 0; i < cols; i++) {
                    float wave = 0.5f + 0.5f * (float) Math.sin(t * 1.15 - i * 0.48);
                    p.setColor(Color.argb(Math.round(8f + wave * 18f), 255, 255, 255));
                    c.drawRect(i * bw, 0, i * bw + bw * 0.45f, hPx, p);
                }
            } else if (mode == MODE_RESONANCE) {
                int cols = 20, rows = 10;
                float cw = w / (float) cols, rh = hPx / (float) rows;
                int r = Color.red(accentColor), g = Color.green(accentColor), b = Color.blue(accentColor);
                p.setStyle(Paint.Style.FILL);
                for (int ry = 0; ry < rows; ry++) {
                    for (int rx = 0; rx < cols; rx++) {
                        float phase = (float) Math.sin(t * 1.5 - rx * 0.36 + ry * 0.30);
                        float rad = (Math.min(cw, rh) * 0.22f) * (0.35f + 0.65f * Math.max(0f, phase));
                        if (rad > 1.0f) {
                            p.setColor(Color.argb(Math.round(14f + 26f * Math.max(0f, phase)), r, g, b));
                            c.drawCircle((rx + 0.5f) * cw, (ry + 0.5f) * rh, rad, p);
                        }
                    }
                }
            } else if (mode == MODE_MATRIX) {
                int cols = 14, rows = 8;
                float cw = w / (float) cols, rh = hPx / (float) rows;
                p.setStyle(Paint.Style.FILL);
                for (int ry = 0; ry < rows; ry++) {
                    for (int rx = 0; rx < cols; rx++) {
                        float wv = 0.5f + 0.5f * (float) Math.sin(t * 1.3 - rx * 0.45 - ry * 0.35);
                        p.setColor(Color.argb(Math.round(14f + wv * 32f), 94, 247, 197));
                        c.drawCircle((rx + 0.5f) * cw, (ry + 0.5f) * rh, 1.8f + wv * 2.1f, p);
                    }
                }
            } else {
                float cx = w * 0.5f, cy = hPx * 0.5f;
                float r = Math.min(w, hPx) * (0.43f + 0.04f * (float) Math.sin(t * 2.1));
                p.setStyle(Paint.Style.FILL);
                p.setColor(accentColor);
                p.setAlpha(68);
                c.drawCircle(cx, cy, r, p);
                p.setAlpha(115);
                c.drawCircle(cx, cy, r * 0.78f, p);
                p.setAlpha(255);
            }
        }
    }

    // =========================================================================
    // 1. HOME PANEL — EXACT APPLE HOMEVIEW 2x2 GRID
    // =========================================================================
    public static final class HomePanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final AmbientGlowView homeMotionBg;
        private final LinearLayout twoRows, topRow, botRow, statsCol;
        private final FrameLayout heroCard, photoTile;
        private final LinearLayout nowCard;
        private final TickRingView tickRing;
        private final TextView dayTv, timeTv, bottomInfoTv;
        private final TextView cpuValTv, ramValTv, ramSubTv, diskValTv, diskSubTv, netValTv, netSubTv;
        private final TextView musicTitleTv, musicArtistTv;
        private final RoundedImageView homePhotoIv, albumIv;
        private final GlyphView playGlyph, albumFallbackGlyph;
        private final FrameLayout albumBox;
        private final Button focusPillBtn;
        private String loadedWp = "";
        private String loadedArtId = "";
        private String appliedLayout = "";
        private boolean isPortrait = false;

        public HomePanel(final DashboardViews ui) {
            this.ui = ui;
            int[] pal = ui.getThemeColors();
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = h > w && w > 0;
                    if (p != isPortrait) {
                        isPortrait = p;
                        post(new Runnable() {
                            @Override public void run() { applyResponsiveLayout(); }
                        });
                    }
                }
            };
            root.setBackgroundColor(pal[0]);
            homeMotionBg = new AmbientGlowView(ui.ctx, ui.sync, AmbientGlowView.MODE_REEDED);
            root.addView(homeMotionBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            twoRows = new LinearLayout(ui.ctx);
            twoRows.setOrientation(LinearLayout.VERTICAL);
            twoRows.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));

            // TOP ROW: Hero Clock (Left) | 2x2 Stat Tiles (Right)
            topRow = new LinearLayout(ui.ctx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);

            // Top-Left: Hero Clock Card with Tick-Ring
            heroCard = new FrameLayout(ui.ctx);
            heroCard.setBackground(roundRect(pal[1], pal[5], ui.dp(26), ui.dp(1)));
            tickRing = new TickRingView(ui.ctx);
            tickRing.setTickColor(pal[3]);
            heroCard.addView(tickRing, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout heroInner = new LinearLayout(ui.ctx);
            heroInner.setOrientation(LinearLayout.VERTICAL);
            heroInner.setGravity(Gravity.CENTER);
            heroInner.setPadding(ui.dp(22), ui.dp(8), ui.dp(22), ui.dp(8));
            dayTv = ui.makeLabel("Sunday, Dec 20", 13, pal[3], false);
            dayTv.setSingleLine(true);
            dayTv.setGravity(Gravity.CENTER);
            timeTv = ui.makeLabel("10:09", 44, pal[2], true);
            timeTv.setSingleLine(true);
            timeTv.setGravity(Gravity.CENTER);
            if (Build.VERSION.SDK_INT >= 21) Api21Compat.setLetterSpacing(timeTv, -0.04f);
            LinearLayout botLine = new LinearLayout(ui.ctx);
            botLine.setOrientation(LinearLayout.HORIZONTAL);
            botLine.setGravity(Gravity.CENTER);
            botLine.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), 0);
            bottomInfoTv = ui.makeLabel("Make room for focus", 12, pal[3], false);
            bottomInfoTv.setSingleLine(true);
            bottomInfoTv.setMaxWidth(ui.dp(156));
            bottomInfoTv.setEllipsize(TextUtils.TruncateAt.END);
            focusPillBtn = ui.makePillBtn("Focus", Color.parseColor("#2A808090"), pal[2]);
            focusPillBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onNavigate("focus"); }
            });
            LinearLayout.LayoutParams biLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            biLp.rightMargin = ui.dp(8);
            botLine.addView(bottomInfoTv, biLp);
            botLine.addView(focusPillBtn);
            LinearLayout.LayoutParams hcWrap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hcWrap.gravity = Gravity.CENTER_HORIZONTAL;
            heroInner.addView(dayTv, hcWrap);
            heroInner.addView(timeTv, hcWrap);
            heroInner.addView(botLine, hcWrap);
            heroCard.addView(heroInner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView sigTv = ui.makeLabel("© 2026 Dhruv Aggarwal · All rights reserved", 9f, pal[3], false);
            sigTv.setAlpha(0.76f);
            FrameLayout.LayoutParams sigLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            sigLp.bottomMargin = ui.dp(8);
            heroCard.addView(sigTv, sigLp);

            heroCard.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onNavigate("clock"); }
            });

            LinearLayout.LayoutParams halfLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            halfLp.rightMargin = ui.dp(12);
            topRow.addView(heroCard, halfLp);

            // Top-Right: 2x2 Stats Grid (exact homeview.css colors: White active CPU card + dark Memory/Storage/Network)
            statsCol = new LinearLayout(ui.ctx);
            statsCol.setOrientation(LinearLayout.VERTICAL);

            LinearLayout sRow1 = new LinearLayout(ui.ctx);
            sRow1.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout cpuTile = buildStatTile("CPU", Color.parseColor("#F5F5F7"), Color.parseColor("#1D1D1F"), Color.parseColor("#464C54"), Color.parseColor("#E59B10"), GlyphView.CPU);
            cpuValTv = (TextView) cpuTile.getTag(R.id.tag_stat_val);
            cpuTile.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onNavigate("settings"); } });

            LinearLayout ramTile = buildStatTile("Memory", pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[2], pal[3], pal[3], GlyphView.RAM);
            ramValTv = (TextView) ramTile.getTag(R.id.tag_stat_val);
            ramSubTv = (TextView) ramTile.getTag(R.id.tag_stat_sub);
            LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            t1Lp.rightMargin = ui.dp(8);
            sRow1.addView(cpuTile, t1Lp);
            sRow1.addView(ramTile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            LinearLayout sRow2 = new LinearLayout(ui.ctx);
            sRow2.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout diskTile = buildStatTile("Storage", pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[2], pal[3], pal[3], GlyphView.DISK);
            diskValTv = (TextView) diskTile.getTag(R.id.tag_stat_val);
            diskSubTv = (TextView) diskTile.getTag(R.id.tag_stat_sub);

            LinearLayout netTile = buildStatTile("Network", pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[2], pal[3], pal[3], GlyphView.NET);
            netValTv = (TextView) netTile.getTag(R.id.tag_stat_val);
            netSubTv = (TextView) netTile.getTag(R.id.tag_stat_sub);
            sRow2.addView(diskTile, t1Lp);
            sRow2.addView(netTile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            LinearLayout.LayoutParams sr1Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            sr1Lp.bottomMargin = ui.dp(8);
            statsCol.addView(sRow1, sr1Lp);
            statsCol.addView(sRow2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            topRow.addView(statsCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            trLp.bottomMargin = ui.dp(12);
            twoRows.addView(topRow, trLp);

            // BOTTOM ROW: Photo Tile (Left) | Crimson Now Playing Card (Right)
            botRow = new LinearLayout(ui.ctx);
            botRow.setOrientation(LinearLayout.HORIZONTAL);

            photoTile = new FrameLayout(ui.ctx);
            photoTile.setBackground(roundRect(Color.parseColor("#24303A"), pal[5], ui.dp(26), ui.dp(1)));
            homePhotoIv = new RoundedImageView(ui.ctx, ui.dp(26));
            photoTile.addView(homePhotoIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View scrim = new View(ui.ctx);
            GradientDrawable scrimGd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Color.TRANSPARENT, Color.parseColor("#AA000000")});
            scrimGd.setCornerRadius(ui.dp(26));
            scrim.setBackground(scrimGd);
            FrameLayout.LayoutParams scLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(84), Gravity.BOTTOM);
            photoTile.addView(scrim, scLp);

            LinearLayout pLblRow = new LinearLayout(ui.ctx);
            pLblRow.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
            pLblRow.setGravity(Gravity.BOTTOM);
            TextView pLeft = ui.makeLabel("Photos", 15, Color.WHITE, true);
            TextView pRight = ui.makeLabel("View", 14, Color.parseColor("#E5E5EA"), false);
            pLblRow.addView(pLeft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pLblRow.addView(pRight);
            photoTile.addView(pLblRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            photoTile.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onNavigate("photos"); }
            });
            botRow.addView(photoTile, halfLp);

            // Bottom-Right: Exact Crimson Apple Music Card (#C22539 -> #6D1221)
            nowCard = new LinearLayout(ui.ctx);
            nowCard.setOrientation(LinearLayout.VERTICAL);
            nowCard.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16));
            nowCard.setBackground(gradientRect(Color.parseColor("#C22539"), Color.parseColor("#6D1221"), Color.parseColor("#29FFFFFF"), ui.dp(26), ui.dp(1)));

            LinearLayout nowTop = new LinearLayout(ui.ctx);
            nowTop.setGravity(Gravity.TOP);
            albumBox = new FrameLayout(ui.ctx);
            albumBox.setBackground(roundRect(Color.parseColor("#44000000"), Color.TRANSPARENT, ui.dp(14), 0));
            albumFallbackGlyph = new GlyphView(ui.ctx, GlyphView.MUSIC, Color.parseColor("#D8FFFFFF"));
            albumIv = new RoundedImageView(ui.ctx, ui.dp(14));
            albumIv.setVisibility(View.GONE);
            albumBox.addView(albumFallbackGlyph, new FrameLayout.LayoutParams(ui.dp(34), ui.dp(34), Gravity.CENTER));
            albumBox.addView(albumIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            nowTop.addView(albumBox, new LinearLayout.LayoutParams(ui.dp(76), ui.dp(76)));
            nowTop.addView(new View(ui.ctx), new LinearLayout.LayoutParams(0, 1, 1f));

            FrameLayout badgeCircle = new FrameLayout(ui.ctx);
            badgeCircle.setBackground(roundRect(Color.parseColor("#30FFFFFF"), Color.TRANSPARENT, ui.dp(14), 0));
            badgeCircle.addView(new GlyphView(ui.ctx, GlyphView.MUSIC, Color.WHITE), new FrameLayout.LayoutParams(ui.dp(16), ui.dp(16), Gravity.CENTER));
            nowTop.addView(badgeCircle, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));
            nowCard.addView(nowTop, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout nowBot = new LinearLayout(ui.ctx);
            nowBot.setGravity(Gravity.BOTTOM | Gravity.CENTER_VERTICAL);
            LinearLayout nTxt = new LinearLayout(ui.ctx);
            nTxt.setOrientation(LinearLayout.VERTICAL);
            musicTitleTv = ui.makeLabel("Nothing playing yet", 20, Color.WHITE, true);
            musicTitleTv.setSingleLine(true);
            musicTitleTv.setEllipsize(TextUtils.TruncateAt.END);
            musicArtistTv = ui.makeLabel("Open a music player on PC", 14, Color.parseColor("#CCFFFFFF"), false);
            musicArtistTv.setSingleLine(true);
            musicArtistTv.setEllipsize(TextUtils.TruncateAt.END);
            nTxt.addView(musicTitleTv);
            nTxt.addView(musicArtistTv);
            LinearLayout.LayoutParams ntLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ntLp.rightMargin = ui.dp(10);
            nowBot.addView(nTxt, ntLp);

            FrameLayout playCircle = new FrameLayout(ui.ctx);
            playCircle.setBackground(roundRect(Color.WHITE, Color.TRANSPARENT, ui.dp(24), 0));
            playGlyph = new GlyphView(ui.ctx, GlyphView.PLAY, Color.parseColor("#A11423"));
            playCircle.addView(playGlyph, new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
            playCircle.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendMedia("toggle"); }
            });
            nowBot.addView(playCircle, new LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)));
            nowCard.addView(nowBot);
            nowCard.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onNavigate("music"); }
            });
            botRow.addView(nowCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            twoRows.addView(botRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            root.addView(twoRows, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            applyResponsiveLayout();
        }

        private void applyResponsiveLayout() {
            String layout = ui.sync.getPrefs().getString("home_layout", "desk");
            if (ui.sync.getPrefs().getBoolean("auto_routines", false)) {
                int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                if (hr >= 22 || hr < 5) layout = "minimal";
                else if (hr >= 18) layout = "modular";
            }
            appliedLayout = layout;
            boolean minimal = "minimal".equals(layout);
            boolean modular = "modular".equals(layout);
            boolean photo = "photo".equals(layout);

            heroCard.setVisibility(photo ? View.GONE : View.VISIBLE);
            statsCol.setVisibility((minimal || modular || photo) ? View.GONE : View.VISIBLE);
            photoTile.setVisibility(minimal ? View.GONE : View.VISIBLE);
            nowCard.setVisibility(minimal ? View.VISIBLE : View.VISIBLE);
            botRow.setVisibility(View.VISIBLE);
            topRow.setVisibility(photo ? View.GONE : View.VISIBLE);
            timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, (minimal || modular) ? 54 : 44);

            int ori = isPortrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL;
            topRow.setOrientation(ori);
            botRow.setOrientation(ori);

            LinearLayout.LayoutParams heroLp = isPortrait
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (statsCol.getVisibility() == View.VISIBLE) {
                if (isPortrait) heroLp.bottomMargin = ui.dp(10);
                else heroLp.rightMargin = ui.dp(12);
            }
            heroCard.setLayoutParams(heroLp);

            LinearLayout.LayoutParams statsLp = isPortrait
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            statsCol.setLayoutParams(statsLp);

            LinearLayout.LayoutParams phLp = isPortrait
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, photo ? 2f : 1f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, photo ? 2f : 1f);
            if (nowCard.getVisibility() == View.VISIBLE) {
                if (isPortrait) phLp.bottomMargin = ui.dp(10);
                else phLp.rightMargin = ui.dp(12);
            }
            photoTile.setLayoutParams(phLp);

            LinearLayout.LayoutParams mcLp = isPortrait
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            nowCard.setLayoutParams(mcLp);

            if (topRow.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams trLp = (LinearLayout.LayoutParams) topRow.getLayoutParams();
                trLp.weight = minimal ? 1.45f : 1f;
                topRow.setLayoutParams(trLp);
            }

            if (botRow.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams brLp = (LinearLayout.LayoutParams) botRow.getLayoutParams();
                brLp.weight = minimal ? 0.55f : 1f;
                botRow.setLayoutParams(brLp);
            }
        }

        private LinearLayout buildStatTile(String title, int bg, int fgVal, int fgLbl, int iconColor, int glyph) {
            LinearLayout tile = new LinearLayout(ui.ctx);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            tile.setBackground(roundRect(bg, Color.parseColor("#1AFFFFFF"), ui.dp(20), ui.dp(1)));

            LinearLayout top = new LinearLayout(ui.ctx);
            top.setGravity(Gravity.CENTER_VERTICAL);
            GlyphView ic = new GlyphView(ui.ctx, glyph, iconColor);
            TextView lbl = ui.makeLabel(title, 13, fgLbl, true);
            lbl.setGravity(Gravity.RIGHT);
            top.addView(ic, new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
            top.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tile.addView(top);
            tile.addView(new View(ui.ctx), new LinearLayout.LayoutParams(1, 0, 1f));

            LinearLayout bot = new LinearLayout(ui.ctx);
            bot.setOrientation(LinearLayout.VERTICAL);
            TextView val = ui.makeLabel("--", 22, fgVal, true);
            val.setSingleLine(true);
            val.setEllipsize(TextUtils.TruncateAt.END);
            TextView sub = ui.makeLabel("", 11, fgLbl, false);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            bot.addView(val);
            bot.addView(sub);
            tile.addView(bot);

            tile.setTag(R.id.tag_stat_val, val);
            tile.setTag(R.id.tag_stat_sub, sub);
            return tile;
        }

        private void sendMedia(String act) {
            try {
                JSONObject o = new JSONObject();
                o.put("kind", "media");
                o.put("action", act);
                ui.sync.sendControl(o);
            } catch (Exception ignored) {}
        }

        public void setActive(boolean on) {
            if (homeMotionBg != null) homeMotionBg.setActive(on);
        }

        public void refresh() {
            String desired = ui.sync.getPrefs().getString("home_layout", "desk");
            if (ui.sync.getPrefs().getBoolean("auto_routines", false)) {
                int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                if (hr >= 22 || hr < 5) desired = "minimal";
                else if (hr >= 18) desired = "modular";
            }
            if (!desired.equals(appliedLayout)) applyResponsiveLayout();
            boolean use24 = ui.sync.getPrefs().getBoolean("time_24h", false);
            SimpleDateFormat tf = new SimpleDateFormat(use24 ? "HH:mm" : "h:mm", Locale.US);
            SimpleDateFormat apf = new SimpleDateFormat("a", Locale.US);
            SimpleDateFormat df = new SimpleDateFormat("EEEE, MMMM d", Locale.US);
            Date now = new Date();
            setIfDiff(dayTv, df.format(now));
            String hhmm = tf.format(now);
            if (use24) {
                setIfDiff(timeTv, hhmm);
            } else {
                String ap = apf.format(now);
                String full = hhmm + " " + ap;
                if (!full.equals(timeTv.getText().toString())) {
                    SpannableStringBuilder sb = new SpannableStringBuilder(full);
                    sb.setSpan(new RelativeSizeSpan(0.36f), hhmm.length(), full.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    timeTv.setText(sb);
                }
            }

            String info;
            if (ui.sync.getPrefs().getBoolean("auto_routines", false)) {
                int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                String phase = hr < 11 ? "Morning" : (hr < 18 ? "Work" : (hr < 22 ? "Evening" : "Night"));
                info = ui.sync.weatherAvailable
                    ? (phase + " · " + ui.sync.weatherTemp + "° " + ui.sync.weatherCond)
                    : (phase + " · " + (ui.sync.isConnected() ? ui.sync.getPcHostname() : "Offline"));
            } else {
                info = ui.sync.weatherAvailable
                    ? (ui.sync.weatherTemp + "° · " + ui.sync.weatherCond + (ui.sync.isConnected() ? "" : " (cached)"))
                    : (ui.sync.isConnected() ? ui.sync.getPcHostname() : "Offline");
            }
            setIfDiff(bottomInfoTv, info);

            if (!ui.sync.isConnected() || ui.sync.cpu < 0) {
                setIfDiff(cpuValTv, "--%");
                setIfDiff(ramValTv, "--%");
                setIfDiff(ramSubTv, "Offline");
                setIfDiff(diskValTv, "-- GB");
                setIfDiff(diskSubTv, "PC offline");
                setIfDiff(netValTv, "--");
                setIfDiff(netSubTv, "Up --");
            } else {
                setIfDiff(cpuValTv, String.format(Locale.US, "%.0f%%", ui.sync.cpu));
                setIfDiff(ramValTv, ui.sync.ramPct + "%");
                setIfDiff(ramSubTv, String.format(Locale.US, "%.0f/%.0f GB", ui.sync.ramUsedGb, ui.sync.ramTotalGb));
                setIfDiff(diskValTv, ui.sync.diskFreeGb + "GB");
                setIfDiff(diskSubTv, "free " + ui.sync.diskName);
                setIfDiff(netValTv, fmtSpeed(ui.sync.netDownBps));
                setIfDiff(netSubTv, "Up " + fmtSpeed(ui.sync.netUpBps));
            }

            setIfDiff(musicTitleTv, ui.sync.mediaTitle);
            setIfDiff(musicArtistTv, ui.sync.mediaArtist.length() > 0 ? ui.sync.mediaArtist : (ui.sync.mediaAvailable ? ui.sync.mediaStatus : "Open a music player on PC"));
            playGlyph.setGlyph("Playing".equals(ui.sync.mediaStatus) ? GlyphView.PAUSE : GlyphView.PLAY, Color.parseColor("#A11423"));

            if (ui.sync.mediaArtId != null && ui.sync.mediaArtId.length() > 0 && !ui.sync.mediaArtId.equals(loadedArtId)) {
                final String reqId = ui.sync.mediaArtId;
                loadedArtId = reqId;
                ui.sync.loadBitmapAsync("/api/media/art?id=" + reqId, 240, 240, false, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) {
                        if (reqId.equals(loadedArtId)) {
                            if (bmp != null) {
                                albumIv.setBitmap(bmp);
                                albumIv.setVisibility(View.VISIBLE);
                                albumFallbackGlyph.setVisibility(View.GONE);
                            } else {
                                loadedArtId = "";
                            }
                        }
                    }
                });
            } else if (ui.sync.mediaArtId == null || ui.sync.mediaArtId.length() == 0) {
                loadedArtId = "";
                albumIv.setVisibility(View.GONE);
                albumFallbackGlyph.setVisibility(View.VISIBLE);
            }

            String wp = ui.sync.getPrefs().getString("selected_wp", "/wallpapers/unsplash-starry-alp.jpg");
            if (!wp.equals(loadedWp)) {
                loadedWp = wp;
                ui.sync.loadBitmapAsync(wp, 640, 400, false, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) { if (bmp != null) homePhotoIv.setBitmap(bmp); }
                });
            }
        }
    }

    // =========================================================================
    // 2. PHOTOS / DEPTH CLOCK & WALLPAPER LIBRARY MODAL
    // =========================================================================
    public static final class PhotosPanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final ImageView bgPreview, fgPreview;
        private final TextView photoTimeTv;
        private final LinearLayout toolsRow, libModal, thumbGrid;
        private final HorizontalScrollView toolsScroll;
        private final Handler slideHandler = new Handler(Looper.getMainLooper());
        private final List<String> allUrls = new ArrayList<String>();
        private final List<String> allCats = new ArrayList<String>();
        private final List<String> visibleUrls = new ArrayList<String>();
        private String category = "all";
        private boolean slideshowOn = false;
        private int slideIndex = 0;

        private final Runnable slideTick = new Runnable() {
            @Override public void run() {
                if (!slideshowOn || visibleUrls.isEmpty()) return;
                slideIndex = (slideIndex + 1) % visibleUrls.size();
                selectUrl(visibleUrls.get(slideIndex));
                slideHandler.postDelayed(this, 20000L);
            }
        };

        public PhotosPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx);
            root.setBackgroundColor(Color.parseColor("#0B0E14"));

            // Z-order: 1) Background Photo -> 2) Huge Clock Numerals -> 3) Foreground PNG Depth Cutout
            bgPreview = new ImageView(ui.ctx);
            bgPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            root.addView(bgPreview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            photoTimeTv = new TextView(ui.ctx);
            photoTimeTv.setText("10:09");
            photoTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 96);
            photoTimeTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            photoTimeTv.setTextColor(Color.argb(195, 255, 245, 232));
            photoTimeTv.setShadowLayer(10f, 0f, 3f, Color.argb(135, 0, 0, 0));
            photoTimeTv.setGravity(Gravity.CENTER_HORIZONTAL);
            photoTimeTv.setPadding(0, ui.dp(14), 0, 0);
            root.addView(photoTimeTv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

            fgPreview = new ImageView(ui.ctx);
            fgPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fgPreview.setVisibility(View.GONE);
            root.addView(fgPreview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Floating compact tools row (matches #nt-p-tools, hidden when dock hides!)
            toolsRow = new LinearLayout(ui.ctx);
            toolsRow.setOrientation(LinearLayout.HORIZONTAL);
            toolsRow.setGravity(Gravity.CENTER);
            Button nextBtn = ui.makePillBtn("Next Photo", Color.parseColor("#DD121419"), Color.WHITE);
            Button libBtn = ui.makePillBtn("Wallpaper Library", Color.parseColor("#DD121419"), Color.WHITE);
            Button myPhotoBtn = ui.makePillBtn("My Depth Photo", Color.parseColor("#DD121419"), Color.WHITE);
            Button menuBtn = ui.makePillBtn("Menu", Color.parseColor("#DD121419"), Color.WHITE);

            nextBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!visibleUrls.isEmpty()) {
                        slideIndex = (slideIndex + 1) % visibleUrls.size();
                        selectUrl(visibleUrls.get(slideIndex));
                    }
                }
            });
            libBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    libModal.setVisibility(libModal.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                }
            });
            myPhotoBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { applyPersonalPhoto(); } });
            menuBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onRevealDock(); } });

            Button syncAllBtn = ui.makePillBtn("Save to Tablet", Color.parseColor("#DD121419"), Color.WHITE);
            syncAllBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Toast.makeText(ui.ctx, "Saving personal photos on tablet...", Toast.LENGTH_SHORT).show();
                    ui.sync.syncAllPhotosToTablet(new SyncEngine.DataCallback<String>() {
                        @Override public void onResult(String msg) {
                            Toast.makeText(ui.ctx, msg, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            });

            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.leftMargin = ui.dp(5);
            bp.rightMargin = ui.dp(5);
            toolsRow.addView(nextBtn, bp);
            toolsRow.addView(libBtn, bp);
            toolsRow.addView(myPhotoBtn, bp);
            toolsRow.addView(syncAllBtn, bp);
            toolsRow.addView(menuBtn, bp);

            toolsScroll = wrapScrollRow(ui.ctx, toolsRow);
            FrameLayout.LayoutParams trLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            trLp.bottomMargin = ui.dp(74);
            root.addView(toolsScroll, trLp);

            // Overlay Library Modal (#nt-modal style)
            libModal = new LinearLayout(ui.ctx);
            libModal.setOrientation(LinearLayout.VERTICAL);
            libModal.setBackground(roundRect(Color.parseColor("#F41C2028"), Color.parseColor("#33FFFFFF"), ui.dp(24), ui.dp(1)));
            libModal.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
            libModal.setVisibility(View.GONE);

            LinearLayout mHdr = new LinearLayout(ui.ctx);
            mHdr.setGravity(Gravity.CENTER_VERTICAL);
            mHdr.addView(ui.makeLabel("Wallpaper Library", 17, Color.WHITE, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final Button slBtn = ui.makePillBtn("Slideshow: Off", Color.parseColor("#2AFFFFFF"), Color.WHITE);
            slBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    slideshowOn = !slideshowOn;
                    slBtn.setText(slideshowOn ? "Slideshow: 20s" : "Slideshow: Off");
                    slideHandler.removeCallbacks(slideTick);
                    if (slideshowOn) slideHandler.postDelayed(slideTick, 20000L);
                }
            });
            Button clsBtn = ui.makePillBtn("Done", Color.parseColor("#0A84FF"), Color.WHITE);
            clsBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { libModal.setVisibility(View.GONE); } });
            mHdr.addView(slBtn, bp);
            mHdr.addView(clsBtn, bp);
            libModal.addView(mHdr);

            HorizontalScrollView catScroll = new HorizontalScrollView(ui.ctx);
            catScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout catRow = new LinearLayout(ui.ctx);
            catRow.setPadding(0, ui.dp(8), 0, ui.dp(8));
            String[] cats = {"all", "nature", "sky", "flowers", "glass", "city", "abstract", "ocean", "minimal", "album"};
            for (final String c : cats) {
                Button cb = ui.makePillBtn(c.substring(0, 1).toUpperCase(Locale.US) + c.substring(1), Color.parseColor("#242934"), Color.WHITE);
                cb.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { category = c; rebuildThumbStrip(); }
                });
                catRow.addView(cb, bp);
            }
            catScroll.addView(catRow);
            libModal.addView(catScroll);

            ScrollView gScroll = new ScrollView(ui.ctx);
            thumbGrid = new LinearLayout(ui.ctx);
            thumbGrid.setOrientation(LinearLayout.VERTICAL);
            gScroll.addView(thumbGrid);
            libModal.addView(gScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            FrameLayout.LayoutParams mlLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            mlLp.setMargins(ui.dp(34), ui.dp(24), ui.dp(34), ui.dp(84));
            root.addView(libModal, mlLp);

            String savedWp = ui.sync.getPrefs().getString("selected_wp", "/wallpapers/unsplash-starry-alp.jpg");
            selectUrl(savedWp);
        }

        public void setControlsVisible(boolean v) {
            toolsScroll.setVisibility(v ? View.VISIBLE : View.GONE);
        }

        public void updateClockText() {
            boolean use24 = ui.sync.getPrefs().getBoolean("time_24h", false);
            SimpleDateFormat tf = new SimpleDateFormat(use24 ? "HH:mm" : "h:mm", Locale.US);
            photoTimeTv.setText(tf.format(new Date()));
        }

        public void refreshList() {
            updateClockText();
            ui.sync.fetchWallpapersList(new SyncEngine.DataCallback<JSONArray>() {
                @Override public void onResult(JSONArray items) {
                    allUrls.clear();
                    allCats.clear();
                    if (items != null) {
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject o = items.optJSONObject(i);
                            if (o != null && o.has("url")) {
                                allUrls.add(o.optString("url"));
                                allCats.add(o.optString("category", "").toLowerCase(Locale.US));
                            }
                        }
                    }
                    if (ui.sync.album != null) {
                        for (int i = 0; i < ui.sync.album.length(); i++) {
                            allUrls.add(ui.sync.album.optString(i));
                            allCats.add("album");
                        }
                    }
                    rebuildThumbStrip();
                }
            });
        }

        private void rebuildThumbStrip() {
            visibleUrls.clear();
            for (int i = 0; i < allUrls.size(); i++) {
                String u = allUrls.get(i);
                String cat = i < allCats.size() ? allCats.get(i) : "";
                if ("all".equals(category)) visibleUrls.add(u);
                else if ("album".equals(category) && (u.startsWith("/album/") || "album".equals(cat))) visibleUrls.add(u);
                else if (cat.contains(category) || u.toLowerCase(Locale.US).contains(category)) visibleUrls.add(u);
            }
            if (visibleUrls.isEmpty()) visibleUrls.addAll(allUrls);
            thumbGrid.removeAllViews();
            LinearLayout row = null;
            for (int i = 0; i < visibleUrls.size(); i++) {
                if (i % 3 == 0) {
                    row = new LinearLayout(ui.ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(106));
                    rlp.bottomMargin = ui.dp(8);
                    thumbGrid.addView(row, rlp);
                }
                final String url = visibleUrls.get(i);
                final RoundedImageView iv = new RoundedImageView(ui.ctx, ui.dp(12));
                iv.setBackground(roundRect(Color.parseColor("#101217"), Color.parseColor("#33FFFFFF"), ui.dp(12), ui.dp(1)));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (i % 3 < 2) ilp.rightMargin = ui.dp(8);
                row.addView(iv, ilp);
                iv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        selectUrl(url);
                        libModal.setVisibility(View.GONE);
                    }
                });
                ui.sync.loadBitmapAsync(url, 180, 112, true, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) { if (bmp != null) iv.setBitmap(bmp); }
                });
            }
        }

        private void applyPersonalPhoto() {
            fgPreview.setVisibility(View.VISIBLE);
            ui.sync.loadBitmapAsync("/photo/background", 1024, 600, false, new SyncEngine.DataCallback<Bitmap>() {
                @Override public void onResult(Bitmap bmp) { if (bmp != null) bgPreview.setImageBitmap(bmp); }
            });
            ui.sync.loadBitmapAsync("/photo/foreground", 1024, 600, false, new SyncEngine.DataCallback<Bitmap>() {
                @Override public void onResult(Bitmap bmp) { if (bmp != null) fgPreview.setImageBitmap(bmp); }
            });
            ui.sync.getPrefs().edit().putString("selected_wp", "/photo/background").apply();
            ui.nav.onWallpaperSelected("/photo/background", "/photo/foreground");
            Toast.makeText(ui.ctx, "Depth photo active", Toast.LENGTH_SHORT).show();
        }

        private void selectUrl(final String url) {
            if ("/photo/background".equals(url)) {
                applyPersonalPhoto();
                return;
            }
            fgPreview.setVisibility(View.GONE);
            ui.sync.getPrefs().edit().putString("selected_wp", url).apply();
            ui.sync.loadBitmapAsync(url, 1024, 600, false, new SyncEngine.DataCallback<Bitmap>() {
                @Override public void onResult(Bitmap bmp) { if (bmp != null) bgPreview.setImageBitmap(bmp); }
            });
            ui.nav.onWallpaperSelected(url, null);
        }

        public void stopSlideshow() {
            slideshowOn = false;
            slideHandler.removeCallbacks(slideTick);
        }
    }

    // =========================================================================
    // 3. APPLE MUSIC FULL-SCREEN LYRICS PANEL (Matches Screenshot #8 & viewer.html)
    // =========================================================================
    public static final class MusicPanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final LinearLayout split, leftCol, rightCol, lyrToolsPill, fullHead;
        private final EqualizerView eqView;
        private final RoundedImageView artIv;
        private final GlyphView artFallback, playGlyph, expandGlyph, shuffleGlyph, repeatGlyph;
        private final FrameLayout artWrap, artBox, shuffleBtn, repeatBtn;
        private final TextView titleTv, artistTv, posTv, remTv, offsetTv, fullMetaTv, liveBtnTv, volReadoutTv, modeToggleTv, fontSizeTv;
        private final AppleSeekView seekBar;
        private final ScrollView lyricScroll;
        private final LinearLayout lyricContainer;
        private final Handler tickHandler = new Handler(Looper.getMainLooper());

        private String loadedTrackKey = "";
        private String loadedArtId = "";
        private boolean lyricsSyncedAvail = false;
        private boolean plainOverride = false;
        private int lyricScaleStep = 1; // 0=22sp, 1=26sp, 2=31sp
        private boolean isPortrait = false;
        private JSONArray syncedJsonCache = null;
        private String plainLyricsRaw = "";
        private final List<Double> lineTimes = new ArrayList<Double>();
        private final List<JSONArray> lineWords = new ArrayList<JSONArray>();
        private final List<TextView> lineViews = new ArrayList<TextView>();
        private int activeIdx = -1;
        private int lastActiveWordIdx = -1;
        private boolean userScrolledAway = false;
        private boolean fullLyricsMode = false;
        private boolean activeScreen = false;
        private boolean seekingTouch = false;
        private int currentBgColor = Color.parseColor("#141E1B");
        private final AmbientGlowView resBg;
        private AmbientGlowView artHalo;

        private final Runnable progressTick = new Runnable() {
            @Override public void run() {
                if (!activeScreen) return;
                updatePlaybackUi();
                long delay = ("Playing".equals(ui.sync.mediaStatus) && !"eco".equals(ui.sync.getPerfMode())) ? 220L : 850L;
                tickHandler.postDelayed(this, delay);
            }
        };

        public MusicPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = h > w && w > 0;
                    if (p != isPortrait) {
                        isPortrait = p;
                        post(new Runnable() {
                            @Override public void run() { applyResponsiveLayout(); }
                        });
                    }
                }
            };
            resBg = new AmbientGlowView(ui.ctx, ui.sync, AmbientGlowView.MODE_RESONANCE);
            root.addView(resBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            applyAmbientGradient(Color.parseColor("#182924"));

            split = new LinearLayout(ui.ctx);
            split.setOrientation(LinearLayout.HORIZONTAL);
            split.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16));

            // LEFT COLUMN (~42% width, borderless centered album art + borderless icon controls)
            leftCol = new LinearLayout(ui.ctx);
            leftCol.setOrientation(LinearLayout.VERTICAL);
            leftCol.setGravity(Gravity.CENTER);
            leftCol.setPadding(ui.dp(8), ui.dp(8), ui.dp(18), ui.dp(8));

            artWrap = new FrameLayout(ui.ctx);
            artHalo = new AmbientGlowView(ui.ctx, ui.sync, false);
            artHalo.setAccentColor(Color.parseColor("#5EF7C5"));
            artWrap.addView(artHalo, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            artBox = new FrameLayout(ui.ctx);
            artBox.setBackground(roundRect(Color.parseColor("#24FFFFFF"), Color.parseColor("#44FFFFFF"), ui.dp(16), ui.dp(1)));
            artFallback = new GlyphView(ui.ctx, GlyphView.MUSIC, Color.parseColor("#CBD8E7"));
            artIv = new RoundedImageView(ui.ctx, ui.dp(16));
            artIv.setVisibility(View.GONE);
            artBox.addView(artFallback, new FrameLayout.LayoutParams(ui.dp(56), ui.dp(56), Gravity.CENTER));
            artBox.addView(artIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            FrameLayout.LayoutParams abLp = new FrameLayout.LayoutParams(ui.dp(192), ui.dp(192), Gravity.CENTER);
            artWrap.addView(artBox, abLp);
            leftCol.addView(artWrap, new LinearLayout.LayoutParams(ui.dp(224), ui.dp(224)));

            titleTv = ui.makeLabel("Nothing playing", 20, Color.WHITE, true);
            titleTv.setGravity(Gravity.CENTER);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleTv.setPadding(0, ui.dp(12), 0, ui.dp(2));
            leftCol.addView(titleTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            artistTv = ui.makeLabel("-", 13, Color.parseColor("#A5FFFFFF"), false);
            artistTv.setGravity(Gravity.CENTER);
            artistTv.setSingleLine(true);
            artistTv.setEllipsize(TextUtils.TruncateAt.END);
            leftCol.addView(artistTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Apple Music thin capsule scrubber
            seekBar = new AppleSeekView(ui.ctx);
            seekBar.setSeekListener(new AppleSeekView.SeekListener() {
                @Override public void onSeekFraction(float frac) {
                    if (ui.sync.canSeek && ui.sync.mediaDuration > 0) {
                        try {
                            JSONObject o = new JSONObject();
                            o.put("kind", "media");
                            o.put("action", "seek");
                            o.put("position", frac * ui.sync.mediaDuration);
                            ui.sync.sendControl(o);
                        } catch (Exception ignored) {}
                    }
                }
            });
            LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(ui.dp(250), ui.dp(20));
            sblp.topMargin = ui.dp(10);
            leftCol.addView(seekBar, sblp);

            LinearLayout tRow = new LinearLayout(ui.ctx);
            posTv = ui.makeLabel("0:00", 11, Color.parseColor("#99FFFFFF"), true);
            remTv = ui.makeLabel("-0:00", 11, Color.parseColor("#99FFFFFF"), true);
            tRow.addView(posTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tRow.addView(remTv);
            leftCol.addView(tRow, new LinearLayout.LayoutParams(ui.dp(248), ViewGroup.LayoutParams.WRAP_CONTENT));

            // Canvas equalizer visualizer (0 relayouts per frame)
            eqView = new EqualizerView(ui.ctx);
            LinearLayout.LayoutParams visLp = new LinearLayout.LayoutParams(ui.dp(116), ui.dp(14));
            visLp.topMargin = ui.dp(6);
            leftCol.addView(eqView, visLp);

            // Clean Apple Music transport strip: [Shuffle] Prev Play/Pause Next [Repeat] Lyrics
            LinearLayout ctrlRow = new LinearLayout(ui.ctx);
            ctrlRow.setGravity(Gravity.CENTER);
            ctrlRow.setPadding(0, ui.dp(4), 0, 0);

            shuffleBtn = new FrameLayout(ui.ctx);
            shuffleGlyph = new GlyphView(ui.ctx, GlyphView.SHUFFLE, Color.parseColor("#99FFFFFF"));
            shuffleBtn.addView(shuffleGlyph, new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            shuffleBtn.setVisibility(View.GONE);

            FrameLayout prevBtn = makeIconBtn(GlyphView.PREV, 42, Color.TRANSPARENT);
            FrameLayout playBtnWrap = new FrameLayout(ui.ctx);
            playGlyph = new GlyphView(ui.ctx, GlyphView.PLAY, Color.WHITE);
            playBtnWrap.addView(playGlyph, new FrameLayout.LayoutParams(ui.dp(28), ui.dp(28), Gravity.CENTER));
            FrameLayout nextBtn = makeIconBtn(GlyphView.NEXT, 42, Color.TRANSPARENT);

            repeatBtn = new FrameLayout(ui.ctx);
            repeatGlyph = new GlyphView(ui.ctx, GlyphView.REPEAT, Color.parseColor("#99FFFFFF"));
            repeatBtn.addView(repeatGlyph, new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            repeatBtn.setVisibility(View.GONE);

            FrameLayout lyrBtn = makeIconBtn(GlyphView.LYRICS, 36, Color.parseColor("#30FFFFFF"));

            shuffleBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("shuffle"); } });
            prevBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("previous"); } });
            playBtnWrap.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("toggle"); } });
            nextBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("next"); } });
            repeatBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("repeat"); } });
            lyrBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { toggleFullLyrics(); }
            });

            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40));
            icLp.leftMargin = ui.dp(3);
            icLp.rightMargin = ui.dp(3);
            ctrlRow.addView(shuffleBtn, icLp);
            ctrlRow.addView(prevBtn, icLp);
            ctrlRow.addView(playBtnWrap, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(44)));
            ctrlRow.addView(nextBtn, icLp);
            ctrlRow.addView(repeatBtn, icLp);
            ctrlRow.addView(lyrBtn, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(34)));
            leftCol.addView(ctrlRow);

            // Compact Volume Strip (- | Speaker % | +)
            LinearLayout volRow = new LinearLayout(ui.ctx);
            volRow.setGravity(Gravity.CENTER);
            volRow.setPadding(0, ui.dp(4), 0, 0);
            TextView volDn = makeTinyBtn("−", Color.parseColor("#D5FFFFFF"));
            FrameLayout spkBtn = makeIconBtn(GlyphView.SPEAKER, 30, Color.TRANSPARENT);
            volReadoutTv = ui.makeLabel("Vol", 11, Color.parseColor("#99FFFFFF"), true);
            volReadoutTv.setPadding(ui.dp(4), 0, ui.dp(4), 0);
            TextView volUp = makeTinyBtn("+", Color.parseColor("#D5FFFFFF"));
            volDn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { volAction("down"); } });
            spkBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { volAction("mute"); } });
            volUp.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { volAction("up"); } });
            volRow.addView(volDn);
            volRow.addView(spkBtn, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(28)));
            volRow.addView(volReadoutTv);
            volRow.addView(volUp);
            leftCol.addView(volRow);

            split.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));

            // RIGHT COLUMN (~58% width): Large glowing borderless Apple Music Lyrics
            rightCol = new LinearLayout(ui.ctx);
            rightCol.setOrientation(LinearLayout.VERTICAL);

            fullHead = new LinearLayout(ui.ctx);
            fullHead.setGravity(Gravity.CENTER_VERTICAL);
            fullHead.setPadding(ui.dp(8), 0, ui.dp(92), ui.dp(10));
            fullHead.setVisibility(View.GONE);
            fullMetaTv = ui.makeLabel("Now Playing", 15, Color.parseColor("#E0FFFFFF"), true);
            fullHead.addView(fullMetaTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            rightCol.addView(fullHead);

            lyricScroll = new ScrollView(ui.ctx);
            lyricScroll.setVerticalScrollBarEnabled(false);
            lyricContainer = new LinearLayout(ui.ctx);
            lyricContainer.setOrientation(LinearLayout.VERTICAL);
            lyricContainer.setClipToPadding(false);
            lyricContainer.setClipChildren(false);
            lyricContainer.setPadding(ui.dp(14), ui.dp(80), ui.dp(32), ui.dp(150));
            lyricScroll.addView(lyricContainer, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            lyricScroll.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, MotionEvent e) {
                    if (e.getAction() == MotionEvent.ACTION_MOVE) {
                        userScrolledAway = true;
                        liveBtnTv.setVisibility(View.VISIBLE);
                    }
                    return false;
                }
            });
            rightCol.addView(lyricScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            split.addView(rightCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f));
            root.addView(split, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Top-Right discrete floating circular Expand & Menu buttons (#nt-m-top)
            LinearLayout topRight = new LinearLayout(ui.ctx);
            FrameLayout expBtn = new FrameLayout(ui.ctx);
            expBtn.setBackground(roundRect(Color.parseColor("#24FFFFFF"), Color.TRANSPARENT, ui.dp(19), 0));
            expandGlyph = new GlyphView(ui.ctx, GlyphView.EXPAND, Color.WHITE);
            expBtn.addView(expandGlyph, new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            expBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleFullLyrics(); } });

            FrameLayout menuBtn = new FrameLayout(ui.ctx);
            menuBtn.setBackground(roundRect(Color.parseColor("#24FFFFFF"), Color.TRANSPARENT, ui.dp(19), 0));
            menuBtn.addView(new GlyphView(ui.ctx, GlyphView.HOME, Color.WHITE), new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER));
            menuBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onRevealDock(); } });

            LinearLayout.LayoutParams trBtnLp = new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38));
            trBtnLp.leftMargin = ui.dp(8);
            topRight.addView(expBtn, trBtnLp);
            topRight.addView(menuBtn, trBtnLp);
            FrameLayout.LayoutParams trWrap = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
            trWrap.topMargin = ui.dp(14);
            trWrap.rightMargin = ui.dp(18);
            root.addView(topRight, trWrap);

            // Bottom-Right discrete lyrics offset, size, plain/sync & Live floating pill
            lyrToolsPill = new LinearLayout(ui.ctx);
            lyrToolsPill.setGravity(Gravity.CENTER_VERTICAL);
            lyrToolsPill.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
            lyrToolsPill.setBackground(roundRect(Color.parseColor("#E6121614"), Color.parseColor("#2DFFFFFF"), ui.dp(999), ui.dp(1)));
            TextView m25 = makeTinyBtn("-0.25s", Color.WHITE);
            offsetTv = ui.makeLabel("+2.75s", 12, Color.parseColor("#D5DCE6"), true);
            TextView p25 = makeTinyBtn("+0.25s", Color.WHITE);
            fontSizeTv = makeTinyBtn("Aa", Color.parseColor("#D5DCE6"));
            modeToggleTv = makeTinyBtn("Plain", Color.parseColor("#D5DCE6"));
            TextView refreshLyrBtn = makeTinyBtn("Reload", Color.parseColor("#D5DCE6"));
            liveBtnTv = makeTinyBtn("Live", Color.parseColor("#FFD60A"));
            liveBtnTv.setVisibility(View.GONE);
            m25.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { nudgeOffset(-0.25f); } });
            p25.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { nudgeOffset(0.25f); } });
            fontSizeTv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { cycleLyricFontSize(); } });
            modeToggleTv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { togglePlainMode(); } });
            refreshLyrBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { reloadCurrentLyrics(); } });
            liveBtnTv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    userScrolledAway = false;
                    liveBtnTv.setVisibility(View.GONE);
                    scrollToActive(true);
                }
            });
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.leftMargin = ui.dp(4);
            tp.rightMargin = ui.dp(4);
            lyrToolsPill.addView(m25);
            lyrToolsPill.addView(offsetTv, tp);
            lyrToolsPill.addView(p25);
            lyrToolsPill.addView(fontSizeTv, tp);
            lyrToolsPill.addView(modeToggleTv, tp);
            lyrToolsPill.addView(refreshLyrBtn, tp);
            lyrToolsPill.addView(liveBtnTv, tp);
            FrameLayout.LayoutParams ltp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.RIGHT);
            ltp.bottomMargin = ui.dp(74);
            ltp.rightMargin = ui.dp(14);
            lyrToolsPill.setVisibility(View.GONE);
            root.addView(lyrToolsPill, ltp);
            updateOffsetLabel();
        }

        private FrameLayout makeIconBtn(int glyph, int sizeDp, int bg) {
            FrameLayout f = new FrameLayout(ui.ctx);
            if (bg != Color.TRANSPARENT) f.setBackground(roundRect(bg, Color.TRANSPARENT, ui.dp(9), 0));
            f.addView(new GlyphView(ui.ctx, glyph, Color.parseColor("#E6FFFFFF")), new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
            return f;
        }

        private TextView makeTinyBtn(String txt, int col) {
            TextView tv = ui.makeLabel(txt, 12, col, true);
            tv.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));
            return tv;
        }

        private void toggleFullLyrics() {
            fullLyricsMode = !fullLyricsMode;
            applyResponsiveLayout();
        }

        private void applyResponsiveLayout() {
            leftCol.setVisibility(fullLyricsMode ? View.GONE : View.VISIBLE);
            fullHead.setVisibility(fullLyricsMode ? View.VISIBLE : View.GONE);
            expandGlyph.setGlyph(fullLyricsMode ? GlyphView.CLOSE : GlyphView.EXPAND, Color.WHITE);
            if (fullLyricsMode) {
                split.setOrientation(LinearLayout.HORIZONTAL);
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                return;
            }
            if (isPortrait) {
                split.setOrientation(LinearLayout.VERTICAL);
                leftCol.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f));
                artWrap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(146), ui.dp(146)));
                artBox.setLayoutParams(new FrameLayout.LayoutParams(ui.dp(120), ui.dp(120), Gravity.CENTER));
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            } else {
                split.setOrientation(LinearLayout.HORIZONTAL);
                leftCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));
                artWrap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(224), ui.dp(224)));
                artBox.setLayoutParams(new FrameLayout.LayoutParams(ui.dp(192), ui.dp(192), Gravity.CENTER));
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f));
            }
        }

        private void cycleLyricFontSize() {
            lyricScaleStep = (lyricScaleStep + 1) % 3;
            int sp = lyricScaleStep == 0 ? 22 : (lyricScaleStep == 1 ? 26 : 31);
            for (TextView tv : lineViews) tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            fontSizeTv.setText(lyricScaleStep == 0 ? "Aa S" : (lyricScaleStep == 1 ? "Aa M" : "Aa L"));
            scrollToActive(false);
        }

        private void togglePlainMode() {
            plainOverride = !plainOverride;
            modeToggleTv.setText(plainOverride ? "Sync" : "Plain");
            renderLyricsFromCache();
        }

        private void reloadCurrentLyrics() {
            if (!ui.sync.mediaAvailable || "Nothing playing".equals(ui.sync.mediaTitle)) return;
            loadedTrackKey = "";
            fetchLyrics(true);
        }

        private void applyAmbientGradient(int accentBg) {
            currentBgColor = accentBg;
            GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{accentBg, Color.parseColor("#0B0E11")});
            root.setBackground(gd);
            if (artHalo != null) artHalo.setAccentColor(accentBg);
            if (resBg != null) resBg.setAccentColor(accentBg);
        }

        public void setControlsVisible(boolean v) {
            lyrToolsPill.setVisibility(v ? View.VISIBLE : View.GONE);
        }

        private void mediaAction(String act) {
            try {
                JSONObject o = new JSONObject();
                o.put("kind", "media");
                o.put("action", act);
                ui.sync.sendControl(o);
            } catch (Exception ignored) {}
        }

        private void volAction(String act) {
            try {
                JSONObject o = new JSONObject();
                o.put("kind", "volume");
                o.put("action", act);
                ui.sync.sendControl(o);
            } catch (Exception ignored) {}
        }

        private void nudgeOffset(float delta) {
            ui.sync.setLyricOffset(ui.sync.getLyricOffset() + delta);
            updateOffsetLabel();
            activeIdx = -1;
            updatePlaybackUi();
        }

        private void updateOffsetLabel() {
            float off = ui.sync.getLyricOffset();
            offsetTv.setText(String.format(Locale.US, "%s%+.2fs", ui.sync.getMediaSourceShortLabel(), off));
        }

        public void setActive(boolean on) {
            activeScreen = on;
            tickHandler.removeCallbacks(progressTick);
            if (resBg != null) resBg.setActive(on);
            if (artHalo != null) artHalo.setActive(on && "Playing".equals(ui.sync.mediaStatus));
            if (on) {
                refresh();
                tickHandler.post(progressTick);
            }
        }

        public void refresh() {
            setIfDiff(titleTv, ui.sync.mediaTitle);
            String sub = ui.sync.mediaArtist;
            if (ui.sync.mediaAlbum.length() > 0) sub = sub + " — " + ui.sync.mediaAlbum;
            setIfDiff(artistTv, sub.length() > 0 ? sub : "Windows Audio");
            setIfDiff(fullMetaTv, ui.sync.mediaTitle + (ui.sync.mediaArtist.length() > 0 ? " — " + ui.sync.mediaArtist : ""));
            playGlyph.setGlyph("Playing".equals(ui.sync.mediaStatus) ? GlyphView.PAUSE : GlyphView.PLAY, Color.WHITE);
            shuffleBtn.setVisibility(ui.sync.canShuffle ? View.VISIBLE : View.GONE);
            shuffleGlyph.setGlyph(GlyphView.SHUFFLE, ui.sync.shuffleOn ? Color.parseColor("#FFD60A") : Color.parseColor("#99FFFFFF"));
            repeatBtn.setVisibility(ui.sync.canRepeat ? View.VISIBLE : View.GONE);
            repeatGlyph.setGlyph(GlyphView.REPEAT, !"None".equalsIgnoreCase(ui.sync.repeatMode) ? Color.parseColor("#FFD60A") : Color.parseColor("#99FFFFFF"));
            if (ui.sync.pcVolume >= 0) {
                setIfDiff(volReadoutTv, ui.sync.pcMuted ? "Mute" : (ui.sync.pcVolume + "%"));
            }

            if (ui.sync.mediaArtId != null && ui.sync.mediaArtId.length() > 0 && !ui.sync.mediaArtId.equals(loadedArtId)) {
                final String reqArtId = ui.sync.mediaArtId;
                loadedArtId = reqArtId;
                ui.sync.loadBitmapAsync("/api/media/art?id=" + reqArtId, 280, 280, false, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) {
                        if (reqArtId.equals(loadedArtId)) {
                            if (bmp != null) {
                                artIv.setBitmap(bmp);
                                artIv.setVisibility(View.VISIBLE);
                                artFallback.setVisibility(View.GONE);
                                applyAmbientGradient(sampleAmbientColor(bmp));
                            } else {
                                loadedArtId = "";
                            }
                        }
                    }
                });
            } else if (ui.sync.mediaArtId == null || ui.sync.mediaArtId.length() == 0) {
                if (loadedArtId.length() > 0) {
                    loadedArtId = "";
                    artIv.setVisibility(View.GONE);
                    artFallback.setVisibility(View.VISIBLE);
                    applyAmbientGradient(Color.parseColor("#182924"));
                }
            }
            if (artHalo != null) artHalo.setActive(activeScreen && "Playing".equals(ui.sync.mediaStatus));

            checkTrackChanged();
            updateOffsetLabel();
            updatePlaybackUi();
        }

        private void checkTrackChanged() {
            final String key = ui.sync.mediaTitle + "|" + ui.sync.mediaArtist;
            if (!ui.sync.mediaAvailable || "Nothing playing".equals(ui.sync.mediaTitle)) {
                loadedTrackKey = "";
                lineTimes.clear(); lineWords.clear(); lineViews.clear();
                lyricContainer.removeAllViews();
                addLyricRow(-1, null, "Play a song on Windows to see live lyrics", true);
                return;
            }
            if (key.equals(loadedTrackKey)) return;
            fetchLyrics(false);
        }

        private void fetchLyrics(boolean forceRefresh) {
            final String key = ui.sync.mediaTitle + "|" + ui.sync.mediaArtist;
            loadedTrackKey = key;
            activeIdx = -1;
            lastActiveWordIdx = -1;
            userScrolledAway = false;
            syncedJsonCache = null;
            plainLyricsRaw = "";
            liveBtnTv.setVisibility(View.GONE);
            lineTimes.clear(); lineWords.clear(); lineViews.clear();
            lyricContainer.removeAllViews();
            addLyricRow(-1, null, "Loading synced lyrics...", true);

            ui.sync.loadLyricsForTrack(ui.sync.mediaTitle, ui.sync.mediaArtist, forceRefresh, new SyncEngine.DataCallback<JSONObject>() {
                @Override public void onResult(JSONObject res) {
                    if (!key.equals(ui.sync.mediaTitle + "|" + ui.sync.mediaArtist)) return;
                    if (res == null || !res.optBoolean("available", false)) {
                        syncedJsonCache = null;
                        plainLyricsRaw = "";
                        lineTimes.clear(); lineWords.clear(); lineViews.clear();
                        lyricContainer.removeAllViews();
                        addLyricRow(-1, null, ui.sync.isConnected() ? "Lyrics unavailable for this track" : "Lyrics unavailable offline", true);
                        return;
                    }
                    syncedJsonCache = res.optJSONArray("synced");
                    plainLyricsRaw = res.optString("plain", "");
                    renderLyricsFromCache();
                }
            });
        }

        private void renderLyricsFromCache() {
            lineTimes.clear(); lineWords.clear(); lineViews.clear();
            lyricContainer.removeAllViews();
            activeIdx = -1;
            lastActiveWordIdx = -1;
            if (!plainOverride && syncedJsonCache != null && syncedJsonCache.length() > 0) {
                lyricsSyncedAvail = true;
                for (int i = 0; i < syncedJsonCache.length(); i++) {
                    JSONObject lineObj = syncedJsonCache.optJSONObject(i);
                    if (lineObj == null) continue;
                    double t = lineObj.has("time") ? lineObj.optDouble("time", 0) : lineObj.optDouble("t", 0);
                    String txt = lineObj.optString("text", "");
                    if (txt.trim().length() == 0) txt = "♪  ·  ♪";
                    addLyricRow(t, lineObj.optJSONArray("words"), txt, false);
                }
            } else {
                lyricsSyncedAvail = false;
                if (plainLyricsRaw != null && plainLyricsRaw.trim().length() > 0) {
                    String[] lines = plainLyricsRaw.split("\\r?\\n");
                    for (String l : lines) {
                        if (l.trim().length() > 0) addLyricRow(-1, null, l, true);
                    }
                } else if (syncedJsonCache != null && syncedJsonCache.length() > 0) {
                    for (int i = 0; i < syncedJsonCache.length(); i++) {
                        JSONObject lineObj = syncedJsonCache.optJSONObject(i);
                        if (lineObj == null) continue;
                        String txt = lineObj.optString("text", "");
                        if (txt.trim().length() > 0) addLyricRow(-1, null, txt, true);
                    }
                }
            }
            updatePlaybackUi();
            lyricScroll.postDelayed(new Runnable() {
                @Override public void run() { scrollToActive(true); }
            }, 90L);
        }

        private void addLyricRow(final double t, JSONArray words, String text, boolean plain) {
            final TextView tv = new TextView(ui.ctx);
            int baseSp = lyricScaleStep == 0 ? 22 : (lyricScaleStep == 1 ? 26 : 31);
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, plain ? Math.max(18, baseSp - 3) : baseSp);
            tv.setTextColor(Color.argb(plain ? 210 : 88, 255, 255, 255));
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10));
            tv.setLineSpacing(ui.dp(2), 1.12f);
            if (t >= 0) {
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (ui.sync.canSeek) {
                            try {
                                JSONObject o = new JSONObject();
                                o.put("kind", "media");
                                o.put("action", "seek");
                                o.put("position", Math.max(0, t - ui.sync.getLyricOffset()));
                                ui.sync.sendControl(o);
                            } catch (Exception ignored) {}
                        }
                    }
                });
            }
            lineTimes.add(t);
            lineWords.add(words);
            lineViews.add(tv);
            lyricContainer.addView(tv);
        }

        private void updatePlaybackUi() {
            double pos = ui.sync.getExtrapolatedMediaPos();
            double dur = ui.sync.mediaDuration;
            setIfDiff(posTv, fmtSec(pos));
            setIfDiff(remTv, "-" + fmtSec(Math.max(0, dur - pos)));
            if (!seekBar.isDragging()) {
                seekBar.setFraction(dur > 0 ? (float) (pos / dur) : 0f);
            }
            boolean playing = "Playing".equals(ui.sync.mediaStatus);
            boolean showVis = playing && !"eco".equals(ui.sync.getPerfMode());
            eqView.setVisibility(showVis ? View.VISIBLE : View.INVISIBLE);
            if (showVis) eqView.setPlaying(true);

            if (!lyricsSyncedAvail || lineTimes.isEmpty()) return;
            double off = playing ? ui.sync.getLyricOffset() : 0.0;
            double syncPos = pos + off;
            int nextIdx = -1;
            for (int i = 0; i < lineTimes.size(); i++) {
                if (lineTimes.get(i) <= syncPos) nextIdx = i;
                else break;
            }
            if (nextIdx != activeIdx) {
                int prevIdx = activeIdx;
                activeIdx = nextIdx;
                lastActiveWordIdx = -1;
                int start = (prevIdx >= 0 && prevIdx < lineViews.size()) ? Math.min(prevIdx, Math.max(0, activeIdx)) : 0;
                int end = (prevIdx >= 0 && prevIdx < lineViews.size()) ? Math.max(prevIdx, Math.max(0, activeIdx)) : (lineViews.size() - 1);
                for (int i = start; i <= end; i++) {
                    TextView v = lineViews.get(i);
                    v.setPivotX(0f);
                    v.setPivotY(v.getHeight() > 0 ? v.getHeight() * 0.5f : 24f);
                    if (i != activeIdx && i < lineWords.size() && lineWords.get(i) != null) {
                        v.setText(v.getText().toString());
                    }
                    if (i == activeIdx) {
                        v.setTextColor(Color.WHITE);
                        v.setScaleX(1.09f);
                        v.setScaleY(1.09f);
                    } else if (i > activeIdx) {
                        v.setTextColor(Color.argb(128, 255, 255, 255));
                        v.setScaleX(1.0f);
                        v.setScaleY(1.0f);
                    } else {
                        v.setTextColor(Color.argb(72, 255, 255, 255));
                        v.setScaleX(0.98f);
                        v.setScaleY(0.98f);
                    }
                }
                scrollToActive(false);
            }
            if (activeIdx >= 0 && activeIdx < lineWords.size()) {
                JSONArray words = lineWords.get(activeIdx);
                if (words != null && words.length() > 0) {
                    int wIdx = -1;
                    for (int i = 0; i < words.length(); i++) {
                        JSONObject wo = words.optJSONObject(i);
                        if (wo != null && wo.optDouble("time", 0) <= syncPos) wIdx = i;
                        else break;
                    }
                    if (wIdx != lastActiveWordIdx) {
                        lastActiveWordIdx = wIdx;
                        TextView tv = lineViews.get(activeIdx);
                        SpannableStringBuilder sb = new SpannableStringBuilder();
                        for (int i = 0; i < words.length(); i++) {
                            JSONObject wo = words.optJSONObject(i);
                            if (wo == null) continue;
                            String wt = wo.optString("text", "");
                            int s0 = sb.length();
                            sb.append(wt);
                            int s1 = sb.length();
                            int col = (i <= wIdx) ? Color.WHITE : Color.argb(130, 255, 255, 255);
                            sb.setSpan(new ForegroundColorSpan(col), s0, s1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            if (i + 1 < words.length()) sb.append(" ");
                        }
                        if (sb.length() > 0) tv.setText(sb);
                    }
                }
            }
        }

        private void scrollToActive(boolean force) {
            if ((userScrolledAway && !force) || activeIdx < 0 || activeIdx >= lineViews.size()) return;
            final View target = lineViews.get(activeIdx);
            lyricScroll.post(new Runnable() {
                @Override public void run() {
                    int y = Math.max(0, target.getTop() - (lyricScroll.getHeight() / 3));
                    lyricScroll.smoothScrollTo(0, y);
                }
            });
        }
    }

    /** Authentic Canvas-drawn rounded squircle logos for every Stream Deck app (API 17 safe). */
    private static final class AppLogoView extends View {
        private final String appId;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path path = new Path();
        private Shader sqGrad;

        public AppLogoView(Context ctx, String appId) {
            super(ctx);
            this.appId = appId != null ? appId : "";
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (w <= 0 || h <= 0) return;
            if ("applemusic".equals(appId)) {
                sqGrad = new LinearGradient(0, 0, w, h, Color.parseColor("#FC5C74"), Color.parseColor("#FA233B"), Shader.TileMode.CLAMP);
            } else if ("elivate".equals(appId)) {
                sqGrad = new LinearGradient(0, 0, w, h, Color.parseColor("#8B5CF6"), Color.parseColor("#4C1D95"), Shader.TileMode.CLAMP);
            } else if ("antigravity".equals(appId)) {
                sqGrad = new LinearGradient(0, 0, w, h, Color.parseColor("#1D224A"), Color.parseColor("#0C0F24"), Shader.TileMode.CLAMP);
            } else if ("gemini".equals(appId)) {
                sqGrad = new LinearGradient(w * 0.2f, h * 0.2f, w * 0.8f, h * 0.8f,
                    new int[]{Color.parseColor("#4285F4"), Color.parseColor("#9B72CB"), Color.parseColor("#D96570")},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), s = Math.min(w, h);
            if (s <= 0) return;
            float cx = w / 2f, cy = h / 2f, r = s * 0.26f;
            rf.set(0, 0, w, h);

            int bg = Color.parseColor("#1C1E26");
            if ("browser".equals(appId) || "gemini".equals(appId) || "youtube".equals(appId) || "notepad".equals(appId)) {
                bg = Color.WHITE;
            } else if ("claude".equals(appId)) {
                bg = Color.parseColor("#FAF6F0");
            } else if ("chatgpt".equals(appId)) {
                bg = Color.parseColor("#10A37F");
            } else if ("files".equals(appId)) {
                bg = Color.parseColor("#172338");
            } else if ("calculator".equals(appId)) {
                bg = Color.parseColor("#1C1C1E");
            } else if ("spotify".equals(appId)) {
                bg = Color.parseColor("#121212");
            } else if ("github".equals(appId)) {
                bg = Color.parseColor("#0D1117");
            } else if ("windows_settings".equals(appId)) {
                bg = Color.parseColor("#2B3340");
            } else if ("screenshot".equals(appId)) {
                bg = Color.parseColor("#1E293B");
            }

            if ("applemusic".equals(appId) || "elivate".equals(appId) || "antigravity".equals(appId)) {
                p.setShader(sqGrad);
            } else {
                p.setShader(null);
                p.setColor(bg);
            }
            p.setStyle(Paint.Style.FILL);
            c.drawRoundRect(rf, r, r, p);
            p.setShader(null);

            // Subtle hairline border matching macOS/iOS app icons
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, s * 0.018f));
            p.setColor(Color.argb(42, 255, 255, 255));
            c.drawRoundRect(rf, r, r, p);
            p.setStyle(Paint.Style.FILL);

            if ("browser".equals(appId)) {
                // Google Chrome 3-sector ring + white separator + blue center iris
                float rr = s * 0.34f;
                rf.set(cx - rr, cy - rr, cx + rr, cy + rr);
                p.setColor(Color.parseColor("#EA4335")); c.drawArc(rf, -150f, 120f, true, p);
                p.setColor(Color.parseColor("#FBBC05")); c.drawArc(rf, -30f, 120f, true, p);
                p.setColor(Color.parseColor("#34A853")); c.drawArc(rf, 90f, 120f, true, p);
                p.setColor(Color.WHITE); c.drawCircle(cx, cy, s * 0.17f, p);
                p.setColor(Color.parseColor("#4285F4")); c.drawCircle(cx, cy, s * 0.132f, p);
            } else if ("files".equals(appId)) {
                // Windows 11 golden File Explorer folder + signature blue clasp
                p.setColor(Color.parseColor("#D97706"));
                rf.set(cx - s * 0.32f, cy - s * 0.25f, cx - s * 0.02f, cy - s * 0.06f);
                c.drawRoundRect(rf, s * 0.05f, s * 0.05f, p);
                p.setColor(Color.parseColor("#F59E0B"));
                rf.set(cx - s * 0.32f, cy - s * 0.17f, cx + s * 0.32f, cy + s * 0.24f);
                c.drawRoundRect(rf, s * 0.07f, s * 0.07f, p);
                p.setColor(Color.parseColor("#FCD34D"));
                rf.set(cx - s * 0.32f, cy - s * 0.08f, cx + s * 0.32f, cy + s * 0.24f);
                c.drawRoundRect(rf, s * 0.07f, s * 0.07f, p);
                p.setColor(Color.parseColor("#0078D4"));
                rf.set(cx - s * 0.11f, cy + s * 0.16f, cx + s * 0.11f, cy + s * 0.25f);
                c.drawRoundRect(rf, s * 0.03f, s * 0.03f, p);
            } else if ("chatgpt".equals(appId)) {
                // Geometric hexagonal interwoven knot
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.WHITE);
                p.setStrokeWidth(s * 0.05f);
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < 6; i++) {
                    double a = Math.toRadians(i * 60.0 - 90.0);
                    float px = cx + (float) Math.cos(a) * s * 0.145f;
                    float py = cy + (float) Math.sin(a) * s * 0.145f;
                    float lx = cx + (float) Math.cos(a + 0.55) * s * 0.24f;
                    float ly = cy + (float) Math.sin(a + 0.55) * s * 0.24f;
                    c.drawCircle(px, py, s * 0.11f, p);
                    c.drawLine(px, py, lx, ly, p);
                }
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.parseColor("#10A37F"));
                c.drawCircle(cx, cy, s * 0.09f, p);
            } else if ("antigravity".equals(appId)) {
                // Glowing cyan orbital halo + crisp white Delta-A emblem
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.parseColor("#5CE1E6"));
                p.setStrokeWidth(s * 0.055f);
                c.save();
                c.rotate(-18f, cx, cy + s * 0.02f);
                rf.set(cx - s * 0.34f, cy - s * 0.11f, cx + s * 0.34f, cy + s * 0.15f);
                c.drawOval(rf, p);
                c.restore();
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.WHITE);
                path.reset();
                path.moveTo(cx, cy - s * 0.28f);
                path.lineTo(cx + s * 0.24f, cy + s * 0.24f);
                path.lineTo(cx, cy + s * 0.12f);
                path.lineTo(cx - s * 0.24f, cy + s * 0.24f);
                path.close();
                c.drawPath(path, p);
            } else if ("gemini".equals(appId)) {
                // Smooth Google Gemini 4-point quad-curve sparkle star
                p.setShader(sqGrad);
                float rr = s * 0.34f;
                path.reset();
                path.moveTo(cx, cy - rr);
                path.quadTo(cx, cy, cx + rr, cy);
                path.quadTo(cx, cy, cx, cy + rr);
                path.quadTo(cx, cy, cx - rr, cy);
                path.quadTo(cx, cy, cx, cy - rr);
                path.close();
                c.drawPath(path, p);
                p.setShader(null);
            } else if ("claude".equals(appId)) {
                // 12-spoke terracotta sunburst emblem
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.parseColor("#D97757"));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(s * 0.062f);
                for (int i = 0; i < 12; i++) {
                    double a = Math.toRadians(i * 30.0);
                    float r1 = s * 0.07f;
                    float r2 = (i % 2 == 0) ? s * 0.32f : s * 0.25f;
                    c.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                               cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, p);
                }
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy, s * 0.08f, p);
            } else if ("youtube".equals(appId)) {
                // Official YouTube red rounded rectangle + white play triangle
                p.setColor(Color.parseColor("#FF0000"));
                rf.set(cx - s * 0.34f, cy - s * 0.24f, cx + s * 0.34f, cy + s * 0.24f);
                c.drawRoundRect(rf, s * 0.12f, s * 0.12f, p);
                p.setColor(Color.WHITE);
                path.reset();
                path.moveTo(cx - s * 0.09f, cy - s * 0.12f);
                path.lineTo(cx + s * 0.15f, cy);
                path.lineTo(cx - s * 0.09f, cy + s * 0.12f);
                path.close();
                c.drawPath(path, p);
            } else if ("elivate".equals(appId)) {
                // Ascending E + arrow apex
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.WHITE);
                p.setStrokeWidth(s * 0.075f);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                c.drawLine(cx - s * 0.22f, cy + s * 0.20f, cx + s * 0.22f, cy + s * 0.20f, p);
                c.drawLine(cx - s * 0.20f, cy + s * 0.01f, cx + s * 0.10f, cy + s * 0.01f, p);
                c.drawLine(cx - s * 0.16f, cy - s * 0.18f, cx + s * 0.22f, cy - s * 0.18f, p);
                c.drawLine(cx + s * 0.11f, cy - s * 0.29f, cx + s * 0.23f, cy - s * 0.18f, p);
                c.drawLine(cx + s * 0.23f, cy - s * 0.18f, cx + s * 0.11f, cy - s * 0.07f, p);
                p.setStyle(Paint.Style.FILL);
            } else if ("calculator".equals(appId)) {
                // iOS/macOS style calculator screen + buttons + bright orange '=' key
                p.setColor(Color.parseColor("#2E2E32"));
                rf.set(cx - s * 0.28f, cy - s * 0.28f, cx + s * 0.28f, cy - s * 0.12f);
                c.drawRoundRect(rf, s * 0.05f, s * 0.05f, p);
                for (int row = 0; row < 2; row++) {
                    for (int col = 0; col < 3; col++) {
                        p.setColor(col == 2 ? Color.parseColor("#FF9F0A") : Color.parseColor("#5C5C64"));
                        float bx = cx - s * 0.19f + col * s * 0.19f;
                        float by = cy + s * 0.01f + row * s * 0.15f;
                        c.drawCircle(bx, by, s * 0.062f, p);
                    }
                }
                p.setColor(Color.parseColor("#98989F"));
                rf.set(cx - s * 0.26f, cy + s * 0.24f, cx + s * 0.06f, cy + s * 0.34f);
                c.drawRoundRect(rf, s * 0.05f, s * 0.05f, p);
                p.setColor(Color.parseColor("#FF9F0A"));
                c.drawCircle(cx + s * 0.19f, cy + s * 0.29f, s * 0.062f, p);
            } else if ("applemusic".equals(appId)) {
                // Apple Music crisp white beamed double eighth-note
                p.setColor(Color.WHITE);
                path.reset();
                path.moveTo(cx - s * 0.06f, cy - s * 0.19f);
                path.lineTo(cx + s * 0.22f, cy - s * 0.26f);
                path.lineTo(cx + s * 0.22f, cy - s * 0.13f);
                path.lineTo(cx - s * 0.06f, cy - s * 0.06f);
                path.close();
                c.drawPath(path, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.065f);
                p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(cx - s * 0.03f, cy - s * 0.14f, cx - s * 0.03f, cy + s * 0.19f, p);
                c.drawLine(cx + s * 0.19f, cy - s * 0.20f, cx + s * 0.19f, cy + s * 0.13f, p);
                p.setStyle(Paint.Style.FILL);
                rf.set(cx - s * 0.22f, cy + s * 0.12f, cx + s * 0.01f, cy + s * 0.28f);
                c.drawOval(rf, p);
                rf.set(cx + s * 0.01f, cy + s * 0.06f, cx + s * 0.23f, cy + s * 0.22f);
                c.drawOval(rf, p);
            } else if ("spotify".equals(appId)) {
                // Official bright #1ED760 disc + 3 tilted dark soundwave arcs
                p.setColor(Color.parseColor("#1ED760"));
                c.drawCircle(cx, cy, s * 0.34f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.parseColor("#121212"));
                p.setStrokeCap(Paint.Cap.ROUND);
                c.save();
                c.rotate(10f, cx, cy);
                p.setStrokeWidth(s * 0.062f);
                rf.set(cx - s * 0.28f, cy - s * 0.14f, cx + s * 0.26f, cy + s * 0.38f);
                c.drawArc(rf, -124f, 68f, false, p);
                p.setStrokeWidth(s * 0.054f);
                rf.set(cx - s * 0.24f, cy - s * 0.02f, cx + s * 0.22f, cy + s * 0.42f);
                c.drawArc(rf, -124f, 66f, false, p);
                p.setStrokeWidth(s * 0.046f);
                rf.set(cx - s * 0.20f, cy + s * 0.10f, cx + s * 0.18f, cy + s * 0.46f);
                c.drawArc(rf, -124f, 64f, false, p);
                c.restore();
                p.setStyle(Paint.Style.FILL);
            } else if ("github".equals(appId)) {
                // Crisp GitHub Octocat emblem on #0D1117 Obsidian squircle
                p.setColor(Color.WHITE);
                c.drawCircle(cx, cy + s * 0.01f, s * 0.25f, p);
                path.reset();
                // Left ear
                path.moveTo(cx - s * 0.22f, cy - s * 0.14f);
                path.lineTo(cx - s * 0.24f, cy - s * 0.31f);
                path.lineTo(cx - s * 0.07f, cy - s * 0.22f);
                path.close();
                c.drawPath(path, p);
                // Right ear
                path.reset();
                path.moveTo(cx + s * 0.22f, cy - s * 0.14f);
                path.lineTo(cx + s * 0.24f, cy - s * 0.31f);
                path.lineTo(cx + s * 0.07f, cy - s * 0.22f);
                path.close();
                c.drawPath(path, p);
                // Face inner visor + eyes
                p.setColor(Color.parseColor("#0D1117"));
                rf.set(cx - s * 0.15f, cy - s * 0.09f, cx + s * 0.15f, cy + s * 0.08f);
                c.drawRoundRect(rf, s * 0.07f, s * 0.07f, p);
                p.setColor(Color.WHITE);
                c.drawCircle(cx - s * 0.06f, cy - s * 0.01f, s * 0.032f, p);
                c.drawCircle(cx + s * 0.06f, cy - s * 0.01f, s * 0.032f, p);
                // Base collar notch
                rf.set(cx - s * 0.10f, cy + s * 0.15f, cx + s * 0.10f, cy + s * 0.32f);
                c.drawRoundRect(rf, s * 0.05f, s * 0.05f, p);
            } else if ("windows_settings".equals(appId)) {
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.parseColor("#D5DCE6"));
                p.setStrokeWidth(s * 0.085f);
                c.drawCircle(cx, cy, s * 0.20f, p);
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(i * 45.0);
                    c.drawLine(cx + (float) Math.cos(a) * s * 0.22f, cy + (float) Math.sin(a) * s * 0.22f,
                               cx + (float) Math.cos(a) * s * 0.31f, cy + (float) Math.sin(a) * s * 0.31f, p);
                }
                p.setStyle(Paint.Style.FILL);
            } else if ("screenshot".equals(appId)) {
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.parseColor("#5CE1E6"));
                p.setStrokeWidth(s * 0.065f);
                rf.set(cx - s * 0.26f, cy - s * 0.22f, cx + s * 0.26f, cy + s * 0.22f);
                c.drawRoundRect(rf, s * 0.08f, s * 0.08f, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.WHITE);
                c.drawCircle(cx, cy, s * 0.09f, p);
            } else {
                // Apple Notes golden top bar + crisp notebook rules
                p.setColor(Color.parseColor("#FFD60A"));
                rf.set(0, 0, w, h * 0.30f);
                c.drawRoundRect(rf, r, r, p);
                c.drawRect(0, r * 0.7f, w, h * 0.30f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.045f);
                p.setColor(Color.parseColor("#C7C7CC"));
                c.drawLine(s * 0.20f, cy + s * 0.01f, w - s * 0.20f, cy + s * 0.01f, p);
                c.drawLine(s * 0.20f, cy + s * 0.16f, w - s * 0.20f, cy + s * 0.16f, p);
                c.drawLine(s * 0.20f, cy + s * 0.31f, w - s * 0.34f, cy + s * 0.31f, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
    }

    // =========================================================================
    // 4. APPS & STREAM DECK PANEL (5x3 Squircle Grid + Matrix Motion Backdrop)
    // =========================================================================
    public static final class AppsPanel {
        public final FrameLayout root;
        private final LinearLayout contentCol;
        private final AmbientGlowView matrixBg;
        private final DashboardViews ui;
        private final TextView connHintTv;

        public AppsPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx);
            root.setBackgroundColor(Color.parseColor("#0B0E14"));

            matrixBg = new AmbientGlowView(ui.ctx, ui.sync, AmbientGlowView.MODE_MATRIX);
            root.addView(matrixBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            contentCol = new LinearLayout(ui.ctx);
            contentCol.setOrientation(LinearLayout.VERTICAL);
            contentCol.setPadding(ui.dp(24), ui.dp(14), ui.dp(24), ui.dp(14));

            connHintTv = ui.makeLabel("Apps & Desktop Shortcuts", 13, Color.parseColor("#9AA4B4"), true);
            connHintTv.setGravity(Gravity.CENTER);
            connHintTv.setPadding(0, 0, 0, ui.dp(6));
            contentCol.addView(connHintTv);

            String[][][] rows = {
                {
                    {"Browser", "browser"},
                    {"Files", "files"},
                    {"ChatGPT", "chatgpt"},
                    {"Antigravity", "antigravity"},
                    {"GitHub", "github"}
                },
                {
                    {"Gemini", "gemini"},
                    {"Claude", "claude"},
                    {"YouTube", "youtube"},
                    {"Elivate.in", "elivate"},
                    {"PC Settings", "windows_settings"}
                },
                {
                    {"Calculator", "calculator"},
                    {"Apple Music", "applemusic"},
                    {"Spotify", "spotify"},
                    {"Notepad", "notepad"},
                    {"Snip Screen", "screenshot"}
                }
            };

            LinearLayout gridWrap = new LinearLayout(ui.ctx);
            gridWrap.setOrientation(LinearLayout.VERTICAL);
            for (String[][] rItems : rows) {
                LinearLayout row = new LinearLayout(ui.ctx);
                row.setGravity(Gravity.CENTER);
                for (final String[] it : rItems) {
                    LinearLayout cell = new LinearLayout(ui.ctx);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setGravity(Gravity.CENTER);
                    AppLogoView logo = new AppLogoView(ui.ctx, it[1]);
                    cell.addView(logo, new LinearLayout.LayoutParams(ui.dp(54), ui.dp(54)));

                    TextView lbl = ui.makeLabel(it[0], 11.5f, Color.parseColor("#F5F5F7"), true);
                    lbl.setGravity(Gravity.CENTER);
                    lbl.setSingleLine(true);
                    lbl.setPadding(0, ui.dp(5), 0, 0);
                    cell.addView(lbl);

                    cell.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { fireShortcut(it[0], it[1]); }
                    });
                    row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                }
                gridWrap.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            }
            contentCol.addView(gridWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout macros = new LinearLayout(ui.ctx);
            macros.setGravity(Gravity.CENTER);
            macros.setPadding(0, ui.dp(6), 0, ui.dp(2));
            String[][] mList = {{"Desktop","show_desktop"},{"Task View","task_view"},{"Mic Mute","mic_mute"},{"PC Mute","media_mute"},{"Lock PC","lock_screen"}};
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mp.leftMargin = ui.dp(4);
            mp.rightMargin = ui.dp(4);
            for (final String[] m : mList) {
                Button b = ui.makePillBtn(m[0], Color.parseColor("#24FFFFFF"), Color.WHITE);
                b.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { fireShortcut(m[0], m[1]); } });
                macros.addView(b, mp);
            }
            HorizontalScrollView mScroll = wrapScrollRow(ui.ctx, macros);
            LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            msLp.gravity = Gravity.CENTER_HORIZONTAL;
            contentCol.addView(mScroll, msLp);

            TextView byline = ui.makeLabel("© 2026 Dhruv Aggarwal · All rights reserved", 10.5f, Color.parseColor("#7E899B"), false);
            byline.setGravity(Gravity.CENTER);
            byline.setPadding(0, ui.dp(4), 0, 0);
            contentCol.addView(byline);
            root.addView(contentCol, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        public void setActive(boolean on) {
            if (matrixBg != null) matrixBg.setActive(on);
        }

        private void fireShortcut(String label, String id) {
            if (!ui.sync.isConnected()) {
                Toast.makeText(ui.ctx, "Connect desktop first to launch " + label, Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("kind", "shortcut");
                o.put("id", id);
                ui.sync.sendControl(o);
                Toast.makeText(ui.ctx, "Opening " + label, Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {}
        }

        public void refresh() {
            connHintTv.setText(ui.sync.isConnected() ? "Ready on " + ui.sync.getPcHostname() : "PC Offline (actions paused)");
            connHintTv.setTextColor(Color.parseColor(ui.sync.isConnected() ? "#30D158" : "#FF9F0A"));
        }
    }

    // =========================================================================
    // 5. CALM EMERALD FOCUS TAB (#071510, matches #nt-focus)
    // =========================================================================
    public static final class FocusPanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final MintOrbitView orbitBg;
        private final TextView timerTv, stateTv;
        private final FocusProgressView progBar;
        private final Button startBtn;
        private final Handler timerHandler = new Handler(Looper.getMainLooper());
        private boolean activeScreen = false;

        private final Runnable tick = new Runnable() {
            @Override public void run() {
                if (!activeScreen) return;
                updateTimerDisplay();
                timerHandler.postDelayed(this, 500L);
            }
        };

        public FocusPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx);
            orbitBg = new MintOrbitView(ui.ctx, ui.sync);
            root.addView(orbitBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout col = new LinearLayout(ui.ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            col.setPadding(ui.dp(24), ui.dp(16), ui.dp(24), ui.dp(74));

            stateTv = ui.makeLabel("Ready when you are", 16, Color.parseColor("#93D4B5"), false);
            stateTv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams centerWrap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            centerWrap.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(stateTv, centerWrap);

            timerTv = ui.makeLabel("25:00", 82, Color.WHITE, true);
            timerTv.setSingleLine(true);
            timerTv.setGravity(Gravity.CENTER);
            if (Build.VERSION.SDK_INT >= 21) Api21Compat.setLetterSpacing(timerTv, -0.04f);
            timerTv.setPadding(0, ui.dp(6), 0, ui.dp(8));
            col.addView(timerTv, centerWrap);

            progBar = new FocusProgressView(ui.ctx);
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(ui.dp(340), ui.dp(8));
            ptLp.gravity = Gravity.CENTER_HORIZONTAL;
            ptLp.bottomMargin = ui.dp(20);
            col.addView(progBar, ptLp);

            LinearLayout preRow = new LinearLayout(ui.ctx);
            preRow.setOrientation(LinearLayout.HORIZONTAL);
            preRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pp.leftMargin = ui.dp(5);
            pp.rightMargin = ui.dp(5);
            long[] mins = {25, 50, 5, 15};
            for (final long m : mins) {
                Button b = ui.makePillBtn(m + "m", Color.parseColor("#2A5EF7C5"), Color.WHITE);
                b.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setPreset(m * 60); } });
                preRow.addView(b, pp);
            }
            col.addView(preRow, centerWrap);

            LinearLayout goRow = new LinearLayout(ui.ctx);
            goRow.setOrientation(LinearLayout.HORIZONTAL);
            goRow.setGravity(Gravity.CENTER);
            goRow.setPadding(0, ui.dp(14), 0, 0);
            startBtn = ui.makePillBtn("Start", Color.parseColor("#5EF7C5"), Color.parseColor("#041910"));
            startBtn.setMinimumWidth(ui.dp(120));
            Button rstBtn = ui.makePillBtn("Reset", Color.parseColor("#26FFFFFF"), Color.WHITE);
            startBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleTimer(); } });
            rstBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setPreset(ui.sync.focusDuration > 0 ? ui.sync.focusDuration : 1500); } });
            goRow.addView(startBtn, pp);
            goRow.addView(rstBtn, pp);
            col.addView(goRow, centerWrap);
            root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        private void toggleTimer() {
            long dur = ui.sync.focusDuration > 0 ? ui.sync.focusDuration : 1500;
            if (ui.sync.focusEndMs > System.currentTimeMillis()) {
                long rem = Math.max(1, (ui.sync.focusEndMs - System.currentTimeMillis()) / 1000L);
                ui.sync.saveFocusRemote(dur, rem, 0L);
            } else {
                long left = ui.sync.focusLeft > 0 ? ui.sync.focusLeft : dur;
                ui.sync.saveFocusRemote(dur, left, System.currentTimeMillis() + left * 1000L);
            }
            updateTimerDisplay();
        }

        private void setPreset(long sec) {
            ui.sync.saveFocusRemote(sec, sec, 0L);
            updateTimerDisplay();
        }

        public void updateTimerDisplay() {
            long dur = Math.max(1, ui.sync.focusDuration);
            long left = ui.sync.focusLeft;
            boolean running = ui.sync.focusEndMs > 0;
            if (running) {
                left = Math.max(0, (ui.sync.focusEndMs - System.currentTimeMillis()) / 1000L);
                if (left == 0) {
                    stateTv.setText("Focus complete!");
                    startBtn.setText("Start");
                    ui.sync.saveFocusRemote(dur, 0, 0L);
                } else {
                    stateTv.setText("Focus session active");
                    startBtn.setText("Pause");
                }
            } else {
                stateTv.setText("Ready when you are");
                startBtn.setText("Start");
            }
            setIfDiff(timerTv, fmtSec(left));
            progBar.setProgressFrac((float) left / (float) dur);
            if (orbitBg != null) orbitBg.setIntense(running && left > 0);
        }

        public void setActive(boolean on) {
            activeScreen = on;
            timerHandler.removeCallbacks(tick);
            if (orbitBg != null) orbitBg.setActive(on);
            if (on) {
                updateTimerDisplay();
                timerHandler.post(tick);
            }
        }
    }

    // =========================================================================
    // 6. DEDICATED NOTES & CHECKLIST TAB (matches #nt-notes)
    // =========================================================================
    public static final class NotesPanel {
        public final LinearLayout root;
        private final DashboardViews ui;
        private final EditText noteEt, todoEt;
        private final LinearLayout todoWrap, todoList;
        private final TextView statTv;
        private boolean suppress = false;

        public NotesPanel(final DashboardViews ui) {
            this.ui = ui;
            int[] pal = ui.getThemeColors();
            root = new LinearLayout(ui.ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(pal[0]);
            root.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(64));

            LinearLayout tabs = new LinearLayout(ui.ctx);
            tabs.setPadding(0, 0, 0, ui.dp(10));
            final Button bNote = ui.makePillBtn("Notes", Color.parseColor("#FFD60A"), Color.parseColor("#111111"));
            final Button bList = ui.makePillBtn("Checklist", Color.parseColor("#2A808090"), pal[2]);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.rightMargin = ui.dp(8);
            tabs.addView(bNote, bp);
            tabs.addView(bList, bp);
            root.addView(tabs);

            noteEt = new EditText(ui.ctx);
            noteEt.setHint("Note saved locally & synced with your desktop...");
            noteEt.setTextColor(pal[2]);
            noteEt.setHintTextColor(pal[3]);
            noteEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            noteEt.setBackground(roundRect(pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[5], ui.dp(20), ui.dp(1)));
            noteEt.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
            noteEt.setGravity(Gravity.TOP | Gravity.LEFT);
            noteEt.setText(ui.sync.noteText);
            noteEt.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    if (suppress) return;
                    ui.sync.saveNoteRemote(s.toString());
                    statTv.setText(ui.sync.isConnected() ? "Synced" : "Saved offline (will sync)");
                }
            });
            root.addView(noteEt, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            todoWrap = new LinearLayout(ui.ctx);
            todoWrap.setOrientation(LinearLayout.VERTICAL);
            todoWrap.setVisibility(View.GONE);
            LinearLayout addRow = new LinearLayout(ui.ctx);
            addRow.setPadding(0, 0, 0, ui.dp(10));
            todoEt = new EditText(ui.ctx);
            todoEt.setHint("Add task...");
            todoEt.setTextColor(pal[2]);
            todoEt.setHintTextColor(pal[3]);
            todoEt.setSingleLine(true);
            todoEt.setBackground(roundRect(pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[5], ui.dp(12), ui.dp(1)));
            todoEt.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
            Button addBtn = ui.makePillBtn("Add", Color.parseColor("#FFD60A"), Color.parseColor("#111111"));
            addBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { addTodo(); } });
            addRow.addView(todoEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            addRow.addView(addBtn);
            todoWrap.addView(addRow);

            ScrollView tsv = new ScrollView(ui.ctx);
            todoList = new LinearLayout(ui.ctx);
            todoList.setOrientation(LinearLayout.VERTICAL);
            tsv.addView(todoList);
            todoWrap.addView(tsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            root.addView(todoWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            bNote.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    noteEt.setVisibility(View.VISIBLE);
                    todoWrap.setVisibility(View.GONE);
                    bNote.setBackground(roundRect(Color.parseColor("#FFD60A"), Color.TRANSPARENT, ui.dp(999), 0));
                    bNote.setTextColor(Color.parseColor("#111111"));
                    bList.setBackground(roundRect(Color.parseColor("#2A808090"), Color.TRANSPARENT, ui.dp(999), 0));
                    bList.setTextColor(Color.WHITE);
                }
            });
            bList.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    noteEt.setVisibility(View.GONE);
                    todoWrap.setVisibility(View.VISIBLE);
                    bList.setBackground(roundRect(Color.parseColor("#FFD60A"), Color.TRANSPARENT, ui.dp(999), 0));
                    bList.setTextColor(Color.parseColor("#111111"));
                    bNote.setBackground(roundRect(Color.parseColor("#2A808090"), Color.TRANSPARENT, ui.dp(999), 0));
                    bNote.setTextColor(Color.WHITE);
                }
            });

            statTv = ui.makeLabel("Synced", 13, Color.parseColor("#FFD60A"), false);
            statTv.setPadding(0, ui.dp(8), 0, 0);
            root.addView(statTv);
            rebuildTodos();
        }

        private void addTodo() {
            String t = todoEt.getText().toString().trim();
            if (t.length() == 0) return;
            todoEt.setText("");
            try {
                JSONArray next = new JSONArray(ui.sync.todos.toString());
                JSONObject item = new JSONObject();
                item.put("id", String.valueOf(System.currentTimeMillis()));
                item.put("text", t);
                item.put("done", false);
                next.put(item);
                ui.sync.saveProductivityRemote(next);
                rebuildTodos();
            } catch (Exception ignored) {}
        }

        private void rebuildTodos() {
            todoList.removeAllViews();
            int[] pal = ui.getThemeColors();
            JSONArray arr = ui.sync.todos != null ? ui.sync.todos : new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                final int idx = i;
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                CheckBox cb = new CheckBox(ui.ctx);
                cb.setText(o.optString("text"));
                cb.setTextColor(pal[2]);
                cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                cb.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
                cb.setChecked(o.optBoolean("done", false));
                cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        try {
                            JSONArray next = new JSONArray(ui.sync.todos.toString());
                            JSONObject row = next.optJSONObject(idx);
                            if (row != null) {
                                row.put("done", isChecked);
                                ui.sync.saveProductivityRemote(next);
                            }
                        } catch (Exception ignored) {}
                    }
                });
                todoList.addView(cb);
            }
        }

        public void refresh() {
            if (!noteEt.hasFocus() && !ui.sync.noteText.equals(noteEt.getText().toString())) {
                suppress = true;
                noteEt.setText(ui.sync.noteText);
                suppress = false;
            }
            rebuildTodos();
        }
    }

    // =========================================================================
    // 7. SETTINGS, SAFE MIGRATION & DIAGNOSTICS TAB
    // =========================================================================
    public static final class SettingsPanel {
        public final LinearLayout root;
        private final DashboardViews ui;
        private final TextView diagTv;
        private final Button wifiBtn, usbBtn, fmtBtn, routineBtn;
        private final List<Button> perfBtns = new ArrayList<Button>();
        private final List<String> perfKeys = new ArrayList<String>();
        private final List<Button> themeBtns = new ArrayList<Button>();
        private final List<String> themeKeys = new ArrayList<String>();
        private final List<Button> layoutBtns = new ArrayList<Button>();
        private final List<String> layoutKeys = new ArrayList<String>();

        public SettingsPanel(final DashboardViews ui) {
            this.ui = ui;
            int[] pal = ui.getThemeColors();
            root = new LinearLayout(ui.ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(pal[0]);
            root.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(66));

            LinearLayout sHdr = new LinearLayout(ui.ctx);
            sHdr.setOrientation(LinearLayout.HORIZONTAL);
            sHdr.setGravity(Gravity.BOTTOM);
            sHdr.addView(ui.makeLabel("Settings & Storage", 22, pal[2], true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            sHdr.addView(ui.makeLabel("Designed by Dhruv Aggarwal", 12, pal[3], false));
            root.addView(sHdr);

            ScrollView sv = new ScrollView(ui.ctx);
            LinearLayout col = new LinearLayout(ui.ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(0, ui.dp(10), 0, ui.dp(16));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.rightMargin = ui.dp(8);

            // 1. Live Companion Diagnostics
            LinearLayout dCard = ui.makeCard(pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[5]);
            dCard.addView(ui.makeLabel("Connection & Performance Status", 15, pal[2], true));
            diagTv = ui.makeLabel("Loading diagnostics...", 13, pal[3], false);
            diagTv.setPadding(0, ui.dp(6), 0, ui.dp(10));
            dCard.addView(diagTv);

            LinearLayout dBtns = new LinearLayout(ui.ctx);
            Button pairBtn = ui.makePillBtn("Pair / Change PC", Color.parseColor("#0A84FF"), Color.WHITE);
            Button recBtn = ui.makePillBtn("Reconnect", pal[0], pal[2]);
            wifiBtn = ui.makePillBtn("Wi-Fi TCP", pal[0], pal[2]);
            usbBtn = ui.makePillBtn("USB ADB", pal[0], pal[2]);
            pairBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onShowPairDialog(); } });
            recBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.sync.reconnectNow(); } });
            wifiBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.sync.setConnConfig("wifi", ui.sync.getServerIp(), 8780, 8781); refresh(); }
            });
            usbBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.sync.setConnConfig("usb", "127.0.0.1", 8780, 8783); refresh(); }
            });
            dBtns.addView(pairBtn, sp);
            dBtns.addView(recBtn, sp);
            dBtns.addView(wifiBtn, sp);
            dBtns.addView(usbBtn);
            dCard.addView(wrapScrollRow(ui.ctx, dBtns));
            col.addView(dCard);

            // 2. Performance, Theme & Home Layout
            LinearLayout pCard = ui.makeCard(pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[5]);
            LinearLayout.LayoutParams cardGap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardGap.topMargin = ui.dp(12);
            pCard.addView(ui.makeLabel("Performance, Appearance & Layouts", 15, pal[2], true));

            LinearLayout perfRow = new LinearLayout(ui.ctx);
            perfRow.setPadding(0, ui.dp(8), 0, ui.dp(8));
            String[] pModes = {"eco", "balanced", "visual"};
            String[] pNames = {"Eco", "Balanced", "Visual"};
            for (int i = 0; i < pModes.length; i++) {
                final String pm = pModes[i];
                Button b = ui.makePillBtn(pNames[i], pal[0], pal[2]);
                perfBtns.add(b);
                perfKeys.add(pm);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        ui.sync.setScreenAndPerf(null, pm);
                        Toast.makeText(ui.ctx, "Mode: " + pm, Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
                perfRow.addView(b, sp);
            }
            fmtBtn = ui.makePillBtn("12h Clock", pal[0], pal[2]);
            fmtBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean next = !ui.sync.getPrefs().getBoolean("time_24h", false);
                    ui.sync.getPrefs().edit().putBoolean("time_24h", next).apply();
                    Toast.makeText(ui.ctx, next ? "24-hour format" : "12-hour format", Toast.LENGTH_SHORT).show();
                    refresh();
                }
            });
            routineBtn = ui.makePillBtn("Auto Routines", pal[0], pal[2]);
            routineBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean next = !ui.sync.getPrefs().getBoolean("auto_routines", false);
                    ui.sync.getPrefs().edit().putBoolean("auto_routines", next).apply();
                    Toast.makeText(ui.ctx, next ? "Smart day/night routines enabled" : "Manual layout locked", Toast.LENGTH_SHORT).show();
                    refresh();
                }
            });
            perfRow.addView(fmtBtn, sp);
            perfRow.addView(routineBtn);
            pCard.addView(wrapScrollRow(ui.ctx, perfRow));

            LinearLayout layRow = new LinearLayout(ui.ctx);
            layRow.setPadding(0, 0, 0, ui.dp(8));
            String[][] layouts = {{"desk","Desk 2x2"},{"modular","Modular"},{"minimal","Minimal"},{"photo","Photo"}};
            for (final String[] ly : layouts) {
                Button b = ui.makePillBtn(ly[1], pal[0], pal[2]);
                layoutBtns.add(b);
                layoutKeys.add(ly[0]);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        ui.sync.getPrefs().edit().putString("home_layout", ly[0]).apply();
                        Toast.makeText(ui.ctx, "Home Layout: " + ly[1], Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
                layRow.addView(b, sp);
            }
            pCard.addView(wrapScrollRow(ui.ctx, layRow));

            LinearLayout thRow = new LinearLayout(ui.ctx);
            String[][] themes = {{"midnight","Midnight"},{"silver","Silver"},{"cream","Cream"},{"ocean","Ocean"},{"sage","Sage"},{"warm","Warm"},{"blush","Blush"}};
            for (final String[] th : themes) {
                Button b = ui.makePillBtn(th[1], pal[0], pal[2]);
                themeBtns.add(b);
                themeKeys.add(th[0]);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        ui.sync.getPrefs().edit().putString("theme", th[0]).apply();
                        ui.nav.onThemeChanged();
                    }
                });
                thRow.addView(b, sp);
            }
            pCard.addView(wrapScrollRow(ui.ctx, thRow));
            col.addView(pCard, cardGap);

            // 3. Migration, Cache & App Update
            LinearLayout mCard = ui.makeCard(pal[1] == pal[0] ? Color.parseColor("#1C2028") : pal[1], pal[5]);
            mCard.addView(ui.makeLabel("Migration, Cache & App Update", 15, pal[2], true));
            LinearLayout mRow = new LinearLayout(ui.ctx);
            mRow.setPadding(0, ui.dp(8), 0, 0);
            Button apkBtn = ui.makePillBtn("Download Latest APK", Color.parseColor("#FF9F0A"), Color.parseColor("#0B0E14"));
            Button migBtn = ui.makePillBtn("Import Data from PC", Color.parseColor("#0A84FF"), Color.WHITE);
            Button syncPhotosBtn = ui.makePillBtn("Store All Photos Locally", Color.parseColor("#34C759"), Color.parseColor("#052210"));
            Button clrBtn = ui.makePillBtn("Clear Temp Cache", pal[0], pal[2]);
            Button webBtn = ui.makePillBtn("Open Browser Fallback UI", pal[0], pal[2]);
            apkBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    String host = ui.sync.getEffectiveHost();
                    if (host == null || host.length() == 0) {
                        Toast.makeText(ui.ctx, "Connect desktop first to download APK", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        ui.ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://" + host + ":" + ui.sync.getHttpPort() + "/download/PhoneBox.apk")));
                    } catch (Exception ignored) {
                        Toast.makeText(ui.ctx, "Open http://" + host + ":" + ui.sync.getHttpPort() + "/download/PhoneBox.apk in browser", Toast.LENGTH_LONG).show();
                    }
                }
            });
            migBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.sync.migrateFromCompanion(new SyncEngine.DataCallback<Boolean>() {
                        @Override public void onResult(Boolean ok) {
                            Toast.makeText(ui.ctx, ok ? "Migrated notes, focus & wallpapers!" : "Connect PC first.", Toast.LENGTH_LONG).show();
                            refresh();
                        }
                    });
                }
            });
            syncPhotosBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.sync.syncAllPhotosToTablet(new SyncEngine.DataCallback<String>() {
                        @Override public void onResult(String msg) {
                            Toast.makeText(ui.ctx, msg, Toast.LENGTH_LONG).show();
                            refresh();
                        }
                    });
                }
            });
            clrBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.cache.clearTempCache();
                    Toast.makeText(ui.ctx, "Temp cache cleared. Bundled & saved photos kept!", Toast.LENGTH_SHORT).show();
                    refresh();
                }
            });
            webBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    String host = ui.sync.getEffectiveHost();
                    if (host == null || host.length() == 0) { Toast.makeText(ui.ctx, "Pair over Wi-Fi first", Toast.LENGTH_SHORT).show(); return; }
                    ui.ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://" + host + ":" + ui.sync.getHttpPort() + "/")));
                }
            });
            mRow.addView(apkBtn, sp);
            mRow.addView(migBtn, sp);
            mRow.addView(syncPhotosBtn, sp);
            mRow.addView(clrBtn, sp);
            mRow.addView(webBtn);
            mCard.addView(wrapScrollRow(ui.ctx, mRow));
            col.addView(mCard, cardGap);

            LinearLayout ghWrap = new LinearLayout(ui.ctx);
            ghWrap.setOrientation(LinearLayout.HORIZONTAL);
            ghWrap.setGravity(Gravity.CENTER);
            ghWrap.setPadding(0, ui.dp(12), 0, ui.dp(4));
            Button ghBtn = ui.makePillBtn("GitHub: @dhruvaggarwal2810", Color.parseColor("#FF0D1117"), Color.WHITE);
            ghBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        ui.ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/dhruvaggarwal2810")));
                    } catch (Exception ignored) {
                        Toast.makeText(ui.ctx, "https://github.com/dhruvaggarwal2810", Toast.LENGTH_LONG).show();
                    }
                }
            });
            ghWrap.addView(ghBtn);
            col.addView(ghWrap);

            TextView aboutTv = ui.makeLabel("PhoneBox v2.7.2 · © 2026 Dhruv Aggarwal · All rights reserved", 12, pal[3], false);
            aboutTv.setGravity(Gravity.CENTER);
            aboutTv.setPadding(0, ui.dp(8), 0, ui.dp(4));
            col.addView(aboutTv);

            sv.addView(col);
            root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        private void stylePill(Button b, boolean active, int[] pal) {
            b.setBackground(roundRect(active ? pal[4] : pal[0], Color.parseColor("#26FFFFFF"), ui.dp(999), ui.dp(1)));
            b.setTextColor(active ? Color.parseColor("#0B0E14") : pal[2]);
        }

        public void refresh() {
            int[] pal = ui.getThemeColors();
            boolean isUsb = "usb".equals(ui.sync.getPrefs().getString("conn_mode", "wifi"));
            stylePill(wifiBtn, !isUsb, pal);
            stylePill(usbBtn, isUsb, pal);
            String curPerf = ui.sync.getPerfMode();
            for (int i = 0; i < perfBtns.size(); i++) stylePill(perfBtns.get(i), curPerf.equals(perfKeys.get(i)), pal);
            String curLay = ui.sync.getPrefs().getString("home_layout", "desk");
            for (int i = 0; i < layoutBtns.size(); i++) stylePill(layoutBtns.get(i), curLay.equals(layoutKeys.get(i)), pal);
            String curTh = ui.sync.getPrefs().getString("theme", "midnight");
            for (int i = 0; i < themeBtns.size(); i++) stylePill(themeBtns.get(i), curTh.equals(themeKeys.get(i)), pal);
            boolean use24 = ui.sync.getPrefs().getBoolean("time_24h", false);
            fmtBtn.setText(use24 ? "24h Clock" : "12h Clock");
            stylePill(fmtBtn, use24, pal);
            boolean autoR = ui.sync.getPrefs().getBoolean("auto_routines", false);
            routineBtn.setText(autoR ? "Auto Routines: On" : "Auto Routines: Off");
            stylePill(routineBtn, autoR, pal);

            Runtime rt = Runtime.getRuntime();
            long usedMem = rt.totalMemory() - rt.freeMemory();
            long maxMem = rt.maxMemory();
            String lastAge = ui.sync.getLastSuccessMs() > 0
                ? ((System.currentTimeMillis() - ui.sync.getLastSuccessMs()) / 1000L) + "s ago"
                : "Never";

            diagTv.setText(
                "Transport: " + ui.sync.getTransportMode() + " · Host: " + ui.sync.getPcHostname() + " (" + ui.sync.getEffectiveHost() + ")"
                + "\nDesktop Chromium Renderer: " + (ui.sync.isDesktopRendererActive() ? "Active (Desktop Mode)" : "Suspended (Saved PC RAM)")
                + "\nLast update: " + lastAge + " · Msgs: " + ui.sync.getMsgCount() + " · Data: " + fmtBytes(ui.sync.getBytesRx()) + " · Reconnects: " + ui.sync.getReconnectCount()
                + "\nPerformance: " + ui.sync.getPerfMode().toUpperCase(Locale.US) + " · App Heap: " + fmtBytes(usedMem) + " / " + fmtBytes(maxMem)
                + "\nCache (" + (ui.cache.isUsingExternalStorage() ? "External/SD" : "Internal") + "): " + fmtBytes(ui.cache.getDiskUsageBytes()) + " used · " + fmtBytes(ui.cache.getAvailableStorageBytes()) + " free"
            );
        }
    }

    /** Personalized Scorpio (28 Oct) Daily Horoscope Window with constellation backdrop & live daily sync. */
    public static final class HoroscopePanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final AmbientGlowView cosmicBg;
        private final TextView dateTv;
        private final TextView symbolTv;
        private final TextView signNameTv;
        private final TextView signDatesTv;
        private final TextView sourceBadgeTv;
        private final TextView readingTv;
        private final TextView luckyNumTv;
        private final TextView luckyColorTv;
        private final TextView moodTv;
        private final TextView loveValTv;
        private final TextView careerValTv;
        private final TextView wellnessValTv;
        private final View loveBarFill;
        private final View careerBarFill;
        private final View wellnessBarFill;
        private final LinearLayout bodySplit;
        private final LinearLayout leftCard;
        private final LinearLayout rightCol;
        private boolean isPortrait = false;
        private boolean loadedOnce = false;

        public HoroscopePanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = h > w && w > 0;
                    if (p != isPortrait) {
                        isPortrait = p;
                        post(new Runnable() { @Override public void run() { applyOrientation(); } });
                    }
                }
            };
            GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#080B16"), Color.parseColor("#18122E"), Color.parseColor("#0B0814")}
            );
            root.setBackground(bg);

            cosmicBg = new AmbientGlowView(ui.ctx, ui.sync, true);
            root.addView(cosmicBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout inner = new LinearLayout(ui.ctx);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(66));

            // Top Personalized Editorial Header (Scorpio Only)
            LinearLayout hdr = new LinearLayout(ui.ctx);
            hdr.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout titleCol = new LinearLayout(ui.ctx);
            titleCol.setOrientation(LinearLayout.VERTICAL);
            TextView eyeTv = ui.makeLabel("MY DAILY HOROSCOPE · BORN 28 OCT", 10.5f, Color.parseColor("#FF9E7A"), true);
            TextView titleTv = ui.makeLabel("Scorpio", 26, Color.WHITE, true);
            dateTv = ui.makeLabel("Today's Personalized Alignment", 12.5f, Color.parseColor("#B5C2E3"), false);
            titleCol.addView(eyeTv);
            titleCol.addView(titleTv);
            titleCol.addView(dateTv);
            hdr.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView bdayBadge = ui.makeLabel("28 OCT · SCORPIUS", 10.5f, Color.parseColor("#FFD584"), true);
            bdayBadge.setPadding(ui.dp(11), ui.dp(6), ui.dp(11), ui.dp(6));
            bdayBadge.setBackground(roundRect(Color.parseColor("#1EFFD584"), Color.parseColor("#44FFD584"), ui.dp(999), ui.dp(1)));

            Button refBtn = ui.makePillBtn("Refresh", Color.parseColor("#24FFFFFF"), Color.parseColor("#F3EAFF"));
            refBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { loadSign(true); }
            });
            Button menuBtn = ui.makePillBtn("Menu", Color.parseColor("#1FFFFFFF"), Color.WHITE);
            menuBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onRevealDock(); }
            });
            LinearLayout.LayoutParams bSp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bSp.leftMargin = ui.dp(8);
            hdr.addView(bdayBadge);
            hdr.addView(refBtn, bSp);
            hdr.addView(menuBtn, bSp);
            LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hdrLp.bottomMargin = ui.dp(14);
            inner.addView(hdr, hdrLp);

            // Main Split Card Area
            bodySplit = new LinearLayout(ui.ctx);
            bodySplit.setOrientation(LinearLayout.HORIZONTAL);

            leftCard = new LinearLayout(ui.ctx);
            leftCard.setOrientation(LinearLayout.VERTICAL);
            leftCard.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(16));
            leftCard.setBackground(roundRect(Color.parseColor("#18FFFFFF"), Color.parseColor("#32FFFFFF"), ui.dp(26), ui.dp(1)));

            LinearLayout heroRow = new LinearLayout(ui.ctx);
            heroRow.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout symBadge = new FrameLayout(ui.ctx);
            symBadge.setBackground(roundRect(Color.parseColor("#22FFD584"), Color.parseColor("#44FFD584"), ui.dp(16), ui.dp(1)));
            symbolTv = ui.makeLabel("\u264F", 30, Color.parseColor("#FFD584"), true);
            symbolTv.setGravity(Gravity.CENTER);
            symBadge.addView(symbolTv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            FrameLayout.LayoutParams sbWrap = new FrameLayout.LayoutParams(ui.dp(50), ui.dp(50));
            LinearLayout heroMeta = new LinearLayout(ui.ctx);
            heroMeta.setOrientation(LinearLayout.VERTICAL);
            heroMeta.setPadding(ui.dp(14), 0, ui.dp(8), 0);
            signNameTv = ui.makeLabel("Scorpio", 21, Color.WHITE, true);
            signDatesTv = ui.makeLabel("Oct 23 - Nov 21 · Water · Pluto", 12, Color.parseColor("#B5C2E3"), false);
            heroMeta.addView(signNameTv);
            heroMeta.addView(signDatesTv);
            heroRow.addView(symBadge, sbWrap);
            heroRow.addView(heroMeta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            sourceBadgeTv = ui.makeLabel("DAILY", 10, Color.parseColor("#0B0E18"), true);
            sourceBadgeTv.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            sourceBadgeTv.setBackground(roundRect(Color.parseColor("#FFD584"), Color.TRANSPARENT, ui.dp(999), 0));
            heroRow.addView(sourceBadgeTv);
            leftCard.addView(heroRow);

            View divider = new View(ui.ctx);
            divider.setBackgroundColor(Color.parseColor("#1FFFFFFF"));
            LinearLayout.LayoutParams dvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1));
            dvLp.topMargin = ui.dp(12);
            dvLp.bottomMargin = ui.dp(4);
            leftCard.addView(divider, dvLp);

            ScrollView rSv = new ScrollView(ui.ctx);
            rSv.setVerticalScrollBarEnabled(false);
            readingTv = ui.makeLabel("Loading your daily Scorpio guidance...", 18.5f, Color.parseColor("#F5F7FF"), false);
            readingTv.setLineSpacing(ui.dp(5), 1.28f);
            readingTv.setPadding(0, ui.dp(10), 0, ui.dp(8));
            rSv.addView(readingTv);
            leftCard.addView(rSv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout traitsRow = new LinearLayout(ui.ctx);
            traitsRow.setGravity(Gravity.CENTER_VERTICAL);
            traitsRow.setPadding(0, ui.dp(6), 0, 0);
            String[] traits = {"WATER ELEMENT", "PLUTO & MARS", "ANTARES \u2605"};
            for (int ti = 0; ti < traits.length; ti++) {
                TextView tr = ui.makeLabel(traits[ti], 9.5f, Color.parseColor("#CBD6F2"), true);
                tr.setPadding(ui.dp(9), ui.dp(4), ui.dp(9), ui.dp(4));
                tr.setBackground(roundRect(Color.parseColor("#1AFFFFFF"), Color.parseColor("#24FFFFFF"), ui.dp(999), ui.dp(1)));
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (ti > 0) tlp.leftMargin = ui.dp(6);
                traitsRow.addView(tr, tlp);
            }
            leftCard.addView(traitsRow);

            // Right side: Lucky bento tiles + Love / Career / Energy meters
            rightCol = new LinearLayout(ui.ctx);
            rightCol.setOrientation(LinearLayout.VERTICAL);

            LinearLayout chipRow = new LinearLayout(ui.ctx);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            luckyNumTv = addMiniStat(chipRow, "LUCKY NO.", "--", Color.parseColor("#FFD584"), 0.24f);
            luckyColorTv = addMiniStat(chipRow, "COLOR", "--", Color.parseColor("#C7A4FF"), 0.43f);
            moodTv = addMiniStat(chipRow, "MOOD", "--", Color.parseColor("#7CE8D0"), 0.33f);
            rightCol.addView(chipRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout metersCard = new LinearLayout(ui.ctx);
            metersCard.setOrientation(LinearLayout.VERTICAL);
            metersCard.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(14));
            metersCard.setBackground(roundRect(Color.parseColor("#18FFFFFF"), Color.parseColor("#2CFFFFFF"), ui.dp(24), ui.dp(1)));
            LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            mcLp.topMargin = ui.dp(10);

            TextView mHdr = ui.makeLabel("SCORPIO DAILY ALIGNMENT", 11, Color.parseColor("#FF9E7A"), true);
            mHdr.setPadding(0, 0, 0, ui.dp(10));
            metersCard.addView(mHdr);

            View[] barsOut = new View[2];
            loveValTv = addScoreBar(metersCard, "Love & Harmony", Color.parseColor("#FF7E9D"), barsOut);
            loveBarFill = barsOut[0];
            careerValTv = addScoreBar(metersCard, "Career & Focus", Color.parseColor("#70B8FF"), barsOut);
            careerBarFill = barsOut[0];
            wellnessValTv = addScoreBar(metersCard, "Energy & Vitality", Color.parseColor("#5AE6B5"), barsOut);
            wellnessBarFill = barsOut[0];
            metersCard.addView(new View(ui.ctx), new LinearLayout.LayoutParams(1, 0, 1f));
            TextView ownTv = ui.makeLabel("© 2026 Dhruv Aggarwal · All rights reserved", 9.5f, Color.parseColor("#8E9BB8"), false);
            metersCard.addView(ownTv);
            rightCol.addView(metersCard, mcLp);

            LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f);
            lcLp.rightMargin = ui.dp(12);
            bodySplit.addView(leftCard, lcLp);
            bodySplit.addView(rightCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));
            inner.addView(bodySplit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            root.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            renderPayload(ui.sync.horoscopeData != null ? ui.sync.horoscopeData : SyncEngine.buildOfflineHoroscope("scorpio"));
        }

        private TextView addMiniStat(LinearLayout parent, String label, String val, int accent, float weight) {
            LinearLayout box = new LinearLayout(ui.ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(ui.dp(11), ui.dp(11), ui.dp(11), ui.dp(11));
            box.setBackground(roundRect(Color.parseColor("#18FFFFFF"), Color.parseColor("#2AFFFFFF"), ui.dp(20), ui.dp(1)));
            TextView lblTv = ui.makeLabel(label, 9.5f, Color.parseColor("#A7B4D6"), true);
            TextView valTv = ui.makeLabel(val, 14f, accent, true);
            valTv.setSingleLine(true);
            valTv.setEllipsize(TextUtils.TruncateAt.END);
            valTv.setPadding(0, ui.dp(4), 0, 0);
            box.addView(lblTv);
            box.addView(valTv);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
            if (parent.getChildCount() > 0) lp.leftMargin = ui.dp(8);
            parent.addView(box, lp);
            return valTv;
        }

        private TextView addScoreBar(LinearLayout parent, String title, int color, View[] fillOut) {
            LinearLayout row = new LinearLayout(ui.ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, ui.dp(4), 0, ui.dp(5));
            TextView nameTv = ui.makeLabel(title, 13.5f, Color.parseColor("#EDF1FF"), true);
            TextView pctTv = ui.makeLabel("85%", 13.5f, color, true);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(pctTv);
            parent.addView(row);

            FrameLayout track = new FrameLayout(ui.ctx);
            track.setBackground(roundRect(Color.parseColor("#22FFFFFF"), Color.TRANSPARENT, ui.dp(999), 0));
            View fill = new View(ui.ctx);
            fill.setBackground(roundRect(color, Color.TRANSPARENT, ui.dp(999), 0));
            track.addView(fill, new FrameLayout.LayoutParams(ui.dp(120), ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(10));
            tLp.bottomMargin = ui.dp(10);
            parent.addView(track, tLp);
            fillOut[0] = fill;
            return pctTv;
        }

        private void applyOrientation() {
            if (isPortrait) {
                bodySplit.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.56f);
                lLp.bottomMargin = ui.dp(10);
                leftCard.setLayoutParams(lLp);
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.44f));
            } else {
                bodySplit.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f);
                lLp.rightMargin = ui.dp(12);
                leftCard.setLayoutParams(lLp);
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));
            }
        }

        private void loadSign(boolean force) {
            ui.sync.loadHoroscope("scorpio", force, new SyncEngine.DataCallback<JSONObject>() {
                @Override public void onResult(JSONObject res) {
                    if (res != null) renderPayload(res);
                }
            });
        }

        private void setBarWidth(final View fill, final int pct) {
            if (!(fill.getParent() instanceof View)) return;
            final View track = (View) fill.getParent();
            track.post(new Runnable() {
                @Override public void run() {
                    int tw = track.getWidth();
                    if (tw <= 0) tw = ui.dp(220);
                    ViewGroup.LayoutParams lp = fill.getLayoutParams();
                    lp.width = Math.max(ui.dp(12), Math.round(tw * Math.max(0, Math.min(100, pct)) / 100f));
                    fill.setLayoutParams(lp);
                }
            });
        }

        public void renderPayload(JSONObject h) {
            if (h == null) return;
            setIfDiff(dateTv, h.optString("date", "Today's Horoscope") + " · Personalized Scorpio Forecast");
            setIfDiff(symbolTv, h.optString("symbol", "\u264F"));
            setIfDiff(signNameTv, h.optString("name", "Scorpio"));
            setIfDiff(signDatesTv, h.optString("dates", "Oct 23 - Nov 21") + " · " + h.optString("element", "Water") + " · " + h.optString("planet", "Pluto"));
            boolean live = "live".equals(h.optString("source", ""));
            setIfDiff(sourceBadgeTv, live ? "LIVE DAILY" : "DAILY GUIDE");
            setIfDiff(readingTv, h.optString("horoscope", ""));
            setIfDiff(luckyNumTv, String.valueOf(h.optInt("luckyNumber", 7)));
            setIfDiff(luckyColorTv, h.optString("luckyColor", "Gold"));
            setIfDiff(moodTv, h.optString("mood", "Focused"));
            int love = h.optInt("love", 85);
            int career = h.optInt("career", 88);
            int wellness = h.optInt("wellness", 84);
            setIfDiff(loveValTv, love + "%");
            setIfDiff(careerValTv, career + "%");
            setIfDiff(wellnessValTv, wellness + "%");
            setBarWidth(loveBarFill, love);
            setBarWidth(careerBarFill, career);
            setBarWidth(wellnessBarFill, wellness);
        }

        public void setActive(boolean on) {
            if (cosmicBg != null) cosmicBg.setActive(on);
        }

        public void refresh() {
            if (!loadedOnce) {
                loadedOnce = true;
                loadSign(false);
            } else if (ui.sync.horoscopeData != null) {
                renderPayload(ui.sync.horoscopeData);
            }
        }
    }
}
