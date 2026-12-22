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
import android.view.animation.DecelerateInterpolator;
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
    private android.app.AlertDialog activeDialog;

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
            return new int[]{ bg, Color.parseColor("#FFFFFF"), Color.parseColor("#1D1D1F"), Color.parseColor("#545861"), Color.parseColor("#005EC4"), Color.parseColor("#1C1D1D1F") };
        } else if ("ocean".equals(th)) {
            return new int[]{ Color.parseColor("#07121F"), Color.parseColor("#0E2036"), Color.parseColor("#F6F7FA"), Color.parseColor("#A6AFBF"), UiTokens.CYAN, UiTokens.HAIRLINE_14 };
        } else if ("sage".equals(th)) {
            return new int[]{ Color.parseColor("#0B1612"), Color.parseColor("#13231D"), Color.parseColor("#F6F7FA"), Color.parseColor("#A6AFBF"), UiTokens.MINT, UiTokens.HAIRLINE_14 };
        } else if ("warm".equals(th)) {
            return new int[]{ Color.parseColor("#14100D"), Color.parseColor("#1E1814"), Color.parseColor("#F6F7FA"), Color.parseColor("#CBB5A4"), UiTokens.GOLD, UiTokens.HAIRLINE_14 };
        } else if ("blush".equals(th)) {
            return new int[]{ Color.parseColor("#190E14"), Color.parseColor("#25161F"), Color.parseColor("#F6F7FA"), Color.parseColor("#CCA8B7"), Color.parseColor("#F472B6"), UiTokens.HAIRLINE_14 };
        }
        return new int[]{ UiTokens.BASE_INK, UiTokens.RAISED_INK, UiTokens.TEXT_PRIMARY, UiTokens.TEXT_SECONDARY, UiTokens.CYAN, UiTokens.HAIRLINE_14 };
    }

    public boolean isLightTheme() {
        String th = sync.getPrefs().getString("theme", "midnight");
        return "silver".equals(th) || "cream".equals(th);
    }

    public int cardGradientEnd(int cardBg) {
        if (!isLightTheme()) return getThemeColors()[0];
        return cardBg == Color.WHITE ? Color.parseColor("#F2F4F8") : Color.parseColor("#EFECE5");
    }

    public int neutralFill() {
        return isLightTheme() ? Color.parseColor("#E5E8EF") : UiTokens.GRAPHITE;
    }

    public void showTrackedDialog(android.app.AlertDialog dlg) {
        if (ctx instanceof android.app.Activity && ((android.app.Activity) ctx).isFinishing()) return;
        dismissActiveDialog();
        activeDialog = dlg;
        dlg.show();
    }

    public void dismissActiveDialog() {
        if (activeDialog != null) {
            try {
                if (activeDialog.isShowing()) activeDialog.dismiss();
            } catch (Exception ignored) {}
            activeDialog = null;
        }
    }

    private LinearLayout makeCard(int bg, int stroke) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setBackground(gradientRect(bg, cardGradientEnd(bg), stroke, dp(22), dp(1)));
        return box;
    }

    private Button makePillBtn(String label, int bg, int fg) {
        return UiTokens.makeActionButton(ctx, label, bg, fg, 999, label);
    }

    private TextView makeLabel(String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiTokens.safeCaptionSp(sp));
        tv.setTextColor(color);
        tv.setTypeface(bold ? UiTokens.typefaceMedium() : UiTokens.typefaceRegular());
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

    /** Sample vibrant primary + complementary ambient palette colors from album artwork. */
    public static int[] sampleAmbientPalette(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) {
            return new int[]{Color.parseColor("#C22539"), Color.parseColor("#D4891C")};
        }
        int w = bmp.getWidth(), h = bmp.getHeight();
        float[] bestA = new float[]{0f, 0f, 0f};
        float bestScoreA = -1f;
        float[] bestB = new float[]{0f, 0f, 0f};
        float bestScoreB = -1f;
        float[] hsv = new float[3];
        long sumR = 0, sumG = 0, sumB = 0, count = 0;
        int stepX = Math.max(1, w / 8), stepY = Math.max(1, h / 8);
        for (int y = stepY / 2; y < h; y += stepY) {
            for (int x = stepX / 2; x < w; x += stepX) {
                int c = bmp.getPixel(x, y);
                int cr = Color.red(c), cg = Color.green(c), cb = Color.blue(c);
                sumR += cr; sumG += cg; sumB += cb; count++;
                Color.colorToHSV(c, hsv);
                float sat = hsv[1], val = hsv[2];
                float score = (sat * 1.6f + 0.15f) * (val > 0.15f && val < 0.96f ? 1f : 0.45f);
                if (y < h / 2 || bestScoreA < 0f) {
                    if (score > bestScoreA) {
                        bestScoreA = score;
                        bestA[0] = hsv[0]; bestA[1] = sat; bestA[2] = val;
                    }
                }
                if (y >= h / 2 || x >= w / 2) {
                    float hueDist = Math.abs(hsv[0] - bestA[0]);
                    if (hueDist > 180f) hueDist = 360f - hueDist;
                    float scoreB = score * (0.6f + hueDist / 160f);
                    if (scoreB > bestScoreB) {
                        bestScoreB = scoreB;
                        bestB[0] = hsv[0]; bestB[1] = sat; bestB[2] = val;
                    }
                }
            }
        }
        if (count == 0) {
            return new int[]{Color.parseColor("#C22539"), Color.parseColor("#D4891C")};
        }
        int avgCol = Color.rgb(
            Math.min(180, Math.max(24, (int) (sumR / count))),
            Math.min(180, Math.max(24, (int) (sumG / count))),
            Math.min(190, Math.max(28, (int) (sumB / count)))
        );
        int colA = boostAuraColor(bestScoreA > 0.25f ? Color.HSVToColor(new float[]{bestA[0], Math.max(0.55f, bestA[1]), Math.min(0.82f, Math.max(0.45f, bestA[2]))}) : avgCol);
        float hueB = (bestScoreB > 0.25f) ? bestB[0] : ((bestA[0] + 42f) % 360f);
        float satB = (bestScoreB > 0.25f) ? Math.max(0.52f, bestB[1]) : 0.65f;
        int colB = boostAuraColor(Color.HSVToColor(new float[]{hueB, satB, 0.78f}));
        return new int[]{colA, colB};
    }

    private static int boostAuraColor(int c) {
        int r = Math.max(24, Math.min(230, Color.red(c)));
        int g = Math.max(18, Math.min(210, Color.green(c)));
        int b = Math.max(24, Math.min(235, Color.blue(c)));
        return Color.rgb(r, g, b);
    }

    /** Sample dark tinted ambient background color directly from album artwork pixels. */
    public static int sampleAmbientColor(Bitmap bmp) {
        int c = sampleAmbientPalette(bmp)[0];
        return Color.rgb(
            Math.min(92, Math.max(16, (int) (Color.red(c) * 0.45f))),
            Math.min(92, Math.max(18, (int) (Color.green(c) * 0.45f))),
            Math.min(96, Math.max(20, (int) (Color.blue(c) * 0.48f)))
        );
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
            float cl = Math.max(0.0f, Math.min(1f, f));
            if (Math.abs(cl - frac) > 0.003f) {
                frac = cl;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.parseColor("#221C352B"));
            rf.set(0, 0, w, h);
            c.drawRoundRect(rf, r, r, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, h * 0.12f));
            p.setColor(Color.argb(58, 94, 247, 197));
            c.drawRoundRect(rf, r, r, p);

            if (frac > 0.005f) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.parseColor("#5EF7C5"));
                float fw = Math.max(h, w * frac);
                rf.set(0, 0, fw, h);
                c.drawRoundRect(rf, r, r, p);
                if (fw > h * 1.4f) {
                    p.setColor(Color.argb(170, 255, 255, 255));
                    c.drawCircle(fw - r, r, r * 0.42f, p);
                }
            }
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
            if (shader == null || bmp == null || bmp.isRecycled()) return;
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
        private static final int[] ORBIT_COLS = {
            Color.parseColor("#5EF7C5"), Color.parseColor("#52D8DD"), Color.parseColor("#4CF19E"),
            Color.parseColor("#45DFB5"), Color.parseColor("#6BFFCD"), Color.parseColor("#49D4C9")
        };
        private final SyncEngine sync;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Handler h = new Handler(Looper.getMainLooper());
        private final RectF ov = new RectF();
        private boolean active = false;
        private boolean intense = false;

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (!active) return;
                long delay = MotionPolicy.ambientBackdropDelayMs(false, sync.getPerfMode(), sync.isReducedMotion(), sync.isLowBatteryEco());
                if (delay < 0L) return;
                invalidate();
                h.postDelayed(this, delay);
            }
        };

        public MintOrbitView(Context ctx, SyncEngine sync) {
            super(ctx);
            this.sync = sync;
            UiTokens.setDecorative(this);
        }

        public void setActive(boolean on) {
            this.active = on;
            h.removeCallbacks(frame);
            invalidate();
            long delay = MotionPolicy.ambientBackdropDelayMs(false, sync.getPerfMode(), sync.isReducedMotion(), sync.isLowBatteryEco());
            if (on && delay > 0L) h.postDelayed(frame, delay);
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
            boolean staticMode = MotionPolicy.isEffectiveEco(sync.getPerfMode(), sync.isReducedMotion(), sync.isLowBatteryEco());
            double t = staticMode ? 0.65 : (System.currentTimeMillis() * (intense ? 0.0022 : 0.0012));
            float cx = w * 0.5f, cy = hPx * 0.44f;
            float baseR = Math.min(w, hPx) * 0.31f;
            float scaleRef = Math.min(w, hPx) / 600f;

            p.setColor(Color.argb(42, 48, 224, 156));
            c.drawCircle(cx, cy, baseR * 1.42f, p);

            for (int i = 0; i < 10; i++) {
                double ang = t + i * (Math.PI * 2.0 / 10.0);
                double wave = 0.5 + 0.5 * Math.sin(t * 1.7 + i * 0.85);
                float orbitR = baseR * (0.86f + 0.14f * (float) Math.sin(t * 0.9 + i));
                float bx = cx + (float) Math.cos(ang) * orbitR;
                float by = cy + (float) Math.sin(ang) * orbitR * 0.88f;
                float rx = (12f + 16f * (float) wave) * scaleRef;
                float ry = rx * (0.82f + 0.28f * (float) Math.cos(ang * 2.0));
                p.setColor(ORBIT_COLS[i % ORBIT_COLS.length]);
                p.setAlpha(45 + Math.round(135f * (float) wave));
                ov.set(bx - rx, by - ry, bx + rx, by + ry);
                c.save();
                c.rotate((float) Math.toDegrees(ang) + 25f, bx, by);
                c.drawOval(ov, p);
                c.restore();
            }

            for (int d = 0; d < 6; d++) {
                double ang = -t * 0.65 + d * (Math.PI * 2.0 / 6.0);
                float spread = (float) ((t * 0.35 + d * 0.19) % 1.0);
                float sr = baseR * (1.10f + 0.62f * spread);
                float sx = cx + (float) Math.cos(ang) * sr;
                float sy = cy + (float) Math.sin(ang) * sr * 0.85f;
                float rad = Math.max(4f, (20f - 14f * spread) * scaleRef);
                p.setColor(d % 2 == 0 ? UiTokens.MINT : UiTokens.CYAN);
                p.setAlpha(Math.round(125f * (1f - spread)));
                c.drawCircle(sx, sy, rad, p);
            }
            p.setAlpha(255);
        }
    }

    /** Unified lightweight motion-graphics layer for Music, Horoscope, Home, and Apps (zero onDraw allocs). */
    private static final class AmbientGlowView extends View {
        public static final int MODE_HALO = 0;
        public static final int MODE_COSMIC = 1;
        public static final int MODE_REEDED = 2;
        public static final int MODE_RESONANCE = 3;
        public static final int MODE_MATRIX = 4;

        private static final float[][] SCORPIUS_STARS = {
            {0.16f, 0.22f}, {0.21f, 0.34f}, {0.24f, 0.48f},
            {0.34f, 0.38f}, {0.46f, 0.44f}, {0.58f, 0.56f},
            {0.65f, 0.70f}, {0.74f, 0.77f}, {0.83f, 0.73f}, {0.86f, 0.62f}
        };

        private final SyncEngine sync;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Handler h = new Handler(Looper.getMainLooper());
        private final int mode;
        private int accentColor = Color.parseColor("#C22539");
        private int secondaryColor = Color.parseColor("#D4891C");
        private Shader cosmicGlowA, cosmicGlowB, orbShaderA, orbShaderB, orbShaderC;
        private float orbR = 260f;
        private boolean active = false;

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (!active) return;
                long delay = MotionPolicy.ambientBackdropDelayMs(mode == MODE_COSMIC, sync.getPerfMode(), sync.isReducedMotion(), sync.isLowBatteryEco());
                if (delay < 0L) return;
                invalidate();
                h.postDelayed(this, delay);
            }
        };

        public AmbientGlowView(Context ctx, SyncEngine sync, boolean cosmicMode) {
            this(ctx, sync, cosmicMode ? MODE_COSMIC : MODE_HALO);
        }

        public AmbientGlowView(Context ctx, SyncEngine sync, int mode) {
            super(ctx);
            this.sync = sync;
            this.mode = mode;
            if (mode != MODE_RESONANCE) {
                this.accentColor = UiTokens.MINT;
            }
            UiTokens.setDecorative(this);
        }

        public void setAccentColor(int col) {
            this.accentColor = col;
            if (mode == MODE_RESONANCE) rebuildAuraShaders(getWidth(), getHeight());
            invalidate();
        }

        public void setPaletteColors(int primary, int secondary) {
            if (this.accentColor == primary && this.secondaryColor == secondary) return;
            this.accentColor = primary;
            this.secondaryColor = secondary;
            rebuildAuraShaders(getWidth(), getHeight());
            invalidate();
        }

        private void rebuildAuraShaders(int w, int hPx) {
            if (mode != MODE_RESONANCE || w <= 0 || hPx <= 0) return;
            orbR = Math.max(w, hPx) * 0.56f;
            int r1 = Color.red(accentColor), g1 = Color.green(accentColor), b1 = Color.blue(accentColor);
            int r2 = Color.red(secondaryColor), g2 = Color.green(secondaryColor), b2 = Color.blue(secondaryColor);
            int r3 = (r1 + r2) / 2, g3 = (g1 + g2) / 2, b3 = (b1 + b2) / 2;
            orbShaderA = new RadialGradient(
                0f, 0f, orbR,
                new int[]{Color.argb(175, r1, g1, b1), Color.argb(72, r1, g1, b1), Color.TRANSPARENT},
                new float[]{0f, 0.48f, 1f},
                Shader.TileMode.CLAMP
            );
            orbShaderB = new RadialGradient(
                0f, 0f, orbR * 0.92f,
                new int[]{Color.argb(160, r2, g2, b2), Color.argb(60, r2, g2, b2), Color.TRANSPARENT},
                new float[]{0f, 0.46f, 1f},
                Shader.TileMode.CLAMP
            );
            orbShaderC = new RadialGradient(
                0f, 0f, orbR * 0.86f,
                new int[]{Color.argb(115, r3, g3, b3), Color.argb(38, r3, g3, b3), Color.TRANSPARENT},
                new float[]{0f, 0.50f, 1f},
                Shader.TileMode.CLAMP
            );
        }

        public void setActive(boolean on) {
            this.active = on;
            h.removeCallbacks(frame);
            invalidate();
            long delay = MotionPolicy.ambientBackdropDelayMs(mode == MODE_COSMIC, sync.getPerfMode(), sync.isReducedMotion(), sync.isLowBatteryEco());
            if (on && delay > 0L) {
                h.postDelayed(frame, delay);
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (mode == MODE_COSMIC && w > 0 && h > 0) {
                float glowR = Math.min(w, h) * 0.44f;
                cosmicGlowA = new RadialGradient(w * 0.72f, h * 0.32f, glowR, Color.argb(44, 255, 118, 88), Color.TRANSPARENT, Shader.TileMode.CLAMP);
                cosmicGlowB = new RadialGradient(w * 0.18f, h * 0.76f, glowR * 0.85f, Color.argb(38, 168, 120, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP);
            } else if (mode == MODE_RESONANCE && w > 0 && h > 0) {
                rebuildAuraShaders(w, h);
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
            boolean staticMode = MotionPolicy.isEffectiveEco(sync.getPerfMode(), sync.isReducedMotion(), sync.isLowBatteryEco());
            double t = staticMode ? 0.65 : (System.currentTimeMillis() * 0.0014);
            if (mode == MODE_COSMIC) {
                float glowR = Math.min(w, hPx) * 0.44f;
                p.setStyle(Paint.Style.FILL);
                p.setShader(cosmicGlowA);
                c.drawCircle(w * 0.72f, hPx * 0.32f, glowR, p);
                p.setShader(cosmicGlowB);
                c.drawCircle(w * 0.18f, hPx * 0.76f, glowR * 0.85f, p);
                p.setShader(null);

                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.6f);
                p.setColor(Color.argb(46, 255, 213, 132));
                c.drawLine(SCORPIUS_STARS[0][0] * w, SCORPIUS_STARS[0][1] * hPx, SCORPIUS_STARS[3][0] * w, SCORPIUS_STARS[3][1] * hPx, p);
                c.drawLine(SCORPIUS_STARS[1][0] * w, SCORPIUS_STARS[1][1] * hPx, SCORPIUS_STARS[3][0] * w, SCORPIUS_STARS[3][1] * hPx, p);
                c.drawLine(SCORPIUS_STARS[2][0] * w, SCORPIUS_STARS[2][1] * hPx, SCORPIUS_STARS[3][0] * w, SCORPIUS_STARS[3][1] * hPx, p);
                for (int si = 3; si < SCORPIUS_STARS.length - 1; si++) {
                    c.drawLine(SCORPIUS_STARS[si][0] * w, SCORPIUS_STARS[si][1] * hPx, SCORPIUS_STARS[si + 1][0] * w, SCORPIUS_STARS[si + 1][1] * hPx, p);
                }

                p.setStyle(Paint.Style.FILL);
                for (int si = 0; si < SCORPIUS_STARS.length; si++) {
                    float pulse = staticMode ? 0.5f : (0.5f + 0.5f * (float) Math.sin(t * 1.9 + si * 0.9));
                    boolean antares = (si == 4);
                    p.setColor(antares ? Color.argb(Math.round(170 + 80 * pulse), 255, 146, 102) : Color.argb(Math.round(120 + 95 * pulse), 255, 224, 165));
                    c.drawCircle(SCORPIUS_STARS[si][0] * w, SCORPIUS_STARS[si][1] * hPx, antares ? (4.4f + 1.4f * pulse) : (2.2f + 0.8f * pulse), p);
                }
                for (int i = 0; i < 18; i++) {
                    float sx = ((i * 197 + 43) % 100) / 100f * w;
                    float sy = ((i * 131 + 19) % 100) / 100f * hPx;
                    float tw = staticMode ? 0.5f : (float) (0.5 + 0.5 * Math.sin(t * 1.7 + i * 1.3));
                    int alpha = 45 + Math.round(125f * tw);
                    p.setColor(Color.argb(alpha, (i % 3 == 0) ? 255 : 210, (i % 3 == 0) ? 215 : 195, (i % 3 == 0) ? 160 : 255));
                    c.drawCircle(sx, sy, (i % 4 == 0) ? 2.6f : 1.6f, p);
                }
            } else if (mode == MODE_REEDED) {
                float ox = w * (0.28f + 0.12f * (float) Math.sin(t * 0.55));
                float oy = hPx * (0.34f + 0.10f * (float) Math.cos(t * 0.48));
                float ox2 = w * (0.76f + 0.10f * (float) Math.cos(t * 0.42));
                float oy2 = hPx * (0.68f + 0.12f * (float) Math.sin(t * 0.52));
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb(34, 101, 230, 180));
                c.drawCircle(ox, oy, Math.min(w, hPx) * 0.44f, p);
                p.setColor(Color.argb(28, 100, 216, 255));
                c.drawCircle(ox2, oy2, Math.min(w, hPx) * 0.38f, p);
                int cols = 14;
                float bw = w / (float) cols;
                for (int i = 0; i < cols; i++) {
                    float wave = staticMode ? 0.45f : (0.5f + 0.5f * (float) Math.sin(t * 1.15 - i * 0.48));
                    p.setColor(Color.argb(Math.round(6f + wave * 14f), 255, 255, 255));
                    c.drawRect(i * bw, 0, i * bw + bw * 0.45f, hPx, p);
                }
            } else if (mode == MODE_RESONANCE) {
                // Lush Apple Music swirling multi-color atmospheric aura orbs (0 allocations inside onDraw)
                c.drawColor(Color.parseColor("#08060B"));
                if (orbShaderA == null) rebuildAuraShaders(w, hPx);
                float drift = staticMode ? 0f : 1f;
                float ox1 = w * (0.28f + 0.15f * drift * (float) Math.sin(t * 0.48));
                float oy1 = hPx * (0.42f + 0.16f * drift * (float) Math.cos(t * 0.40));
                float ox2 = w * (0.74f + 0.14f * drift * (float) Math.cos(t * 0.44));
                float oy2 = hPx * (0.46f + 0.15f * drift * (float) Math.sin(t * 0.52));
                float ox3 = w * (0.50f + 0.18f * drift * (float) Math.sin(t * 0.34 + 1.4));
                float oy3 = hPx * (0.64f + 0.14f * drift * (float) Math.cos(t * 0.38 + 0.8));

                p.setStyle(Paint.Style.FILL);
                p.setShader(orbShaderA);
                c.save();
                c.translate(ox1, oy1);
                c.scale(1.12f, 0.94f);
                c.drawCircle(0f, 0f, orbR, p);
                c.restore();

                p.setShader(orbShaderB);
                c.save();
                c.translate(ox2, oy2);
                c.scale(1.06f, 0.92f);
                c.drawCircle(0f, 0f, orbR * 0.92f, p);
                c.restore();

                p.setShader(orbShaderC);
                c.save();
                c.translate(ox3, oy3);
                c.drawCircle(0f, 0f, orbR * 0.86f, p);
                c.restore();
                p.setShader(null);
            } else if (mode == MODE_MATRIX) {
                int cols = 14, rows = 8;
                float cw = w / (float) cols, rh = hPx / (float) rows;
                p.setStyle(Paint.Style.FILL);
                for (int ry = 0; ry < rows; ry++) {
                    for (int rx = 0; rx < cols; rx++) {
                        float wv = staticMode ? 0.45f : (0.5f + 0.5f * (float) Math.sin(t * 1.3 - rx * 0.45 - ry * 0.35));
                        p.setColor(Color.argb(Math.round(14f + wv * 32f), 101, 230, 180));
                        c.drawCircle((rx + 0.5f) * cw, (ry + 0.5f) * rh, 1.8f + wv * 2.1f, p);
                    }
                }
            } else {
                float cx = w * 0.5f, cy = hPx * 0.5f;
                float r = Math.min(w, hPx) * (0.43f + (staticMode ? 0f : 0.04f * (float) Math.sin(t * 2.1)));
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
        private final ScrollView portraitScroll;
        private final LinearLayout twoRows, topRow, botRow, statsCol;
        private final FrameLayout heroCard, photoTile, playCircle;
        private final LinearLayout nowCard;
        private final TickRingView tickRing;
        private final TextView dayTv, timeTv, bottomInfoTv;
        private final TextView cpuValTv, cpuSubTv, ramValTv, ramSubTv, diskValTv, diskSubTv, netValTv, netSubTv;
        private final TextView musicTitleTv, musicArtistTv;
        private final RoundedImageView homePhotoIv, albumIv;
        private final GlyphView playGlyph, albumFallbackGlyph;
        private final FrameLayout albumBox;
        private final Button focusPillBtn;
        private String loadedWp = "";
        private String loadedArtId = "";
        private String appliedLayout = "";
        private boolean appliedMediaEnabled = true;
        private boolean isPortrait = false;
        private final SimpleDateFormat dfFmt = new SimpleDateFormat("EEEE, MMMM d", Locale.US);
        private final SimpleDateFormat tf12Fmt = new SimpleDateFormat("h:mm", Locale.US);
        private final SimpleDateFormat tf24Fmt = new SimpleDateFormat("HH:mm", Locale.US);
        private final SimpleDateFormat apFmt = new SimpleDateFormat("a", Locale.US);
        private final Date tmpNow = new Date();

        public HomePanel(final DashboardViews ui) {
            this.ui = ui;
            int[] pal = ui.getThemeColors();
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = ClockMetrics.isPortrait(w, h);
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

            // TOP ROW: Hero Clock | 2x2 Stat Tiles
            topRow = new LinearLayout(ui.ctx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);

            heroCard = new FrameLayout(ui.ctx);
            heroCard.setBackground(gradientRect(pal[1], ui.cardGradientEnd(pal[1]), pal[5], ui.dp(24), ui.dp(1)));
            UiTokens.makeFocusable(heroCard);
            heroCard.setContentDescription("Open full-screen clock gallery");
            tickRing = new TickRingView(ui.ctx);
            tickRing.setTickColor(pal[3]);
            UiTokens.setDecorative(tickRing);
            heroCard.addView(tickRing, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout heroInner = new LinearLayout(ui.ctx);
            heroInner.setOrientation(LinearLayout.VERTICAL);
            heroInner.setGravity(Gravity.CENTER);
            heroInner.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
            dayTv = ui.makeLabel("Sunday, Dec 20", 14, pal[3], false);
            dayTv.setSingleLine(true);
            dayTv.setGravity(Gravity.CENTER);
            timeTv = ui.makeLabel("10:09", 46, pal[2], true);
            UiTokens.applyTabular(timeTv);
            timeTv.setSingleLine(true);
            timeTv.setGravity(Gravity.CENTER);
            if (Build.VERSION.SDK_INT >= 21) Api21Compat.setLetterSpacing(timeTv, -0.04f);

            LinearLayout botLine = new LinearLayout(ui.ctx);
            botLine.setOrientation(LinearLayout.HORIZONTAL);
            botLine.setGravity(Gravity.CENTER);
            botLine.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), 0);
            bottomInfoTv = ui.makeLabel("Make room for focus", 12, pal[3], false);
            bottomInfoTv.setSingleLine(true);
            bottomInfoTv.setMaxWidth(ui.dp(160));
            bottomInfoTv.setEllipsize(TextUtils.TruncateAt.END);
            focusPillBtn = ui.makePillBtn("Focus", ui.neutralFill(), pal[2]);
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

            TextView sigTv = ui.makeLabel("© 2026 Dhruv Aggarwal · All rights reserved", 12f, pal[3], false);
            sigTv.setAlpha(0.76f);
            FrameLayout.LayoutParams sigLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            sigLp.bottomMargin = ui.dp(6);
            heroCard.addView(sigTv, sigLp);

            heroCard.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onNavigate("clock"); }
            });
            topRow.addView(heroCard);

            // Top-Right: Dark Nocturne Glass 2x2 Stats Grid with Coral-accented CPU tile (no blinding white box)
            statsCol = new LinearLayout(ui.ctx);
            statsCol.setOrientation(LinearLayout.VERTICAL);

            LinearLayout sRow1 = new LinearLayout(ui.ctx);
            sRow1.setOrientation(LinearLayout.HORIZONTAL);
            boolean light = ui.isLightTheme();
            int darkTileBg = light ? pal[1] : UiTokens.GRAPHITE;
            int cpuAccent = light ? Color.parseColor("#B91C1C") : UiTokens.CORAL;
            int ramAccent = light ? Color.parseColor("#005EC4") : UiTokens.CYAN;
            int diskAccent = light ? Color.parseColor("#0F766E") : UiTokens.MINT;
            int netAccent = light ? Color.parseColor("#5B21B6") : UiTokens.VIOLET;
            LinearLayout cpuTile = buildStatTile("CPU", darkTileBg, cpuAccent, pal[3], cpuAccent, GlyphView.CPU);
            cpuTile.setBackground(UiTokens.surface(darkTileBg, ui.cardGradientEnd(darkTileBg), Color.parseColor("#55FF675C"), ui.dp(20), ui.dp(1)));
            UiTokens.makeFocusable(cpuTile);
            cpuTile.setContentDescription("PC CPU load, open diagnostics and settings");
            cpuValTv = (TextView) cpuTile.getTag(R.id.tag_stat_val);
            cpuSubTv = (TextView) cpuTile.getTag(R.id.tag_stat_sub);
            cpuTile.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onNavigate("settings"); } });

            LinearLayout ramTile = buildStatTile("Memory", darkTileBg, pal[2], pal[3], ramAccent, GlyphView.RAM);
            ramValTv = (TextView) ramTile.getTag(R.id.tag_stat_val);
            ramSubTv = (TextView) ramTile.getTag(R.id.tag_stat_sub);
            LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            t1Lp.rightMargin = ui.dp(8);
            sRow1.addView(cpuTile, t1Lp);
            sRow1.addView(ramTile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            LinearLayout sRow2 = new LinearLayout(ui.ctx);
            sRow2.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout diskTile = buildStatTile("Storage", darkTileBg, pal[2], pal[3], diskAccent, GlyphView.DISK);
            diskValTv = (TextView) diskTile.getTag(R.id.tag_stat_val);
            diskSubTv = (TextView) diskTile.getTag(R.id.tag_stat_sub);

            LinearLayout netTile = buildStatTile("Network", darkTileBg, pal[2], pal[3], netAccent, GlyphView.NET);
            netValTv = (TextView) netTile.getTag(R.id.tag_stat_val);
            netSubTv = (TextView) netTile.getTag(R.id.tag_stat_sub);
            sRow2.addView(diskTile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f) {{ rightMargin = ui.dp(8); }});
            sRow2.addView(netTile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            LinearLayout.LayoutParams sr1Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            sr1Lp.bottomMargin = ui.dp(8);
            statsCol.addView(sRow1, sr1Lp);
            statsCol.addView(sRow2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            topRow.addView(statsCol);
            twoRows.addView(topRow);

            // BOTTOM ROW: Photo Tile | Crimson Now Playing Card
            botRow = new LinearLayout(ui.ctx);
            botRow.setOrientation(LinearLayout.HORIZONTAL);

            photoTile = new FrameLayout(ui.ctx);
            photoTile.setBackground(roundRect(UiTokens.GRAPHITE, pal[5], ui.dp(24), ui.dp(1)));
            UiTokens.makeFocusable(photoTile);
            photoTile.setContentDescription("Photos and wallpapers gallery");
            homePhotoIv = new RoundedImageView(ui.ctx, ui.dp(24));
            photoTile.addView(homePhotoIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View scrim = new View(ui.ctx);
            GradientDrawable scrimGd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Color.TRANSPARENT, Color.parseColor("#B407090E")});
            scrimGd.setCornerRadius(ui.dp(24));
            scrim.setBackground(scrimGd);
            UiTokens.setDecorative(scrim);
            photoTile.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(84), Gravity.BOTTOM));

            LinearLayout pLblRow = new LinearLayout(ui.ctx);
            pLblRow.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
            pLblRow.setGravity(Gravity.BOTTOM);
            TextView pLeft = ui.makeLabel("Photos", 16, Color.WHITE, true);
            TextView pRight = ui.makeLabel("Library \u2192", 14, UiTokens.TEXT_PRIMARY, false);
            pLblRow.addView(pLeft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pLblRow.addView(pRight);
            photoTile.addView(pLblRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            photoTile.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onNavigate("photos"); }
            });
            botRow.addView(photoTile);

            nowCard = new LinearLayout(ui.ctx);
            nowCard.setOrientation(LinearLayout.VERTICAL);
            nowCard.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14));
            nowCard.setBackground(gradientRect(UiTokens.CRIMSON, UiTokens.CRIMSON_DEEP, UiTokens.HAIRLINE_16, ui.dp(24), ui.dp(1)));
            UiTokens.makeFocusable(nowCard);
            nowCard.setContentDescription("Now playing music controls");

            LinearLayout nowTop = new LinearLayout(ui.ctx);
            nowTop.setGravity(Gravity.TOP);
            albumBox = new FrameLayout(ui.ctx);
            albumBox.setBackground(roundRect(Color.parseColor("#44000000"), Color.TRANSPARENT, ui.dp(14), 0));
            albumFallbackGlyph = new GlyphView(ui.ctx, GlyphView.MUSIC, Color.parseColor("#D8FFFFFF"));
            albumIv = new RoundedImageView(ui.ctx, ui.dp(14));
            albumIv.setVisibility(View.GONE);
            albumBox.addView(albumFallbackGlyph, new FrameLayout.LayoutParams(ui.dp(34), ui.dp(34), Gravity.CENTER));
            albumBox.addView(albumIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            nowTop.addView(albumBox, new LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)));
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
            musicTitleTv = ui.makeLabel("Nothing playing yet", 18, Color.WHITE, true);
            musicTitleTv.setSingleLine(true);
            musicTitleTv.setEllipsize(TextUtils.TruncateAt.END);
            musicArtistTv = ui.makeLabel("Connect PC to control media", 13, Color.parseColor("#E6FFFFFF"), false);
            musicArtistTv.setSingleLine(true);
            musicArtistTv.setEllipsize(TextUtils.TruncateAt.END);
            nTxt.addView(musicTitleTv);
            nTxt.addView(musicArtistTv);
            LinearLayout.LayoutParams ntLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ntLp.rightMargin = ui.dp(10);
            nowBot.addView(nTxt, ntLp);

            playCircle = new FrameLayout(ui.ctx);
            playCircle.setBackground(UiTokens.controlDrawable(ui.ctx, Color.WHITE, Color.parseColor("#E5E7EB"), Color.TRANSPARENT, 24));
            playGlyph = new GlyphView(ui.ctx, GlyphView.PLAY, Color.parseColor("#A11423"));
            playCircle.addView(playGlyph, new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
            UiTokens.enforceTouchTarget(ui.ctx, playCircle, 48, 48);
            UiTokens.makeFocusable(playCircle);
            playCircle.setContentDescription("Play or pause PC media");
            playCircle.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!ui.sync.isConnected()) {
                        ui.nav.onShowPairDialog();
                    } else {
                        sendMedia("toggle");
                    }
                }
            });
            nowBot.addView(playCircle, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            nowCard.addView(nowBot);
            nowCard.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.nav.onNavigate("music"); }
            });
            botRow.addView(nowCard);
            twoRows.addView(botRow);

            portraitScroll = new ScrollView(ui.ctx);
            portraitScroll.setFillViewport(true);
            portraitScroll.setVerticalScrollBarEnabled(false);
            portraitScroll.addView(twoRows, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(portraitScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            applyResponsiveLayout();
        }

        public void onOrientationChanged() {
            isPortrait = ui.ctx.getResources().getConfiguration().screenHeightDp > ui.ctx.getResources().getConfiguration().screenWidthDp;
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
            appliedMediaEnabled = ui.sync.isHomeMediaEnabled();

            boolean minimal = "minimal".equals(layout);
            boolean modular = "modular".equals(layout);
            boolean photo = "photo".equals(layout);

            int padH = ui.dp(isPortrait ? 18 : 16);
            twoRows.setPadding(padH, ui.dp(12), padH, ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            heroCard.setVisibility(photo ? View.GONE : View.VISIBLE);
            statsCol.setVisibility((minimal || modular || photo) ? View.GONE : View.VISIBLE);
            photoTile.setVisibility(minimal ? View.GONE : View.VISIBLE);
            nowCard.setVisibility((!appliedMediaEnabled && !minimal) ? View.GONE : View.VISIBLE);
            botRow.setVisibility((photoTile.getVisibility() == View.VISIBLE || nowCard.getVisibility() == View.VISIBLE) ? View.VISIBLE : View.GONE);
            topRow.setVisibility(photo ? View.GONE : View.VISIBLE);
            timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, (minimal || modular) ? 54 : 44);

            int ori = isPortrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL;
            topRow.setOrientation(ori);
            botRow.setOrientation(ori);

            if (isPortrait) {
                LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                trLp.bottomMargin = ui.dp(12);
                topRow.setLayoutParams(trLp);

                LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(minimal ? 320 : 210));
                if (statsCol.getVisibility() == View.VISIBLE) heroLp.bottomMargin = ui.dp(10);
                heroCard.setLayoutParams(heroLp);

                statsCol.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(200)));

                LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                botRow.setLayoutParams(brLp);

                LinearLayout.LayoutParams phLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(photo ? 380 : 185));
                if (nowCard.getVisibility() == View.VISIBLE) phLp.bottomMargin = ui.dp(10);
                photoTile.setLayoutParams(phLp);
                nowCard.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(170)));
            } else {
                LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, minimal ? 1.45f : 1f);
                trLp.bottomMargin = ui.dp(12);
                topRow.setLayoutParams(trLp);

                LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (statsCol.getVisibility() == View.VISIBLE) heroLp.rightMargin = ui.dp(12);
                heroCard.setLayoutParams(heroLp);
                statsCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

                LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, minimal ? 0.55f : 1f);
                botRow.setLayoutParams(brLp);

                LinearLayout.LayoutParams phLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (photo && appliedMediaEnabled) ? 2f : 1f);
                if (nowCard.getVisibility() == View.VISIBLE) phLp.rightMargin = ui.dp(12);
                photoTile.setLayoutParams(phLp);
                nowCard.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            }
        }

        private LinearLayout buildStatTile(String title, int bg, int fgVal, int fgLbl, int iconColor, int glyph) {
            LinearLayout tile = new LinearLayout(ui.ctx);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            tile.setBackground(gradientRect(bg, ui.cardGradientEnd(bg), ui.isLightTheme() ? Color.parseColor("#1C1D1D1F") : UiTokens.HAIRLINE_14, ui.dp(20), ui.dp(1)));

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
            TextView val = ui.makeLabel("PC offline", 20, fgVal, true);
            UiTokens.applyTabular(val);
            val.setSingleLine(true);
            val.setEllipsize(TextUtils.TruncateAt.END);
            TextView sub = ui.makeLabel("Connect companion", 12, fgLbl, false);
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

        public void invalidatePersonalPhoto() {
            String selWp = ui.sync.getPrefs().getString("selected_wp", "");
            if (loadedWp.startsWith("/photo/") || loadedWp.startsWith("/wallpaper/")
                || selWp.startsWith("/photo/") || selWp.startsWith("/wallpaper/")) {
                loadedWp = "";
            }
        }

        public void refresh() {
            String desired = ui.sync.getPrefs().getString("home_layout", "desk");
            if (ui.sync.getPrefs().getBoolean("auto_routines", false)) {
                int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                if (hr >= 22 || hr < 5) desired = "minimal";
                else if (hr >= 18) desired = "modular";
            }
            if (!desired.equals(appliedLayout) || ui.sync.isHomeMediaEnabled() != appliedMediaEnabled) {
                applyResponsiveLayout();
            }
            boolean use24 = ui.sync.getPrefs().getBoolean("time_24h", false);
            tmpNow.setTime(System.currentTimeMillis());
            setIfDiff(dayTv, dfFmt.format(tmpNow));
            String hhmm = (use24 ? tf24Fmt : tf12Fmt).format(tmpNow);
            if (use24) {
                setIfDiff(timeTv, hhmm);
            } else {
                String ap = apFmt.format(tmpNow);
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
                    : (phase + " · " + (ui.sync.isConnected() ? ui.sync.getPcHostname() : "PC offline"));
            } else {
                info = ui.sync.weatherAvailable
                    ? (ui.sync.weatherTemp + "° · " + ui.sync.weatherCond + (ui.sync.isConnected() ? "" : " (cached)"))
                    : (ui.sync.isConnected() ? ui.sync.getPcHostname() : "PC offline");
            }
            setIfDiff(bottomInfoTv, info);

            if (!ui.sync.isConnected() || ui.sync.cpu < 0) {
                setIfDiff(cpuValTv, "PC offline");
                setIfDiff(cpuSubTv, "Telemetry paused");
                setIfDiff(ramValTv, "PC offline");
                setIfDiff(ramSubTv, "Connect companion");
                setIfDiff(diskValTv, "PC offline");
                setIfDiff(diskSubTv, "Tap CPU card to pair");
                setIfDiff(netValTv, "PC offline");
                setIfDiff(netSubTv, "LAN disconnected");
            } else {
                setIfDiff(cpuValTv, String.format(Locale.US, "%.0f%%", ui.sync.cpu));
                setIfDiff(cpuSubTv, ui.sync.getPcHostname());
                setIfDiff(ramValTv, ui.sync.ramPct + "%");
                setIfDiff(ramSubTv, String.format(Locale.US, "%.0f/%.0f GB", ui.sync.ramUsedGb, ui.sync.ramTotalGb));
                setIfDiff(diskValTv, ui.sync.diskFreeGb + " GB");
                setIfDiff(diskSubTv, "free " + ui.sync.diskName);
                setIfDiff(netValTv, fmtSpeed(ui.sync.netDownBps));
                setIfDiff(netSubTv, "Up " + fmtSpeed(ui.sync.netUpBps));
            }

            if (!ui.sync.isConnected()) {
                setIfDiff(musicTitleTv, "Media paused offline");
                setIfDiff(musicArtistTv, "Connect PC to control media");
                playGlyph.setGlyph(GlyphView.PLAY, Color.parseColor("#A11423"));
                playCircle.setAlpha(0.55f);
                playCircle.setContentDescription("Connect PC to control media");
            } else {
                playCircle.setAlpha(1f);
                setIfDiff(musicTitleTv, ui.sync.mediaTitle);
                String sub = ui.sync.mediaArtist.length() > 0 ? ui.sync.mediaArtist : (ui.sync.mediaAvailable ? ui.sync.mediaStatus : "No active PC player");
                if (ui.sync.mediaAvailable && ui.sync.mediaDuration > 0) {
                    sub = sub + " · " + fmtSec(ui.sync.getExtrapolatedMediaPos()) + " / " + fmtSec(ui.sync.mediaDuration);
                }
                setIfDiff(musicArtistTv, sub);
                boolean playing = "Playing".equals(ui.sync.mediaStatus);
                playGlyph.setGlyph(playing ? GlyphView.PAUSE : GlyphView.PLAY, Color.parseColor("#A11423"));
                playCircle.setContentDescription(playing ? "Pause PC media" : "Play PC media");
            }

            if (ui.sync.mediaArtId != null && ui.sync.mediaArtId.length() > 0 && !ui.sync.mediaArtId.equals(loadedArtId) && ui.sync.isConnected()) {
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
            } else if (!ui.sync.isConnected() || ui.sync.mediaArtId == null || ui.sync.mediaArtId.length() == 0) {
                loadedArtId = "";
                albumIv.setVisibility(View.GONE);
                albumFallbackGlyph.setVisibility(View.VISIBLE);
            }

            final String wp = ui.sync.getPrefs().getString("selected_wp", "/wallpapers/unsplash-starry-alp.jpg");
            if (!wp.equals(loadedWp)) {
                loadedWp = wp;
                ui.sync.loadBitmapAsync(wp, 640, 400, true, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) {
                        if (bmp != null) homePhotoIv.setBitmap(bmp);
                        else if (wp.startsWith("/photo/") || wp.startsWith("/wallpaper/")) homePhotoIv.setBitmap(null);
                    }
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
        private final TextView photoTimeTv, photoDateTv, syncStatusTv;
        private final UiTokens.StatusBadge provBadge;
        private final LinearLayout toolsRow, libModal, thumbGrid, syncProgressRow, catRow;
        private final HorizontalScrollView toolsScroll;
        private final Button depthToggleBtn, syncAllBtn, cancelSyncBtn;
        private final Handler slideHandler = new Handler(Looper.getMainLooper());
        private final List<String> allUrls = new ArrayList<String>();
        private final List<String> allCats = new ArrayList<String>();
        private final List<String> visibleUrls = new ArrayList<String>();
        private final List<Button> catBtns = new ArrayList<Button>();
        private final String[] CATS = {"all", "nature", "sky", "flowers", "glass", "city", "abstract", "ocean", "minimal", "album"};
        private final SimpleDateFormat photoTf12 = new SimpleDateFormat("h:mm", Locale.US);
        private final SimpleDateFormat photoTf24 = new SimpleDateFormat("HH:mm", Locale.US);
        private final SimpleDateFormat photoDf = new SimpleDateFormat("EEE, MMM d", Locale.US);
        private final Date tmpPhotoDate = new Date();
        private String category = "all";
        private boolean slideshowOn = false;
        private boolean depthEnabled = true;
        private boolean thumbDirty = true;
        private long photoSelectSeq = 0L;
        private int slideIndex = 0;
        private boolean isPortrait = false;
        private String selectedUrl = "";
        private SyncEngine.CancelSignal activeSyncCancel = null;

        private final Runnable slideTick = new Runnable() {
            @Override public void run() {
                if (!slideshowOn || visibleUrls.isEmpty()) return;
                slideIndex = (slideIndex + 1) % visibleUrls.size();
                selectUrlInternal(visibleUrls.get(slideIndex), true);
                slideHandler.postDelayed(this, 20000L);
            }
        };

        public PhotosPanel(final DashboardViews ui) {
            this.ui = ui;
            this.depthEnabled = ui.sync.getPrefs().getBoolean("depth_cutout_enabled", true);

            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = ClockMetrics.isPortrait(w, h);
                    if (p != isPortrait) {
                        isPortrait = p;
                        post(new Runnable() {
                            @Override public void run() { applyResponsiveLayout(); }
                        });
                    }
                }
            };
            root.setBackgroundColor(UiTokens.BASE_INK);

            // Z-order: 1) Background Photo -> 2) Edge Scrims -> 3) Clock + Inline Date -> 4) Depth Cutout
            bgPreview = new ImageView(ui.ctx);
            bgPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            UiTokens.setDecorative(bgPreview);
            root.addView(bgPreview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View topScrim = new View(ui.ctx);
            topScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Color.argb(145, 7, 9, 14), Color.TRANSPARENT}));
            UiTokens.setDecorative(topScrim);
            root.addView(topScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(170), Gravity.TOP));

            View botScrim = new View(ui.ctx);
            botScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Color.TRANSPARENT, Color.argb(165, 7, 9, 14)}));
            UiTokens.setDecorative(botScrim);
            root.addView(botScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(150), Gravity.BOTTOM));

            LinearLayout clockOverlay = new LinearLayout(ui.ctx);
            clockOverlay.setOrientation(LinearLayout.VERTICAL);
            clockOverlay.setGravity(Gravity.CENTER_HORIZONTAL);
            UiTokens.setDecorative(clockOverlay);

            photoTimeTv = new TextView(ui.ctx);
            photoTimeTv.setText("10:09");
            photoTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 92);
            photoTimeTv.setTypeface(UiTokens.typefaceMedium());
            UiTokens.applyTabular(photoTimeTv);
            photoTimeTv.setTextColor(Color.argb(232, 246, 247, 250));
            photoTimeTv.setShadowLayer(12f, 0f, 3f, Color.argb(175, 7, 9, 14));
            photoTimeTv.setGravity(Gravity.CENTER_HORIZONTAL);
            photoTimeTv.setPadding(0, ui.dp(16), 0, 0);
            clockOverlay.addView(photoTimeTv);

            photoDateTv = new TextView(ui.ctx);
            photoDateTv.setText("MON, DEC 22");
            photoDateTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            photoDateTv.setTypeface(UiTokens.typefaceMedium());
            photoDateTv.setTextColor(Color.argb(225, 246, 247, 250));
            photoDateTv.setShadowLayer(8f, 0f, 2f, Color.argb(175, 7, 9, 14));
            photoDateTv.setGravity(Gravity.CENTER_HORIZONTAL);
            photoDateTv.setPadding(0, ui.dp(2), 0, 0);
            clockOverlay.addView(photoDateTv);

            root.addView(clockOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

            fgPreview = new ImageView(ui.ctx);
            fgPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fgPreview.setVisibility(View.GONE);
            UiTokens.setDecorative(fgPreview);
            root.addView(fgPreview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            provBadge = new UiTokens.StatusBadge(ui.ctx);
            FrameLayout.LayoutParams pbLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
            pbLp.topMargin = ui.dp(14);
            pbLp.leftMargin = ui.dp(16);
            root.addView(provBadge, pbLp);

            toolsRow = new LinearLayout(ui.ctx);
            toolsRow.setOrientation(LinearLayout.HORIZONTAL);
            toolsRow.setGravity(Gravity.CENTER);
            Button nextBtn = UiTokens.makeActionButton(ui.ctx, "Next Photo", UiTokens.RAISED_INK, UiTokens.TEXT_PRIMARY, 16, "Advance to next photo");
            Button libBtn = UiTokens.makeActionButton(ui.ctx, "Library", UiTokens.RAISED_INK, UiTokens.CYAN, 16, "Open photo and wallpaper library");
            Button myPhotoBtn = UiTokens.makeActionButton(ui.ctx, "My Depth Photo", UiTokens.RAISED_INK, UiTokens.TEXT_PRIMARY, 16, "Switch to personal depth photo");
            depthToggleBtn = UiTokens.makeActionButton(ui.ctx, depthEnabled ? "Depth: On" : "Depth: Off", UiTokens.GRAPHITE, UiTokens.MINT, 16, "Toggle depth subject cutout overlay");
            Button menuBtn = UiTokens.makeActionButton(ui.ctx, "Menu", UiTokens.RAISED_INK, UiTokens.TEXT_PRIMARY, 16, "Reveal bottom dock");

            nextBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!visibleUrls.isEmpty()) {
                        slideIndex = (slideIndex + 1) % visibleUrls.size();
                        selectUrlInternal(visibleUrls.get(slideIndex), true);
                    }
                }
            });
            libBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean show = libModal.getVisibility() != View.VISIBLE;
                    libModal.setVisibility(show ? View.VISIBLE : View.GONE);
                    if (show && (thumbDirty || thumbGrid.getChildCount() == 0)) {
                        rebuildThumbStrip();
                        thumbDirty = false;
                    }
                }
            });
            myPhotoBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { applyPersonalPhoto(true); } });
            depthToggleBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    depthEnabled = !depthEnabled;
                    ui.sync.getPrefs().edit().putBoolean("depth_cutout_enabled", depthEnabled).apply();
                    depthToggleBtn.setText(depthEnabled ? "Depth: On" : "Depth: Off");
                    if ("/photo/background".equals(selectedUrl)) {
                        fgPreview.setVisibility(depthEnabled ? View.VISIBLE : View.GONE);
                    }
                }
            });
            menuBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onRevealDock(); } });

            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.leftMargin = ui.dp(4);
            bp.rightMargin = ui.dp(4);
            toolsRow.addView(nextBtn, bp);
            toolsRow.addView(libBtn, bp);
            toolsRow.addView(myPhotoBtn, bp);
            toolsRow.addView(depthToggleBtn, bp);
            toolsRow.addView(menuBtn, bp);

            toolsScroll = wrapScrollRow(ui.ctx, toolsRow);
            FrameLayout.LayoutParams trLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            trLp.bottomMargin = ui.dp(74);
            trLp.leftMargin = ui.dp(12);
            trLp.rightMargin = ui.dp(12);
            root.addView(toolsScroll, trLp);

            // Overlay Library Sheet (landscape bottom sheet / portrait full-height sheet)
            libModal = new LinearLayout(ui.ctx);
            libModal.setOrientation(LinearLayout.VERTICAL);
            libModal.setBackground(UiTokens.nocturneCard(ui.ctx, 24));
            libModal.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
            libModal.setVisibility(View.GONE);
            libModal.setClickable(true);

            LinearLayout mHdr = new LinearLayout(ui.ctx);
            mHdr.setGravity(Gravity.CENTER_VERTICAL);
            mHdr.addView(ui.makeLabel("Wallpaper & Album Library", 18, UiTokens.TEXT_PRIMARY, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final Button slBtn = UiTokens.makeActionButton(ui.ctx, "Slideshow: Off", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 14, "Toggle 20 second photo slideshow");
            slBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    slideshowOn = !slideshowOn;
                    slBtn.setText(slideshowOn ? "Slideshow: 20s" : "Slideshow: Off");
                    slideHandler.removeCallbacks(slideTick);
                    if (slideshowOn) slideHandler.postDelayed(slideTick, 20000L);
                }
            });
            Button clsBtn = UiTokens.makeActionButton(ui.ctx, "Done", UiTokens.CYAN, UiTokens.BASE_INK, 14, "Close library");
            clsBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeLibrary(); } });
            mHdr.addView(slBtn, bp);
            mHdr.addView(clsBtn, bp);
            libModal.addView(mHdr);

            // Offline Save/Sync All row with live Progress + Cancel
            syncProgressRow = new LinearLayout(ui.ctx);
            syncProgressRow.setOrientation(LinearLayout.HORIZONTAL);
            syncProgressRow.setGravity(Gravity.CENTER_VERTICAL);
            syncProgressRow.setPadding(0, ui.dp(8), 0, ui.dp(4));

            syncAllBtn = UiTokens.makeActionButton(ui.ctx, "Sync All Offline", UiTokens.GRAPHITE, UiTokens.MINT, 14, "Download all album and cloud wallpapers to tablet storage");
            cancelSyncBtn = UiTokens.makeActionButton(ui.ctx, "Cancel", Color.parseColor("#B91C1C"), Color.WHITE, 14, "Cancel offline sync");
            cancelSyncBtn.setVisibility(View.GONE);
            syncStatusTv = ui.makeLabel("Ready offline (" + ui.cache.getSavedPhotoCount() + " saved)", 12, UiTokens.TEXT_SECONDARY, false);
            syncStatusTv.setSingleLine(true);
            syncStatusTv.setEllipsize(TextUtils.TruncateAt.END);

            syncAllBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { startSyncAll(); }
            });
            cancelSyncBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (activeSyncCancel != null) {
                        activeSyncCancel.cancel();
                        syncStatusTv.setText("Cancelling...");
                    }
                }
            });
            syncProgressRow.addView(syncAllBtn, bp);
            syncProgressRow.addView(cancelSyncBtn, bp);
            syncProgressRow.addView(syncStatusTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            libModal.addView(syncProgressRow);

            HorizontalScrollView catScroll = new HorizontalScrollView(ui.ctx);
            catScroll.setHorizontalScrollBarEnabled(false);
            catRow = new LinearLayout(ui.ctx);
            catRow.setPadding(0, ui.dp(8), 0, ui.dp(8));
            for (final String c : CATS) {
                Button cb = UiTokens.makeActionButton(ui.ctx, c.substring(0, 1).toUpperCase(Locale.US) + c.substring(1), UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 14, "Filter " + c + " wallpapers");
                cb.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        category = c;
                        refreshCategoryButtons();
                        rebuildThumbStrip();
                        thumbDirty = false;
                    }
                });
                catRow.addView(cb, bp);
                catBtns.add(cb);
            }
            catScroll.addView(catRow);
            libModal.addView(catScroll);
            refreshCategoryButtons();

            ScrollView gScroll = new ScrollView(ui.ctx);
            thumbGrid = new LinearLayout(ui.ctx);
            thumbGrid.setOrientation(LinearLayout.VERTICAL);
            gScroll.addView(thumbGrid);
            libModal.addView(gScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            root.addView(libModal, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            String savedWp = ui.sync.getPrefs().getString("selected_wp", "/wallpapers/unsplash-starry-alp.jpg");
            applyResponsiveLayout();
            updateClockText();
            selectUrlInternal(savedWp, false);
        }

        public boolean isTouchInsideControls(float rawX, float rawY) {
            if (toolsScroll == null || toolsScroll.getVisibility() != View.VISIBLE) return false;
            int[] loc = new int[2];
            toolsScroll.getLocationOnScreen(loc);
            return rawX >= loc[0] && rawX <= loc[0] + toolsScroll.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + toolsScroll.getHeight();
        }

        private String friendlyPhotoTitle(String url) {
            if (url == null || url.length() == 0) return "Wallpaper";
            if ("/photo/background".equals(url) || "/wallpaper/background".equals(url)) return "Personal Depth";
            if (url.startsWith("/album/")) return "Personal Album";
            int slash = url.lastIndexOf('/');
            String base = slash >= 0 ? url.substring(slash + 1) : url;
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            if (base.startsWith("unsplash-")) base = base.substring(9);
            else if (base.startsWith("preset-")) base = base.substring(7);
            String[] parts = base.replace('-', ' ').replace('_', ' ').trim().split("\\s+");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length && i < 3; i++) {
                String p = parts[i];
                if (p.length() == 0) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(Character.toUpperCase(p.charAt(0))).append(p.length() > 1 ? p.substring(1) : "");
            }
            return sb.length() > 0 ? sb.toString() : "Wallpaper";
        }

        private void startSyncAll() {
            if (activeSyncCancel != null) return;
            activeSyncCancel = new SyncEngine.CancelSignal();
            syncAllBtn.setEnabled(false);
            cancelSyncBtn.setVisibility(View.VISIBLE);
            syncStatusTv.setText("Preparing offline sync...");
            ui.sync.syncAllPhotosToTablet(activeSyncCancel, new SyncEngine.SyncProgressCallback() {
                @Override public void onProgress(int done, int total, String currentItem) {
                    syncStatusTv.setText("Syncing " + (done + 1) + "/" + Math.max(1, total) + " · " + ui.cache.getAssetProvenance(currentItem));
                }
                @Override public void onFinished(boolean cancelled, String summary) {
                    activeSyncCancel = null;
                    syncAllBtn.setEnabled(true);
                    cancelSyncBtn.setVisibility(View.GONE);
                    syncStatusTv.setText(summary);
                    thumbDirty = true;
                    if (isLibraryOpen()) {
                        rebuildThumbStrip();
                        thumbDirty = false;
                    }
                }
            });
        }

        private void refreshCategoryButtons() {
            for (int i = 0; i < catBtns.size(); i++) {
                boolean sel = CATS[i].equals(category);
                Button b = catBtns.get(i);
                b.setBackground(UiTokens.controlDrawable(ui.ctx, sel ? UiTokens.CYAN : UiTokens.GRAPHITE, UiTokens.GRAPHITE, sel ? UiTokens.HAIRLINE_16 : UiTokens.HAIRLINE_10, 14));
                b.setTextColor(sel ? UiTokens.BASE_INK : UiTokens.TEXT_PRIMARY);
            }
        }

        public boolean isLibraryOpen() {
            return libModal != null && libModal.getVisibility() == View.VISIBLE;
        }

        public void closeLibrary() {
            if (libModal != null) {
                libModal.setVisibility(View.GONE);
                thumbGrid.removeAllViews();
                thumbDirty = true;
            }
        }

        public void reloadIfShowingPersonal() {
            thumbDirty = true;
            if ("/photo/background".equals(selectedUrl) || "/wallpaper/background".equals(selectedUrl)) {
                applyPersonalPhoto(true);
            }
            if (isLibraryOpen()) {
                rebuildThumbStrip();
                thumbDirty = false;
            }
        }

        public void onOrientationChanged() {
            isPortrait = ui.ctx.getResources().getConfiguration().screenHeightDp > ui.ctx.getResources().getConfiguration().screenWidthDp;
            applyResponsiveLayout();
            thumbDirty = true;
            if (isLibraryOpen()) {
                rebuildThumbStrip();
                thumbDirty = false;
            }
            if (selectedUrl.length() > 0) selectUrlInternal(selectedUrl, true);
        }

        private void applyResponsiveLayout() {
            photoTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isPortrait ? 68 : 92);
            photoTimeTv.setPadding(0, ui.dp(isPortrait ? 58 : 16), 0, 0);
            FrameLayout.LayoutParams mlLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            if (isPortrait) {
                mlLp.setMargins(ui.dp(12), ui.dp(14), ui.dp(12), ui.dp(14));
            } else {
                mlLp.setMargins(ui.dp(24), ui.dp(40), ui.dp(24), ui.dp(76));
            }
            libModal.setLayoutParams(mlLp);
        }

        public void setControlsVisible(boolean v) {
            toolsScroll.setVisibility(v ? View.VISIBLE : View.GONE);
        }

        public void updateClockText() {
            boolean use24 = ui.sync.getPrefs().getBoolean("time_24h", false);
            tmpPhotoDate.setTime(System.currentTimeMillis());
            setIfDiff(photoTimeTv, (use24 ? photoTf24 : photoTf12).format(tmpPhotoDate));
            String dateStr = photoDf.format(tmpPhotoDate).toUpperCase(Locale.US);
            if (ui.sync.weatherAvailable) {
                dateStr = dateStr + "  ·  " + ui.sync.weatherTemp + "° " + ui.sync.weatherCond.toUpperCase(Locale.US);
            }
            setIfDiff(photoDateTv, dateStr);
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
                    rebuildVisibleUrlsOnly();
                    thumbDirty = true;
                    if (isLibraryOpen()) {
                        rebuildThumbStrip();
                        thumbDirty = false;
                    }
                }
            });
        }

        private void rebuildVisibleUrlsOnly() {
            visibleUrls.clear();
            for (int i = 0; i < allUrls.size(); i++) {
                String u = allUrls.get(i);
                String cat = i < allCats.size() ? allCats.get(i) : "";
                if ("all".equals(category)) visibleUrls.add(u);
                else if ("album".equals(category) && (u.startsWith("/album/") || u.startsWith("/photo/") || "album".equals(cat))) visibleUrls.add(u);
                else if (cat.contains(category) || u.toLowerCase(Locale.US).contains(category)) visibleUrls.add(u);
            }
            if (!"album".equals(category) && visibleUrls.isEmpty()) {
                visibleUrls.addAll(allUrls);
            }
        }

        private void rebuildThumbStrip() {
            rebuildVisibleUrlsOnly();
            thumbGrid.removeAllViews();
            if ("album".equals(category) && visibleUrls.isEmpty()) {
                UiTokens.StateCard emptyAlbum = new UiTokens.StateCard(
                    ui.ctx,
                    "No Personal Album Photos Cached",
                    ui.sync.isConnected()
                        ? "Upload personal photos in PhoneBox on your Windows PC to mirror them to your tablet."
                        : "Connect to your Windows PC to sync your personal album for offline ambient display.",
                    ui.sync.isConnected() ? "Sync All Offline" : "Connect PC",
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (ui.sync.isConnected()) startSyncAll();
                            else ui.nav.onShowPairDialog();
                        }
                    }
                );
                thumbGrid.addView(emptyAlbum);
                return;
            }
            if (visibleUrls.isEmpty()) visibleUrls.addAll(allUrls);

            int cols = ClockMetrics.photosLibraryColumns(isPortrait ? 600 : 1024, isPortrait ? 1024 : 600);
            LinearLayout row = null;
            for (int i = 0; i < visibleUrls.size(); i++) {
                int col = i % cols;
                if (col == 0) {
                    row = new LinearLayout(ui.ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(isPortrait ? 140 : 112));
                    rlp.bottomMargin = ui.dp(8);
                    thumbGrid.addView(row, rlp);
                }
                final String url = visibleUrls.get(i);
                FrameLayout cell = new FrameLayout(ui.ctx);
                cell.setBackground(UiTokens.surface(UiTokens.BASE_INK, UiTokens.RAISED_INK, url.equals(selectedUrl) ? UiTokens.CYAN : UiTokens.HAIRLINE_14, ui.dp(14), ui.dp(url.equals(selectedUrl) ? 2 : 1)));
                UiTokens.makeFocusable(cell);
                String prov = ui.cache.getAssetProvenance(url);
                boolean cached = ui.cache.hasCachedAsset(url);
                cell.setContentDescription(friendlyPhotoTitle(url) + ", " + prov + (cached ? ", stored on tablet" : ", streaming from PC"));

                final RoundedImageView iv = new RoundedImageView(ui.ctx, ui.dp(12));
                cell.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                TextView badge = ui.makeLabel(friendlyPhotoTitle(url) + " · " + (cached ? "Ready" : prov), 12, UiTokens.TEXT_PRIMARY, true);
                badge.setSingleLine(true);
                badge.setEllipsize(TextUtils.TruncateAt.END);
                badge.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
                badge.setBackground(UiTokens.surface(Color.parseColor("#C207090E"), Color.parseColor("#C211151D"), UiTokens.HAIRLINE_10, ui.dp(999), ui.dp(1)));
                FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.LEFT);
                bLp.leftMargin = ui.dp(8);
                bLp.rightMargin = ui.dp(8);
                bLp.bottomMargin = ui.dp(8);
                cell.addView(badge, bLp);

                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (col < cols - 1) ilp.rightMargin = ui.dp(8);
                row.addView(cell, ilp);

                cell.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        selectUrlInternal(url, true);
                        closeLibrary();
                    }
                });
                Bitmap memHit = ui.cache.getMemoryBitmap(url + "@200x124:565");
                if (memHit != null) {
                    iv.setBitmap(memHit);
                } else {
                    ui.sync.loadBitmapAsync(url, 200, 124, true, new SyncEngine.DataCallback<Bitmap>() {
                        @Override public void onResult(Bitmap bmp) { if (bmp != null) iv.setBitmap(bmp); }
                    });
                }
            }
            // Pad incomplete final row for balanced columns
            if (row != null && visibleUrls.size() % cols != 0) {
                int rem = cols - (visibleUrls.size() % cols);
                for (int r = 0; r < rem; r++) {
                    row.addView(new View(ui.ctx), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                }
            }
        }

        private void applyPersonalPhoto(boolean notifyClock) {
            final long seq = ++photoSelectSeq;
            selectedUrl = "/photo/background";
            fgPreview.setVisibility(depthEnabled ? View.VISIBLE : View.GONE);
            provBadge.setSyncState("Personal Depth · " + (ui.cache.hasCachedAsset("/photo/background") ? "Offline Ready" : "Syncing"), UiTokens.MINT, "\u25CF");
            int[] t = ClockMetrics.viewportBitmapTarget(root.getWidth(), root.getHeight(), isPortrait);
            ui.sync.loadBitmapAsync("/photo/background", t[0], t[1], true, new SyncEngine.DataCallback<Bitmap>() {
                @Override public void onResult(Bitmap bmp) {
                    if (seq != photoSelectSeq) return;
                    if (bmp != null) {
                        setBgBitmapSmooth(bmp);
                    } else {
                        bgPreview.setImageBitmap(null);
                        Toast.makeText(ui.ctx, ui.sync.isConnected() ? "Upload a personal depth photo on PC first" : "No cached personal photo offline", Toast.LENGTH_SHORT).show();
                    }
                }
            });
            ui.sync.loadBitmapAsync("/photo/foreground", t[0], t[1], false, new SyncEngine.DataCallback<Bitmap>() {
                @Override public void onResult(Bitmap bmp) {
                    if (seq != photoSelectSeq) return;
                    if (bmp != null && depthEnabled) {
                        fgPreview.setImageBitmap(bmp);
                        fgPreview.setVisibility(View.VISIBLE);
                    } else {
                        fgPreview.setImageBitmap(null);
                        fgPreview.setVisibility(View.GONE);
                    }
                }
            });
            ui.sync.getPrefs().edit().putString("selected_wp", "/photo/background").apply();
            if (notifyClock) ui.nav.onWallpaperSelected("/photo/background", "/photo/foreground");
        }

        private void setBgBitmapSmooth(Bitmap bmp) {
            bgPreview.animate().cancel();
            bgPreview.setImageBitmap(bmp);
            if (!ui.sync.isEffectiveEco() && !ui.sync.isReducedMotion()) {
                bgPreview.setAlpha(0.68f);
                bgPreview.animate().alpha(1f).setDuration(190L).start();
            } else {
                bgPreview.setAlpha(1f);
            }
        }

        private void selectUrl(final String url) {
            selectUrlInternal(url, true);
        }

        private void selectUrlInternal(final String url, boolean notifyClock) {
            if ("/photo/background".equals(url)) {
                applyPersonalPhoto(notifyClock);
                return;
            }
            final long seq = ++photoSelectSeq;
            selectedUrl = url;
            fgPreview.setVisibility(View.GONE);
            ui.sync.getPrefs().edit().putString("selected_wp", url).apply();
            String prov = ui.cache.getAssetProvenance(url);
            boolean ready = ui.cache.hasCachedAsset(url);
            provBadge.setSyncState(friendlyPhotoTitle(url) + " · " + (ready ? "Offline" : prov), "Included".equals(prov) ? UiTokens.CYAN : UiTokens.GOLD, "\u25CF");
            int[] t = ClockMetrics.viewportBitmapTarget(root.getWidth(), root.getHeight(), isPortrait);
            ui.sync.loadBitmapAsync(url, t[0], t[1], true, new SyncEngine.DataCallback<Bitmap>() {
                @Override public void onResult(Bitmap bmp) {
                    if (seq == photoSelectSeq && bmp != null) {
                        setBgBitmapSmooth(bmp);
                    }
                }
            });
            if (notifyClock) ui.nav.onWallpaperSelected(url, null);
        }

        public void stopSlideshow() {
            slideshowOn = false;
            slideHandler.removeCallbacks(slideTick);
            if (activeSyncCancel != null) activeSyncCancel.cancel();
        }
    }

    // =========================================================================
    // 2B. KINETIC LYRICS POSTER STAGE VIEW (Condensed Motion-Trail Mode)
    // =========================================================================
    private static final class KineticLyricsView extends View {
        private static final int MAX_ROWS = 4;
        private static final int MAX_WORDS_PER_ROW = 8;

        private final SyncEngine sync;
        private final float density;
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint spotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Handler tick = new Handler(Looper.getMainLooper());

        private boolean activeScreen = false;
        private boolean playing = false;
        private boolean syncedMode = true;
        private int accentColor = Color.parseColor("#D8252F");
        private int secondaryColor = Color.parseColor("#7A161D");
        private Shader spotlightShader;
        private int spotW = 0, spotH = 0, spotCol = 0;

        private float fontScale = 1.0f;
        private String currentRaw = "";
        private String nextRaw = "";
        private double lineStartSec = 0.0;
        private double lineDurSec = 2.6;
        private JSONArray wordsJson = null;
        private float activeWordCursor = 0f;

        // Pre-laid-out current rows (zero alloc in onDraw)
        private int curRowCount = 0;
        private float curTextSize = 64f;
        private final String[][] curRowWords = new String[MAX_ROWS][MAX_WORDS_PER_ROW];
        private final float[][] curRowWordW = new float[MAX_ROWS][MAX_WORDS_PER_ROW];
        private final float[] curRowTotalW = new float[MAX_ROWS];
        private final int[] curRowWordCounts = new int[MAX_ROWS];
        private final String[] curRowFull = new String[MAX_ROWS];
        private int curTotalWords = 0;

        // Outgoing previous phrase rows for downward fade transition
        private int prevRowCount = 0;
        private float prevTextSize = 64f;
        private final String[] prevRowFull = new String[MAX_ROWS];
        private long transitionStartMs = 0L;
        private static final long TRANSITION_MS = 280L;

        private final Runnable frameLoop = new Runnable() {
            @Override public void run() {
                if (!activeScreen || getVisibility() != View.VISIBLE) return;
                boolean animatingTransition = (android.os.SystemClock.uptimeMillis() - transitionStartMs) < TRANSITION_MS;
                boolean staticEco = sync.isEffectiveEco() || sync.isReducedMotion();
                if (!staticEco && (animatingTransition || (playing && syncedMode && curTotalWords > 0))) {
                    updateInterpolatedCursor();
                    invalidate();
                    tick.postDelayed(this, 34L);
                }
            }
        };

        public KineticLyricsView(Context ctx, SyncEngine sync) {
            super(ctx);
            this.sync = sync;
            this.density = ctx.getResources().getDisplayMetrics().density;
            Typeface condensedBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
            textPaint.setTypeface(condensedBold);
            textPaint.setTextScaleX(0.68f);
            textPaint.setTextAlign(Paint.Align.LEFT);

            glowPaint.setTypeface(condensedBold);
            glowPaint.setTextScaleX(0.68f);
            glowPaint.setTextAlign(Paint.Align.LEFT);

            nextPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
            nextPaint.setTextAlign(Paint.Align.CENTER);
            nextPaint.setTextSize(13f * ctx.getResources().getDisplayMetrics().scaledDensity);
            setContentDescription("Kinetic lyrics poster stage");
        }

        public void setActive(boolean on) {
            this.activeScreen = on;
            tick.removeCallbacks(frameLoop);
            if (on && getVisibility() == View.VISIBLE) {
                invalidate();
                scheduleLoop();
            }
        }

        public void setPlaying(boolean isPlaying) {
            if (this.playing != isPlaying) {
                this.playing = isPlaying;
                if (isPlaying) scheduleLoop();
            }
        }

        public void setFontScale(float scale) {
            if (Math.abs(this.fontScale - scale) > 0.01f) {
                this.fontScale = scale;
                relayoutCurrent();
                invalidate();
            }
        }

        public void setPalette(int primary, int secondary) {
            if (this.accentColor == primary && this.secondaryColor == secondary) return;
            this.accentColor = primary;
            this.secondaryColor = secondary;
            spotW = 0; // force spotlight shader rebuild on next draw
            invalidate();
        }

        public void setPhrase(String phrase, String nextPhrase, JSONArray words, boolean synced, double startSec, double endSec) {
            String clean = phrase == null ? "" : phrase.trim();
            String cleanNext = nextPhrase == null ? "" : nextPhrase.trim();
            boolean changedPhrase = !clean.equals(currentRaw);
            this.nextRaw = cleanNext;
            this.wordsJson = words;
            this.syncedMode = synced;
            this.lineStartSec = startSec;
            this.lineDurSec = Math.max(0.85, endSec > startSec ? (endSec - startSec) : 2.6);

            if (changedPhrase) {
                prevRowCount = curRowCount;
                prevTextSize = curTextSize;
                for (int i = 0; i < prevRowCount && i < MAX_ROWS; i++) {
                    prevRowFull[i] = curRowFull[i];
                }
                currentRaw = clean;
                relayoutCurrent();
                transitionStartMs = android.os.SystemClock.uptimeMillis();
            }
            updateInterpolatedCursor();
            invalidate();
            scheduleLoop();
        }

        private void scheduleLoop() {
            tick.removeCallbacks(frameLoop);
            if (!activeScreen || getVisibility() != View.VISIBLE) return;
            boolean staticEco = sync.isEffectiveEco() || sync.isReducedMotion();
            boolean anim = (android.os.SystemClock.uptimeMillis() - transitionStartMs) < TRANSITION_MS;
            if (!staticEco && (anim || (playing && syncedMode && curTotalWords > 0))) {
                tick.postDelayed(frameLoop, 34L);
            }
        }

        private void updateInterpolatedCursor() {
            if (curTotalWords <= 0) {
                activeWordCursor = 0f;
                return;
            }
            if (!syncedMode || sync.isEffectiveEco()) {
                activeWordCursor = curTotalWords;
                return;
            }
            double off = playing ? sync.getLyricOffset() : 0.0;
            double syncPos = sync.getExtrapolatedMediaPos() + off;
            if (wordsJson != null && wordsJson.length() > 0) {
                int wc = Math.min(curTotalWords, wordsJson.length());
                int activeW = 0;
                double wStart = lineStartSec;
                double wEnd = lineStartSec + Math.max(0.35, lineDurSec / Math.max(1, wc));
                for (int i = 0; i < wc; i++) {
                    JSONObject wo = wordsJson.optJSONObject(i);
                    double wt = wo != null ? wo.optDouble("time", lineStartSec) : lineStartSec;
                    if (wt <= syncPos) {
                        activeW = i;
                        wStart = wt;
                        JSONObject nextWo = (i + 1 < wc) ? wordsJson.optJSONObject(i + 1) : null;
                        wEnd = nextWo != null ? nextWo.optDouble("time", wt + 0.45) : (lineStartSec + lineDurSec);
                    } else {
                        break;
                    }
                }
                double wSpan = Math.max(0.18, wEnd - wStart);
                float sub = (float) Math.max(0.0, Math.min(1.0, (syncPos - wStart) / wSpan));
                activeWordCursor = activeW + sub;
            } else {
                double elapsed = Math.max(0.0, syncPos - lineStartSec);
                double span = Math.max(0.75, lineDurSec * 0.90);
                float frac = (float) Math.max(0.08, Math.min(1.0, elapsed / span));
                activeWordCursor = frac * curTotalWords;
            }
        }

        private void relayoutCurrent() {
            curRowCount = 0;
            curTotalWords = 0;
            for (int r = 0; r < MAX_ROWS; r++) {
                curRowWordCounts[r] = 0;
                curRowTotalW[r] = 0f;
                curRowFull[r] = "";
            }
            if (currentRaw.length() == 0) return;
            String upper = currentRaw.toUpperCase(Locale.US);
            String[] tokens = upper.split("\\s+");
            if (tokens.length == 0) return;

            int w = getWidth(), h = getHeight();
            if (w <= 0) w = Math.round(520 * density);
            if (h <= 0) h = Math.round(360 * density);

            float maxW = w * 0.86f;
            float maxH = h * 0.68f;
            float size = Math.min(w * 0.165f, h * 0.24f) * fontScale;
            size = Math.max(28f * density, Math.min(92f * density, size));

            // Balance tokens into 1..MAX_ROWS punchy poster lines
            for (int attempt = 0; attempt < 10; attempt++) {
                for (int r = 0; r < MAX_ROWS; r++) {
                    curRowWordCounts[r] = 0;
                    curRowTotalW[r] = 0f;
                }
                textPaint.setTextSize(size);
                float lineHeight = size * 1.06f;
                float spaceW = textPaint.measureText(" ");
                int row = 0;
                int wordInRow = 0;
                float curW = 0f;
                boolean overflowed = false;
                // Dynamic soft width target favors iconic 2-word stacked poster phrases, widening if needed
                float rowBudget = (tokens.length <= 2 || attempt >= 3)
                    ? maxW
                    : Math.min(maxW, Math.max(w * 0.56f, textPaint.measureText(upper) * 0.54f));
                for (int i = 0; i < tokens.length; i++) {
                    String tok = tokens[i];
                    if (tok.length() == 0) continue;
                    float tw = textPaint.measureText(tok);
                    if (tw > maxW) {
                        overflowed = true;
                        break;
                    }
                    boolean startNew = (wordInRow > 0) && (curW + spaceW + tw > rowBudget || wordInRow >= MAX_WORDS_PER_ROW);
                    if (startNew) {
                        row++;
                        wordInRow = 0;
                        curW = 0f;
                        if (row >= MAX_ROWS) {
                            overflowed = true;
                            break;
                        }
                    }
                    curRowWords[row][wordInRow] = tok;
                    curRowWordW[row][wordInRow] = tw;
                    curW = (wordInRow == 0) ? tw : (curW + spaceW + tw);
                    curRowTotalW[row] = curW;
                    wordInRow++;
                    curRowWordCounts[row] = wordInRow;
                }
                int rowsUsed = row + 1;
                if (!overflowed && rowsUsed * lineHeight <= maxH) {
                    curRowCount = rowsUsed;
                    curTextSize = size;
                    break;
                }
                size *= 0.84f;
                if (attempt == 9) {
                    curRowCount = Math.min(MAX_ROWS, Math.max(1, rowsUsed));
                    curTextSize = size;
                }
            }

            int totalW = 0;
            for (int r = 0; r < curRowCount; r++) {
                StringBuilder sb = new StringBuilder();
                for (int wi = 0; wi < curRowWordCounts[r]; wi++) {
                    if (wi > 0) sb.append(' ');
                    sb.append(curRowWords[r][wi]);
                    totalW++;
                }
                curRowFull[r] = sb.toString();
            }
            curTotalWords = totalW;
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            spotW = 0;
            relayoutCurrent();
        }

        @Override
        protected void onDetachedFromWindow() {
            tick.removeCallbacks(frameLoop);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            int glowRgb = brightenColor(accentColor, 0.25f);
            if (spotW != w || spotH != h || spotCol != glowRgb || spotlightShader == null) {
                spotW = w; spotH = h; spotCol = glowRgb;
                float sr = Math.max(w, h) * 0.52f;
                int r = Color.red(glowRgb), g = Color.green(glowRgb), b = Color.blue(glowRgb);
                spotlightShader = new RadialGradient(
                    w * 0.5f, h * 0.46f, sr,
                    new int[]{Color.argb(122, r, g, b), Color.argb(46, r, g, b), Color.TRANSPARENT},
                    new float[]{0f, 0.48f, 1f},
                    Shader.TileMode.CLAMP
                );
            }
            spotPaint.setShader(spotlightShader);
            c.drawRect(0f, 0f, w, h, spotPaint);

            long now = android.os.SystemClock.uptimeMillis();
            boolean staticEco = sync.isEffectiveEco() || sync.isReducedMotion();
            float rawP = staticEco ? 1f : Math.min(1f, Math.max(0f, (now - transitionStartMs) / (float) TRANSITION_MS));
            float easeOut = 1f - (1f - rawP) * (1f - rawP) * (1f - rawP);

            // 1. Outgoing phrase sliding softly downward like kinetic film ghost
            if (rawP < 0.99f && prevRowCount > 0) {
                float outAlpha = (1f - easeOut) * 0.52f;
                float lineH = prevTextSize * 1.04f;
                float blockH = prevRowCount * lineH;
                float topY = (h * 0.46f) - (blockH * 0.5f) + dpPx(44f * easeOut);
                textPaint.setTextSize(prevTextSize);
                textPaint.setTextAlign(Paint.Align.CENTER);
                int r = Color.red(glowRgb), g = Color.green(glowRgb), b = Color.blue(glowRgb);
                textPaint.setColor(Color.argb(Math.round(255f * outAlpha), Math.min(255, r + 90), Math.min(255, g + 70), Math.min(255, b + 70)));
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                float baselineShift = -(fm.ascent + fm.descent) * 0.5f;
                for (int ri = 0; ri < prevRowCount; ri++) {
                    String lineStr = prevRowFull[ri];
                    if (lineStr == null || lineStr.length() == 0) continue;
                    float cy = topY + (ri + 0.5f) * lineH + baselineShift;
                    c.drawText(lineStr, w * 0.5f, cy, textPaint);
                }
                textPaint.setTextAlign(Paint.Align.LEFT);
            }

            // 2. Active incoming/focused phrase with glowing word-by-word highlight
            if (curRowCount > 0) {
                textPaint.setTextSize(curTextSize);
                glowPaint.setTextSize(curTextSize);
                float spaceW = textPaint.measureText(" ");
                float lineH = curTextSize * 1.06f;
                float blockH = curRowCount * lineH;
                float inScale = staticEco ? 1f : (0.90f + 0.10f * easeOut);
                float slideY = staticEco ? 0f : dpPx(18f * (1f - easeOut));
                float centerY = h * 0.46f + slideY;
                float topY = centerY - blockH * 0.5f;
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                float baselineShift = -(fm.ascent + fm.descent) * 0.5f;

                int gr = Color.red(glowRgb), gg = Color.green(glowRgb), gb = Color.blue(glowRgb);
                int wordOrdinal = 0;

                c.save();
                c.scale(inScale, inScale, w * 0.5f, centerY);
                for (int ri = 0; ri < curRowCount; ri++) {
                    int wc = curRowWordCounts[ri];
                    if (wc <= 0) continue;
                    float x = (w - curRowTotalW[ri]) * 0.5f;
                    float baseY = topY + (ri + 0.5f) * lineH + baselineShift;
                    for (int wi = 0; wi < wc; wi++) {
                        String tok = curRowWords[ri][wi];
                        float tw = curRowWordW[ri][wi];
                        float delta = activeWordCursor - wordOrdinal;
                        boolean reached = delta >= -0.02f;
                        boolean isCurrent = delta >= -0.02f && delta <= 1.15f;

                        if (reached) {
                            float glowBoost = isCurrent ? (0.85f + 0.15f * (float) Math.sin(delta * Math.PI)) : 0.48f;
                            int haloA = Math.round(easeOut * (isCurrent ? 92f : 42f) * glowBoost);
                            glowPaint.setColor(Color.argb(haloA, Math.min(255, gr + 60), Math.min(255, gg + 40), Math.min(255, gb + 40)));
                            c.drawText(tok, x - dpPx(1.5f), baseY + dpPx(1.2f), glowPaint);
                            c.drawText(tok, x + dpPx(1.5f), baseY - dpPx(1.0f), glowPaint);
                            textPaint.setColor(Color.argb(Math.round(easeOut * (isCurrent ? 255f : 236f)), 255, 248, 240));
                        } else {
                            int dimA = Math.round(easeOut * 108f);
                            textPaint.setColor(Color.argb(dimA, Math.min(255, gr + 125), Math.min(255, gg + 110), Math.min(255, gb + 110)));
                        }
                        c.drawText(tok, x, baseY, textPaint);
                        x += tw + spaceW;
                        wordOrdinal++;
                    }
                }
                c.restore();
            }

            // 3. Subtle muted preview of upcoming line near bottom edge
            if (nextRaw.length() > 0) {
                nextPaint.setColor(Color.argb(88, 255, 245, 240));
                String preview = nextRaw;
                float maxPrevW = w * 0.80f;
                if (nextPaint.measureText(preview) > maxPrevW && preview.length() > 12) {
                    int cap = Math.max(8, (int) (preview.length() * (maxPrevW / Math.max(1f, nextPaint.measureText(preview)))) - 2);
                    preview = preview.substring(0, Math.min(preview.length(), cap)).trim() + "\u2026";
                }
                c.drawText(preview, w * 0.5f, h - dpPx(26f), nextPaint);
            }
        }

        private float dpPx(float dp) {
            return dp * density;
        }

        private static int brightenColor(int col, float amt) {
            int r = Math.min(255, Math.round(Color.red(col) + (255 - Color.red(col)) * amt));
            int g = Math.min(255, Math.round(Color.green(col) + (255 - Color.green(col)) * amt));
            int b = Math.min(255, Math.round(Color.blue(col) + (255 - Color.blue(col)) * amt));
            return Color.rgb(r, g, b);
        }
    }

    // =========================================================================
    // 3. APPLE MUSIC FULL-SCREEN LYRICS PANEL
    // =========================================================================
    public static final class MusicPanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final LinearLayout split, leftCol, rightCol, lyrToolsSheet, fullHead, plainKineticBar;
        private final EqualizerView eqView;
        private final RoundedImageView artIv;
        private final GlyphView artFallback, playGlyph, expandGlyph, shuffleGlyph, repeatGlyph;
        private final FrameLayout artWrap, artBox, shuffleBtn, prevBtn, playBtnWrap, nextBtn, repeatBtn, lyrToolsTrigger, lyricStageWrap;
        private final TextView titleTv, artistTv, posTv, remTv, offsetTv, fullMetaTv, liveBtnTv, volReadoutTv, modeToggleTv, fontSizeTv, sourceBadgeTv;
        private final TextView styleTopBtn, styleSheetBtn, plainStepInfoTv;
        private final UiTokens.StatusBadge musicStateBadge;
        private final UiTokens.LoadingShimmer lyricShimmer;
        private final AppleSeekView seekBar;
        private final ScrollView lyricScroll;
        private final LinearLayout lyricContainer;
        private final KineticLyricsView kineticView;
        private final Handler tickHandler = new Handler(Looper.getMainLooper());

        private String loadedTrackKey = "";
        private String loadedArtId = "";
        private long lyricsFetchSeq = 0L;
        private boolean lyricsSyncedAvail = false;
        private boolean lyricsFromCache = false;
        private boolean lyricsProviderErr = false;
        private boolean plainOverride = false;
        private boolean kineticLyricsMode = false;
        private int plainFocusIdx = 0;
        private int lyricAccentColor = Color.parseColor("#D8252F");
        private int lyricSecondaryColor = Color.parseColor("#7A161D");
        private int lyricScaleStep = 1; // 0=22sp, 1=26sp, 2=28sp
        private boolean isPortrait = false;
        private JSONArray syncedJsonCache = null;
        private String plainLyricsRaw = "";
        private final List<Double> lineTimes = new ArrayList<Double>();
        private final List<JSONArray> lineWords = new ArrayList<JSONArray>();
        private final List<String> lineTexts = new ArrayList<String>();
        private final List<TextView> lineViews = new ArrayList<TextView>();
        private int activeIdx = -1;
        private int lastActiveWordIdx = -1;
        private boolean userScrolledAway = false;
        private boolean fullLyricsMode = false;
        private boolean activeScreen = false;
        private final AmbientGlowView resBg;
        private AmbientGlowView artHalo;

        private final Runnable progressTick = new Runnable() {
            @Override public void run() {
                if (!activeScreen) return;
                updatePlaybackUi();
                if ("Playing".equals(ui.sync.mediaStatus) && ui.sync.isConnected() && !ui.sync.isEffectiveEco()) {
                    tickHandler.postDelayed(this, 240L);
                } else if ("Playing".equals(ui.sync.mediaStatus) && ui.sync.isConnected()) {
                    tickHandler.postDelayed(this, 1000L);
                }
            }
        };

        public MusicPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = ClockMetrics.isPortrait(w, h);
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
            split.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14));

            // LEFT COLUMN (~42% landscape / top card portrait)
            leftCol = new LinearLayout(ui.ctx);
            leftCol.setOrientation(LinearLayout.VERTICAL);
            leftCol.setGravity(Gravity.CENTER);
            leftCol.setPadding(ui.dp(8), ui.dp(6), ui.dp(16), ui.dp(6));

            musicStateBadge = new UiTokens.StatusBadge(ui.ctx);
            LinearLayout.LayoutParams sbTop = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sbTop.bottomMargin = ui.dp(8);
            leftCol.addView(musicStateBadge, sbTop);

            artWrap = new FrameLayout(ui.ctx);
            artHalo = new AmbientGlowView(ui.ctx, ui.sync, false);
            artHalo.setAccentColor(UiTokens.MINT);
            artWrap.addView(artHalo, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            artBox = new FrameLayout(ui.ctx);
            artBox.setBackground(roundRect(Color.parseColor("#24FFFFFF"), UiTokens.HAIRLINE_16, ui.dp(18), ui.dp(1)));
            artFallback = new GlyphView(ui.ctx, GlyphView.MUSIC, UiTokens.TEXT_SECONDARY);
            artIv = new RoundedImageView(ui.ctx, ui.dp(18));
            artIv.setVisibility(View.GONE);
            artBox.addView(artFallback, new FrameLayout.LayoutParams(ui.dp(56), ui.dp(56), Gravity.CENTER));
            artBox.addView(artIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            artWrap.addView(artBox, new FrameLayout.LayoutParams(ui.dp(188), ui.dp(188), Gravity.CENTER));
            leftCol.addView(artWrap, new LinearLayout.LayoutParams(ui.dp(212), ui.dp(212)));

            sourceBadgeTv = ui.makeLabel("Windows Audio", 12, UiTokens.TEXT_SECONDARY, true);
            sourceBadgeTv.setPadding(ui.dp(10), ui.dp(2), ui.dp(10), ui.dp(2));
            sourceBadgeTv.setBackground(UiTokens.surface(UiTokens.GRAPHITE, UiTokens.RAISED_INK, UiTokens.HAIRLINE_10, ui.dp(999), ui.dp(1)));
            LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            srcLp.topMargin = ui.dp(8);
            leftCol.addView(sourceBadgeTv, srcLp);

            titleTv = ui.makeLabel("PC offline", 20, UiTokens.TEXT_PRIMARY, true);
            titleTv.setGravity(Gravity.CENTER);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleTv.setPadding(0, ui.dp(8), 0, ui.dp(2));
            leftCol.addView(titleTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            artistTv = ui.makeLabel("Connect PC to control media", 14, UiTokens.TEXT_SECONDARY, false);
            artistTv.setGravity(Gravity.CENTER);
            artistTv.setSingleLine(true);
            artistTv.setEllipsize(TextUtils.TruncateAt.END);
            leftCol.addView(artistTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            seekBar = new AppleSeekView(ui.ctx);
            seekBar.setContentDescription("Playback timeline scrubber");
            seekBar.setSeekListener(new AppleSeekView.SeekListener() {
                @Override public void onSeekFraction(float frac) {
                    if (ui.sync.isConnected() && ui.sync.canSeek && ui.sync.mediaDuration > 0) {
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
            LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(ui.dp(260), ui.dp(24));
            sblp.topMargin = ui.dp(8);
            leftCol.addView(seekBar, sblp);

            LinearLayout tRow = new LinearLayout(ui.ctx);
            posTv = ui.makeLabel("0:00", 12, UiTokens.TEXT_SECONDARY, true);
            remTv = ui.makeLabel("-0:00", 12, UiTokens.TEXT_SECONDARY, true);
            UiTokens.applyTabular(posTv);
            UiTokens.applyTabular(remTv);
            tRow.addView(posTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tRow.addView(remTv);
            leftCol.addView(tRow, new LinearLayout.LayoutParams(ui.dp(260), ViewGroup.LayoutParams.WRAP_CONTENT));

            eqView = new EqualizerView(ui.ctx);
            UiTokens.setDecorative(eqView);
            LinearLayout.LayoutParams visLp = new LinearLayout.LayoutParams(ui.dp(116), ui.dp(12));
            visLp.topMargin = ui.dp(4);
            leftCol.addView(eqView, visLp);

            // Transport controls: Shuffle(48) Prev(48) Play/Pause(56) Next(48) Repeat(48) Tools(48)
            LinearLayout ctrlRow = new LinearLayout(ui.ctx);
            ctrlRow.setGravity(Gravity.CENTER);
            ctrlRow.setPadding(0, ui.dp(4), 0, 0);

            shuffleBtn = makeIconBtn(GlyphView.SHUFFLE, Color.TRANSPARENT, "Toggle shuffle");
            shuffleGlyph = (GlyphView) shuffleBtn.getChildAt(0);
            prevBtn = makeIconBtn(GlyphView.PREV, Color.TRANSPARENT, "Previous track");
            playBtnWrap = new FrameLayout(ui.ctx);
            playBtnWrap.setBackground(UiTokens.controlDrawable(ui.ctx, UiTokens.GRAPHITE, Color.parseColor("#354055"), UiTokens.HAIRLINE_16, 28));
            playGlyph = new GlyphView(ui.ctx, GlyphView.PLAY, Color.WHITE);
            playBtnWrap.addView(playGlyph, new FrameLayout.LayoutParams(ui.dp(28), ui.dp(28), Gravity.CENTER));
            UiTokens.enforceTouchTarget(ui.ctx, playBtnWrap, 56, 56);
            UiTokens.makeFocusable(playBtnWrap);
            playBtnWrap.setContentDescription("Play or pause music");

            nextBtn = makeIconBtn(GlyphView.NEXT, Color.TRANSPARENT, "Next track");
            repeatBtn = makeIconBtn(GlyphView.REPEAT, Color.TRANSPARENT, "Cycle repeat mode");
            repeatGlyph = (GlyphView) repeatBtn.getChildAt(0);
            lyrToolsTrigger = makeIconBtn(GlyphView.LYRICS, Color.parseColor("#30FFFFFF"), "Open lyric timing and display tools");

            shuffleBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("shuffle"); } });
            prevBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("previous"); } });
            playBtnWrap.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("toggle"); } });
            nextBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("next"); } });
            repeatBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { mediaAction("repeat"); } });
            lyrToolsTrigger.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    lyrToolsSheet.setVisibility(lyrToolsSheet.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                }
            });

            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48));
            icLp.leftMargin = ui.dp(2);
            icLp.rightMargin = ui.dp(2);
            ctrlRow.addView(shuffleBtn, icLp);
            ctrlRow.addView(prevBtn, icLp);
            ctrlRow.addView(playBtnWrap, new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));
            ctrlRow.addView(nextBtn, icLp);
            ctrlRow.addView(repeatBtn, icLp);
            ctrlRow.addView(lyrToolsTrigger, icLp);
            leftCol.addView(ctrlRow);

            // Volume Strip (- | Speaker % | +)
            LinearLayout volRow = new LinearLayout(ui.ctx);
            volRow.setGravity(Gravity.CENTER);
            volRow.setPadding(0, ui.dp(2), 0, 0);
            Button volDn = UiTokens.makeActionButton(ui.ctx, "\u2212", Color.TRANSPARENT, UiTokens.TEXT_PRIMARY, 16, "Volume down");
            FrameLayout spkBtn = makeIconBtn(GlyphView.SPEAKER, Color.TRANSPARENT, "Mute toggle");
            volReadoutTv = ui.makeLabel("Vol", 12, UiTokens.TEXT_SECONDARY, true);
            volReadoutTv.setPadding(ui.dp(6), 0, ui.dp(6), 0);
            Button volUp = UiTokens.makeActionButton(ui.ctx, "+", Color.TRANSPARENT, UiTokens.TEXT_PRIMARY, 16, "Volume up");
            volDn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { volAction("down"); } });
            spkBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { volAction("mute"); } });
            volUp.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { volAction("up"); } });
            volRow.addView(volDn);
            volRow.addView(spkBtn, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            volRow.addView(volReadoutTv);
            volRow.addView(volUp);
            leftCol.addView(volRow);

            split.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));

            // RIGHT COLUMN (~58% width): Lyrics stream + loading shimmer
            rightCol = new LinearLayout(ui.ctx);
            rightCol.setOrientation(LinearLayout.VERTICAL);

            fullHead = new LinearLayout(ui.ctx);
            fullHead.setGravity(Gravity.CENTER_VERTICAL);
            fullHead.setPadding(ui.dp(8), 0, ui.dp(320), ui.dp(10));
            fullHead.setVisibility(View.GONE);
            fullMetaTv = ui.makeLabel("Now Playing", 16, UiTokens.TEXT_PRIMARY, true);
            fullMetaTv.setSingleLine(true);
            fullMetaTv.setEllipsize(TextUtils.TruncateAt.END);
            fullHead.addView(fullMetaTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            rightCol.addView(fullHead);

            lyricShimmer = new UiTokens.LoadingShimmer(ui.ctx);
            lyricShimmer.setVisibility(View.GONE);
            rightCol.addView(lyricShimmer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(56)));

            lyricScroll = new ScrollView(ui.ctx);
            lyricScroll.setVerticalScrollBarEnabled(false);
            lyricContainer = new LinearLayout(ui.ctx);
            lyricContainer.setOrientation(LinearLayout.VERTICAL);
            lyricContainer.setClipToPadding(false);
            lyricContainer.setClipChildren(false);
            lyricContainer.setPadding(ui.dp(16), ui.dp(76), ui.dp(32), ui.dp(152));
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
            kineticLyricsMode = ui.sync.isKineticLyricsMode();

            lyricStageWrap = new FrameLayout(ui.ctx);
            lyricStageWrap.addView(lyricScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            kineticView = new KineticLyricsView(ui.ctx, ui.sync);
            kineticView.setPalette(lyricAccentColor, lyricSecondaryColor);
            kineticView.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!lyricsSyncedAvail && lineTexts.size() > 1) {
                        stepPlainKinetic(1);
                    } else {
                        mediaAction("toggle");
                    }
                }
            });
            lyricStageWrap.addView(kineticView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            plainKineticBar = new LinearLayout(ui.ctx);
            plainKineticBar.setGravity(Gravity.CENTER);
            plainKineticBar.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            plainKineticBar.setBackground(UiTokens.surface(Color.parseColor("#90141720"), Color.parseColor("#90141720"), UiTokens.HAIRLINE_16, ui.dp(999), ui.dp(1)));
            Button pkPrev = UiTokens.makeActionButton(ui.ctx, "\u2039 Prev", Color.TRANSPARENT, Color.WHITE, 12, "Previous lyric phrase");
            plainStepInfoTv = ui.makeLabel("1 / 1", 12, UiTokens.TEXT_SECONDARY, true);
            plainStepInfoTv.setPadding(ui.dp(10), 0, ui.dp(10), 0);
            Button pkNext = UiTokens.makeActionButton(ui.ctx, "Next \u203A", Color.TRANSPARENT, Color.WHITE, 12, "Next lyric phrase");
            pkPrev.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { stepPlainKinetic(-1); } });
            pkNext.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { stepPlainKinetic(1); } });
            plainKineticBar.addView(pkPrev);
            plainKineticBar.addView(plainStepInfoTv);
            plainKineticBar.addView(pkNext);
            FrameLayout.LayoutParams pkbLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            pkbLp.bottomMargin = ui.dp(12);
            plainKineticBar.setVisibility(View.GONE);
            lyricStageWrap.addView(plainKineticBar, pkbLp);

            rightCol.addView(lyricStageWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            split.addView(rightCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f));
            root.addView(split, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Top-Right 48dp Lyrics Style switch, Artists quick switch & Expand Lyrics button
            LinearLayout topRight = new LinearLayout(ui.ctx);
            topRight.setGravity(Gravity.CENTER_VERTICAL);
            styleTopBtn = UiTokens.makeActionButton(ui.ctx, "Lyrics: Scroll", Color.parseColor("#2AFFFFFF"), Color.WHITE, 12, "Switch between Scroll and Poster lyrics display");
            styleTopBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleKineticLyricsMode(); } });
            LinearLayout.LayoutParams stbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stbLp.rightMargin = ui.dp(8);
            topRight.addView(styleTopBtn, stbLp);

            Button artTabBtn = UiTokens.makeActionButton(ui.ctx, "Artists \u266A", Color.parseColor("#2AFFFFFF"), Color.WHITE, 12, "Open favorite artists and playlists");
            artTabBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onNavigate("artists"); } });
            LinearLayout.LayoutParams atbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            atbLp.rightMargin = ui.dp(8);
            topRight.addView(artTabBtn, atbLp);

            FrameLayout expBtn = makeIconBtn(GlyphView.EXPAND, Color.parseColor("#28FFFFFF"), "Expand or collapse fullscreen lyrics");
            expandGlyph = (GlyphView) expBtn.getChildAt(0);
            expBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleFullLyrics(); } });
            topRight.addView(expBtn, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            FrameLayout.LayoutParams trWrap = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
            trWrap.topMargin = ui.dp(12);
            trWrap.rightMargin = ui.dp(108); // sits cleanly beside global 48dp Menu button
            root.addView(topRight, trWrap);

            // Secondary Lyrics Tools Sheet (offset, Aa font size, Plain/Sync, Reload, Live re-follow)
            lyrToolsSheet = new LinearLayout(ui.ctx);
            lyrToolsSheet.setOrientation(LinearLayout.VERTICAL);
            lyrToolsSheet.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            lyrToolsSheet.setBackground(UiTokens.nocturneCard(ui.ctx, 20));
            lyrToolsSheet.setClickable(true);

            LinearLayout shHdr = new LinearLayout(ui.ctx);
            shHdr.setGravity(Gravity.CENTER_VERTICAL);
            shHdr.addView(ui.makeLabel("Lyric Timing & Display", 15, UiTokens.TEXT_PRIMARY, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button shDone = UiTokens.makeActionButton(ui.ctx, "Close", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 14, "Close lyrics tools sheet");
            shDone.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { lyrToolsSheet.setVisibility(View.GONE); } });
            shHdr.addView(shDone);
            lyrToolsSheet.addView(shHdr);

            LinearLayout rowA = new LinearLayout(ui.ctx);
            rowA.setGravity(Gravity.CENTER_VERTICAL);
            rowA.setPadding(0, ui.dp(8), 0, ui.dp(4));
            Button m25 = UiTokens.makeActionButton(ui.ctx, "-0.25s", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 12, "Delay lyrics 0.25s");
            offsetTv = ui.makeLabel("+2.75s", 13, UiTokens.CYAN, true);
            offsetTv.setPadding(ui.dp(10), 0, ui.dp(10), 0);
            Button p25 = UiTokens.makeActionButton(ui.ctx, "+0.25s", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 12, "Advance lyrics 0.25s");
            m25.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { nudgeOffset(-0.25f); } });
            p25.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { nudgeOffset(0.25f); } });
            rowA.addView(m25);
            rowA.addView(offsetTv);
            rowA.addView(p25);
            lyrToolsSheet.addView(rowA);

            LinearLayout rowB = new LinearLayout(ui.ctx);
            rowB.setGravity(Gravity.CENTER_VERTICAL);
            rowB.setPadding(0, ui.dp(4), 0, 0);
            fontSizeTv = UiTokens.makeActionButton(ui.ctx, "Aa 28", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 12, "Cycle lyrics font size");
            modeToggleTv = UiTokens.makeActionButton(ui.ctx, "Plain", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 12, "Toggle synced or plain lyrics");
            styleSheetBtn = UiTokens.makeActionButton(ui.ctx, "Style: Scroll", UiTokens.GRAPHITE, UiTokens.GOLD, 12, "Switch between Scroll and Poster lyrics display");
            Button refreshLyrBtn = UiTokens.makeActionButton(ui.ctx, "Reload", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 12, "Reload lyrics");
            liveBtnTv = UiTokens.makeActionButton(ui.ctx, "Follow Live", UiTokens.GOLD, UiTokens.BASE_INK, 12, "Snap back to active lyric line");
            liveBtnTv.setVisibility(View.GONE);
            fontSizeTv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { cycleLyricFontSize(); } });
            modeToggleTv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { togglePlainMode(); } });
            styleSheetBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleKineticLyricsMode(); } });
            refreshLyrBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { reloadCurrentLyrics(); } });
            liveBtnTv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    userScrolledAway = false;
                    liveBtnTv.setVisibility(View.GONE);
                    scrollToActive(true);
                }
            });
            LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rblp.rightMargin = ui.dp(6);
            rowB.addView(fontSizeTv, rblp);
            rowB.addView(modeToggleTv, rblp);
            rowB.addView(styleSheetBtn, rblp);
            rowB.addView(refreshLyrBtn, rblp);
            rowB.addView(liveBtnTv);
            lyrToolsSheet.addView(rowB);

            FrameLayout.LayoutParams ltp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.RIGHT);
            ltp.bottomMargin = ui.dp(80);
            ltp.rightMargin = ui.dp(14);
            lyrToolsSheet.setVisibility(View.GONE);
            root.addView(lyrToolsSheet, ltp);
            updateOffsetLabel();
            applyLyricsDisplayMode();
            applyResponsiveLayout();
        }

        private FrameLayout makeIconBtn(int glyph, int bg, String desc) {
            FrameLayout f = new FrameLayout(ui.ctx);
            f.setBackground(UiTokens.controlDrawable(ui.ctx, bg, Color.parseColor("#35FFFFFF"), Color.TRANSPARENT, 14));
            f.addView(new GlyphView(ui.ctx, glyph, UiTokens.TEXT_PRIMARY), new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
            UiTokens.enforceTouchTarget(ui.ctx, f, 48, 48);
            UiTokens.makeFocusable(f);
            f.setContentDescription(desc);
            return f;
        }

        public boolean isToolsOpen() {
            return lyrToolsSheet != null && lyrToolsSheet.getVisibility() == View.VISIBLE;
        }

        public boolean isTouchInsideControls(float rawX, float rawY) {
            if (!isToolsOpen()) return false;
            int[] loc = new int[2];
            lyrToolsSheet.getLocationOnScreen(loc);
            return rawX >= loc[0] && rawX <= loc[0] + lyrToolsSheet.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + lyrToolsSheet.getHeight();
        }

        public void closeTools() {
            if (lyrToolsSheet != null) lyrToolsSheet.setVisibility(View.GONE);
        }

        public void onOrientationChanged() {
            isPortrait = ui.ctx.getResources().getConfiguration().screenHeightDp > ui.ctx.getResources().getConfiguration().screenWidthDp;
            applyResponsiveLayout();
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
                leftCol.setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(6));
                int wDp = Math.max(300, ui.ctx.getResources().getConfiguration().screenWidthDp);
                int artDp = Math.min(240, Math.round(wDp * 0.46f));
                artWrap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(artDp + 20), ui.dp(artDp + 20)));
                artBox.setLayoutParams(new FrameLayout.LayoutParams(ui.dp(artDp), ui.dp(artDp), Gravity.CENTER));
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            } else {
                split.setOrientation(LinearLayout.HORIZONTAL);
                leftCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));
                leftCol.setPadding(ui.dp(8), ui.dp(6), ui.dp(16), ui.dp(6));
                artWrap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(206), ui.dp(206)));
                artBox.setLayoutParams(new FrameLayout.LayoutParams(ui.dp(184), ui.dp(184), Gravity.CENTER));
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f));
            }
        }

        private void cycleLyricFontSize() {
            lyricScaleStep = (lyricScaleStep + 1) % 3;
            int sp = lyricScaleStep == 0 ? 23 : (lyricScaleStep == 1 ? 28 : 33);
            for (TextView tv : lineViews) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, lyricsSyncedAvail ? sp : Math.max(19, sp - 3));
            }
            fontSizeTv.setText(lyricScaleStep == 0 ? "Aa 23" : (lyricScaleStep == 1 ? "Aa 28" : "Aa 33"));
            if (kineticView != null) {
                kineticView.setFontScale(lyricScaleStep == 0 ? 0.86f : (lyricScaleStep == 1 ? 1.0f : 1.15f));
            }
            scrollToActive(false);
        }

        private void toggleKineticLyricsMode() {
            kineticLyricsMode = !kineticLyricsMode;
            ui.sync.setKineticLyricsMode(kineticLyricsMode);
            applyLyricsDisplayMode();
            updatePlaybackUi();
            if (!kineticLyricsMode) scrollToActive(true);
        }

        private void stepPlainKinetic(int delta) {
            if (lineTexts.isEmpty()) return;
            int next = plainFocusIdx + delta;
            if (next < 0) next = 0;
            if (next >= lineTexts.size()) next = lineTexts.size() - 1;
            plainFocusIdx = next;
            updateKineticStage(false);
        }

        private void applyLyricsDisplayMode() {
            String lbl = kineticLyricsMode ? "Style: Poster" : "Style: Scroll";
            if (styleTopBtn != null) styleTopBtn.setText(lbl);
            if (styleSheetBtn != null) styleSheetBtn.setText(lbl);
            boolean showKinetic = kineticLyricsMode && !lineTexts.isEmpty();
            if (lyricScroll != null) lyricScroll.setVisibility(showKinetic ? View.GONE : View.VISIBLE);
            if (kineticView != null) {
                kineticView.setVisibility(showKinetic ? View.VISIBLE : View.GONE);
                kineticView.setActive(activeScreen && showKinetic);
            }
            if (plainKineticBar != null) {
                plainKineticBar.setVisibility((showKinetic && !lyricsSyncedAvail && lineTexts.size() > 1) ? View.VISIBLE : View.GONE);
            }
            if (liveBtnTv != null && showKinetic) {
                liveBtnTv.setVisibility(View.GONE);
            }
        }

        private void togglePlainMode() {
            plainOverride = !plainOverride;
            modeToggleTv.setText(plainOverride ? "Sync" : "Plain");
            renderLyricsFromCache();
        }

        private void reloadCurrentLyrics() {
            if (!ui.sync.isConnected() || !ui.sync.mediaAvailable || "Nothing playing".equals(ui.sync.mediaTitle)) return;
            loadedTrackKey = "";
            fetchLyrics(true);
        }

        private void applyAmbientGradient(int accentBg) {
            applyAmbientPalette(accentBg, Color.parseColor("#2B5C78"));
        }

        private void applyAmbientPalette(int primaryBg, int secondaryBg) {
            lyricAccentColor = primaryBg;
            lyricSecondaryColor = secondaryBg;
            if (artHalo != null) artHalo.setAccentColor(primaryBg);
            if (resBg != null) resBg.setPaletteColors(primaryBg, secondaryBg);
            if (kineticView != null) kineticView.setPalette(primaryBg, secondaryBg);
        }

        public void setControlsVisible(boolean v) {
            if (!v) lyrToolsSheet.setVisibility(View.GONE);
        }

        private void mediaAction(String act) {
            if (!ui.sync.isConnected()) {
                Toast.makeText(ui.ctx, "Connect PC to control media", Toast.LENGTH_SHORT).show();
                ui.nav.onShowPairDialog();
                return;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("kind", "media");
                o.put("action", act);
                ui.sync.sendControl(o);
            } catch (Exception ignored) {}
        }

        private void volAction(String act) {
            if (!ui.sync.isConnected()) {
                Toast.makeText(ui.ctx, "Connect PC to adjust volume", Toast.LENGTH_SHORT).show();
                return;
            }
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
            if (artHalo != null) artHalo.setActive(on && ui.sync.isConnected() && "Playing".equals(ui.sync.mediaStatus));
            if (kineticView != null) kineticView.setActive(on && kineticLyricsMode && !lineTexts.isEmpty());
            lyricShimmer.setAnimated(on && !ui.sync.isEffectiveEco());
            if (on) {
                refresh();
                tickHandler.post(progressTick);
            }
        }

        public void refresh() {
            boolean online = ui.sync.isConnected();
            boolean hasTrack = ui.sync.mediaAvailable && !"Nothing playing".equals(ui.sync.mediaTitle);

            if (!online) {
                musicStateBadge.setSyncState(lyricsFromCache ? "Offline · Cached Lyrics" : "PC Offline · Controls Disabled", UiTokens.GOLD, "\u25CB");
                setIfDiff(titleTv, hasTrack ? ui.sync.mediaTitle : "PC Offline");
                setIfDiff(artistTv, "Connect Windows companion to control media");
                setIfDiff(sourceBadgeTv, "Offline");
            } else if (!hasTrack) {
                musicStateBadge.setSyncState("Connected · No Active Session", UiTokens.TEXT_SECONDARY, "\u25CB");
                setIfDiff(titleTv, "No Active Media Session");
                setIfDiff(artistTv, "Play music on Windows to sync controls & lyrics");
                setIfDiff(sourceBadgeTv, "Windows SMTC");
            } else if ("Playing".equals(ui.sync.mediaStatus) && ui.sync.mediaDuration <= 0) {
                musicStateBadge.setSyncState("Buffering Metadata", UiTokens.CYAN, "\u25CC");
                setIfDiff(titleTv, ui.sync.mediaTitle);
                setIfDiff(artistTv, buildSubline());
                setIfDiff(sourceBadgeTv, friendlySourceLabel());
            } else {
                String tag = "Playing".equals(ui.sync.mediaStatus) ? "Playing" : "Paused";
                if (lyricsFromCache) tag += " · Cached Lyrics";
                else if (lyricsProviderErr) tag += " · Lyrics Error";
                musicStateBadge.setSyncState(tag, "Playing".equals(ui.sync.mediaStatus) ? UiTokens.MINT : UiTokens.GOLD, "Playing".equals(ui.sync.mediaStatus) ? "\u25CF" : "\u275A\u275A");
                setIfDiff(titleTv, ui.sync.mediaTitle);
                setIfDiff(artistTv, buildSubline());
                setIfDiff(sourceBadgeTv, friendlySourceLabel());
            }

            setIfDiff(fullMetaTv, titleTv.getText() + " — " + artistTv.getText());
            boolean playing = online && "Playing".equals(ui.sync.mediaStatus);
            playGlyph.setGlyph(playing ? GlyphView.PAUSE : GlyphView.PLAY, Color.WHITE);

            applyControlCapability(playBtnWrap, online && (ui.sync.canToggle || hasTrack));
            applyControlCapability(prevBtn, online && ui.sync.canPrev);
            applyControlCapability(nextBtn, online && ui.sync.canNext);
            seekBar.setEnabled(online && ui.sync.canSeek && ui.sync.mediaDuration > 0);
            seekBar.setAlpha((online && ui.sync.canSeek) ? 1f : 0.42f);

            shuffleBtn.setVisibility(ui.sync.canShuffle ? View.VISIBLE : View.GONE);
            applyControlCapability(shuffleBtn, online && ui.sync.canShuffle);
            shuffleGlyph.setGlyph(GlyphView.SHUFFLE, ui.sync.shuffleOn ? UiTokens.GOLD : UiTokens.TEXT_SECONDARY);

            repeatBtn.setVisibility(ui.sync.canRepeat ? View.VISIBLE : View.GONE);
            applyControlCapability(repeatBtn, online && ui.sync.canRepeat);
            repeatGlyph.setGlyph(GlyphView.REPEAT, !"None".equalsIgnoreCase(ui.sync.repeatMode) ? UiTokens.GOLD : UiTokens.TEXT_SECONDARY);

            if (online && ui.sync.pcVolume >= 0) {
                setIfDiff(volReadoutTv, ui.sync.pcMuted ? "Mute" : (ui.sync.pcVolume + "%"));
            } else {
                setIfDiff(volReadoutTv, online ? "Vol" : "Offline");
            }

            if (online && ui.sync.mediaArtId != null && ui.sync.mediaArtId.length() > 0 && !ui.sync.mediaArtId.equals(loadedArtId)) {
                final String reqArtId = ui.sync.mediaArtId;
                loadedArtId = reqArtId;
                ui.sync.loadBitmapAsync("/api/media/art?id=" + reqArtId, 280, 280, false, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) {
                        if (reqArtId.equals(loadedArtId)) {
                            if (bmp != null) {
                                artIv.setBitmap(bmp);
                                artIv.setVisibility(View.VISIBLE);
                                artFallback.setVisibility(View.GONE);
                                int[] pal = sampleAmbientPalette(bmp);
                                applyAmbientPalette(pal[0], pal[1]);
                            } else {
                                loadedArtId = "";
                            }
                        }
                    }
                });
            } else if (!online || ui.sync.mediaArtId == null || ui.sync.mediaArtId.length() == 0) {
                if (loadedArtId.length() > 0) {
                    loadedArtId = "";
                    artIv.setVisibility(View.GONE);
                    artFallback.setVisibility(View.VISIBLE);
                    applyAmbientPalette(Color.parseColor("#1D4B3D"), Color.parseColor("#18324E"));
                }
            }
            if (artHalo != null) artHalo.setActive(activeScreen && playing);

            checkTrackChanged();
            updateOffsetLabel();
            updatePlaybackUi();
        }

        private String buildSubline() {
            String sub = ui.sync.mediaArtist;
            if (ui.sync.mediaAlbum.length() > 0) sub = sub + " — " + ui.sync.mediaAlbum;
            return sub.length() > 0 ? sub : "Windows Audio";
        }

        private String friendlySourceLabel() {
            String b = ui.sync.getMediaSourceBucket();
            if ("applemusic".equals(b)) return "Apple Music";
            if ("spotify".equals(b)) return "Spotify";
            if ("browser".equals(b)) return "Browser Media";
            return ui.sync.mediaSource.length() > 0 ? ui.sync.mediaSource : "Windows SMTC";
        }

        private void applyControlCapability(View v, boolean enabled) {
            v.setEnabled(enabled);
            v.setAlpha(enabled ? 1f : 0.40f);
        }

        private void checkTrackChanged() {
            final String key = ui.sync.mediaTitle + "|" + ui.sync.mediaArtist;
            if (!ui.sync.mediaAvailable || "Nothing playing".equals(ui.sync.mediaTitle)) {
                String emptyKey = "__EMPTY__|" + (ui.sync.isConnected() ? "1" : "0");
                if (emptyKey.equals(loadedTrackKey)) return;
                loadedTrackKey = emptyKey;
                lyricsFromCache = false;
                lyricsProviderErr = false;
                lyricShimmer.setAnimated(false);
                lyricShimmer.setVisibility(View.GONE);
                lineTimes.clear(); lineWords.clear(); lineTexts.clear(); lineViews.clear();
                plainFocusIdx = 0;
                lyricContainer.removeAllViews();
                lyricContainer.addView(new UiTokens.StateCard(
                    ui.ctx,
                    ui.sync.isConnected() ? "No Media Playing" : "PC Offline",
                    ui.sync.isConnected()
                        ? "Start a song on your Windows PC to display synchronized or plain lyrics."
                        : "Connect your Windows companion to stream playback and lyrics.",
                    ui.sync.isConnected() ? null : "Connect PC",
                    ui.sync.isConnected() ? null : new View.OnClickListener() {
                        @Override public void onClick(View v) { ui.nav.onShowPairDialog(); }
                    }
                ));
                applyLyricsDisplayMode();
                return;
            }
            if (key.equals(loadedTrackKey)) return;
            fetchLyrics(false);
        }

        private void fetchLyrics(boolean forceRefresh) {
            final String key = ui.sync.mediaTitle + "|" + ui.sync.mediaArtist;
            final long seq = ++lyricsFetchSeq;
            loadedTrackKey = key;
            activeIdx = -1;
            lastActiveWordIdx = -1;
            plainFocusIdx = 0;
            lyricsFromCache = false;
            lyricsProviderErr = false;
            userScrolledAway = false;
            syncedJsonCache = null;
            plainLyricsRaw = "";
            liveBtnTv.setVisibility(View.GONE);
            lineTimes.clear(); lineWords.clear(); lineTexts.clear(); lineViews.clear();
            lyricContainer.removeAllViews();
            applyLyricsDisplayMode();
            lyricShimmer.setVisibility(View.VISIBLE);
            lyricShimmer.setAnimated(!ui.sync.isEffectiveEco());
            addLyricRow(-1, null, "Loading lyrics...", true);
            lineTexts.clear(); // keep StateCard/Loading visible rather than empty kinetic view
            applyLyricsDisplayMode();

            ui.sync.loadLyricsForTrack(ui.sync.mediaTitle, ui.sync.mediaArtist, forceRefresh, new SyncEngine.DataCallback<JSONObject>() {
                @Override public void onResult(JSONObject res) {
                    if (seq != lyricsFetchSeq || !key.equals(ui.sync.mediaTitle + "|" + ui.sync.mediaArtist)) {
                        return; // Stale track response rejected!
                    }
                    lyricShimmer.setAnimated(false);
                    lyricShimmer.setVisibility(View.GONE);
                    lyricsFromCache = res != null && res.optBoolean("fromCache", false);
                    String provErr = res != null ? res.optString("providerError", "") : "error";
                    if (res == null || !res.optBoolean("available", false)) {
                        syncedJsonCache = null;
                        plainLyricsRaw = "";
                        lyricsProviderErr = provErr.length() > 0 && !"offline".equals(provErr);
                        lineTimes.clear(); lineWords.clear(); lineTexts.clear(); lineViews.clear();
                        lyricContainer.removeAllViews();
                        String title = "offline".equals(provErr) ? "Lyrics Unavailable Offline"
                            : (lyricsProviderErr ? "Lyrics Provider Error" : "Lyrics Not Found");
                        String body = "offline".equals(provErr)
                            ? "Lyrics for this track aren't cached on the tablet yet."
                            : (lyricsProviderErr ? "Could not reach lyric provider right now." : "No synced or plain lyrics matched this track.");
                        lyricContainer.addView(new UiTokens.StateCard(ui.ctx, title, body, ui.sync.isConnected() ? "Retry" : null, new View.OnClickListener() {
                            @Override public void onClick(View v) { reloadCurrentLyrics(); }
                        }));
                        applyLyricsDisplayMode();
                        return;
                    }
                    lyricsProviderErr = false;
                    syncedJsonCache = res.optJSONArray("synced");
                    plainLyricsRaw = res.optString("plain", "");
                    renderLyricsFromCache();
                }
            });
        }

        private void renderLyricsFromCache() {
            lineTimes.clear(); lineWords.clear(); lineTexts.clear(); lineViews.clear();
            lyricContainer.removeAllViews();
            activeIdx = -1;
            lastActiveWordIdx = -1;
            plainFocusIdx = 0;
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
                addStatusHeader(lyricsFromCache ? "Cached Unsynced / Plain Lyrics" : "Unsynced / Plain Lyrics");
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
            applyLyricsDisplayMode();
            updatePlaybackUi();
            lyricScroll.postDelayed(new Runnable() {
                @Override public void run() { scrollToActive(true); }
            }, 90L);
        }

        private void addStatusHeader(String msg) {
            UiTokens.StatusBadge sb = new UiTokens.StatusBadge(ui.ctx);
            sb.setSyncState(msg, UiTokens.CYAN, "\u266A");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = ui.dp(10);
            lyricContainer.addView(sb, lp);
        }

        private void addLyricRow(final double t, JSONArray words, String text, boolean plain) {
            final TextView tv = new TextView(ui.ctx);
            int baseSp = lyricScaleStep == 0 ? 23 : (lyricScaleStep == 1 ? 28 : 33);
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, plain ? Math.max(19, baseSp - 3) : baseSp);
            tv.setTextColor(Color.argb(plain ? 225 : 122, 255, 255, 255));
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tv.setPadding(ui.dp(6), ui.dp(11), ui.dp(6), ui.dp(11));
            tv.setLineSpacing(ui.dp(3), 1.15f);
            if (t >= 0) {
                UiTokens.makeFocusable(tv);
                tv.setContentDescription("Jump to " + fmtSec(t) + ": " + text);
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (ui.sync.isConnected() && ui.sync.canSeek) {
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
            lineTexts.add(text);
            lineViews.add(tv);
            lyricContainer.addView(tv);
        }

        private void updateKineticStage(boolean playing) {
            if (kineticView == null || !kineticLyricsMode || lineTexts.isEmpty()) return;
            kineticView.setPlaying(playing);
            if (lyricsSyncedAvail && !lineTimes.isEmpty()) {
                if (activeIdx < 0) {
                    String introTitle = (ui.sync.mediaTitle != null && !"Nothing playing".equals(ui.sync.mediaTitle))
                        ? ui.sync.mediaTitle : "READY";
                    double firstT = lineTimes.get(0);
                    kineticView.setPhrase(introTitle, lineTexts.get(0), null, false, 0.0, Math.max(1.5, firstT));
                } else {
                    int idx = Math.min(activeIdx, lineTexts.size() - 1);
                    double startS = lineTimes.get(idx);
                    double endS = (idx + 1 < lineTimes.size())
                        ? lineTimes.get(idx + 1)
                        : Math.max(startS + 2.8, ui.sync.mediaDuration);
                    String nextTxt = (idx + 1 < lineTexts.size()) ? lineTexts.get(idx + 1) : "";
                    JSONArray wArr = (idx < lineWords.size()) ? lineWords.get(idx) : null;
                    kineticView.setPhrase(lineTexts.get(idx), nextTxt, wArr, true, startS, endS);
                }
            } else {
                int idx = Math.max(0, Math.min(lineTexts.size() - 1, plainFocusIdx));
                String nextTxt = (idx + 1 < lineTexts.size()) ? lineTexts.get(idx + 1) : "";
                kineticView.setPhrase(lineTexts.get(idx), nextTxt, null, false, 0.0, 2.5);
                if (plainStepInfoTv != null) {
                    setIfDiff(plainStepInfoTv, (idx + 1) + " / " + lineTexts.size());
                }
            }
        }

        private void updatePlaybackUi() {
            double pos = ui.sync.getExtrapolatedMediaPos();
            double dur = ui.sync.mediaDuration;
            setIfDiff(posTv, fmtSec(pos));
            setIfDiff(remTv, "-" + fmtSec(Math.max(0, dur - pos)));
            if (!seekBar.isDragging()) {
                seekBar.setFraction(dur > 0 ? (float) (pos / dur) : 0f);
            }
            boolean playing = ui.sync.isConnected() && "Playing".equals(ui.sync.mediaStatus);
            boolean showVis = playing && !ui.sync.isEffectiveEco();
            eqView.setVisibility(showVis ? View.VISIBLE : View.INVISIBLE);
            if (showVis) eqView.setPlaying(true);

            if (!lyricsSyncedAvail || lineTimes.isEmpty()) {
                updateKineticStage(playing);
                return;
            }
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
                    v.setPivotY(v.getHeight() > 0 ? v.getHeight() * 0.5f : 26f);
                    if (i != activeIdx && i < lineWords.size() && lineWords.get(i) != null) {
                        v.setText(v.getText().toString());
                    }
                    if (i == activeIdx) {
                        v.setTextColor(Color.WHITE);
                        v.setShadowLayer(8f, 0f, 0f, Color.argb(95, 255, 255, 255));
                        v.setScaleX(1.09f);
                        v.setScaleY(1.09f);
                    } else if (i > activeIdx) {
                        v.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
                        v.setTextColor(Color.argb(122, 255, 255, 255));
                        v.setScaleX(1.0f);
                        v.setScaleY(1.0f);
                    } else {
                        v.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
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
                            int col = (i <= wIdx) ? Color.WHITE : Color.argb(122, 255, 255, 255);
                            sb.setSpan(new ForegroundColorSpan(col), s0, s1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            if (i + 1 < words.length()) sb.append(" ");
                        }
                        if (sb.length() > 0) tv.setText(sb);
                    }
                }
            }
            updateKineticStage(playing);
        }

        private void scrollToActive(boolean force) {
            if ((userScrolledAway && !force) || activeIdx < 0 || activeIdx >= lineViews.size()) return;
            final View target = lineViews.get(activeIdx);
            lyricScroll.post(new Runnable() {
                @Override public void run() {
                    int y = Math.max(0, target.getTop() - (lyricScroll.getHeight() / 3));
                    if (ui.sync.isEffectiveEco()) lyricScroll.scrollTo(0, y);
                    else lyricScroll.smoothScrollTo(0, y);
                }
            });
        }
    }

    // =========================================================================
    // 3B. FAVORITE ARTISTS & APPLE MUSIC COVERFLOW SCREEN (3D Deck + Tracklist)
    // =========================================================================
    public static final class ArtistsPanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final AmbientGlowView auraBg;
        private final FrameLayout carouselStage;
        private final LinearLayout browseWrap, pillBar, detailLeftCol, detailRightCol, detailSplit, albumsStrip, tracksCol;
        private final FrameLayout detailOverlay;
        private final ImageView detailBackdropIv;
        private final RoundedImageView miniArtIv, detailArtIv;
        private final GlyphView miniFallback, miniPlayGlyph;
        private final TextView miniTrackTv, miniArtistTv, detailArtistTv, detailAlbumMetaTv, tracksHdrTv;
        private final Button playAlbumBtn, removeArtistBtn;

        private final List<JSONObject> artists = new ArrayList<JSONObject>();
        private final List<FrameLayout> slots = new ArrayList<FrameLayout>();
        private final List<RoundedImageView> slotIvs = new ArrayList<RoundedImageView>();
        private final List<TextView> slotTitleTvs = new ArrayList<TextView>();
        private final List<TextView> slotSubTvs = new ArrayList<TextView>();
        private final List<TextView> slotInitTvs = new ArrayList<TextView>();

        private int selectedIdx = 0;
        private int lastOrderedCenter = -1;
        private float dragFrac = 0f;
        private float touchStartX = 0f, touchStartY = 0f;
        private boolean draggingCarousel = false;
        private boolean isPortrait = false;
        private boolean loadedOnce = false;
        private String loadedMiniArtId = "";
        private JSONObject currentDetailArtist = null;
        private JSONObject currentDetailAlbum = null;
        private android.animation.ValueAnimator snapAnim = null;

        public ArtistsPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = ClockMetrics.isPortrait(w, h);
                    if (p != isPortrait) {
                        isPortrait = p;
                        post(new Runnable() {
                            @Override public void run() {
                                applyDetailResponsiveLayout();
                                layoutCarouselCards(true);
                            }
                        });
                    } else {
                        post(new Runnable() {
                            @Override public void run() { layoutCarouselCards(false); }
                        });
                    }
                }
            };

            auraBg = new AmbientGlowView(ui.ctx, ui.sync, AmbientGlowView.MODE_RESONANCE);
            root.addView(auraBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // STAGE 1: CoverFlow Carousel Showcase + Floating Pill Bar
            browseWrap = new LinearLayout(ui.ctx);
            browseWrap.setOrientation(LinearLayout.VERTICAL);
            browseWrap.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            LinearLayout hdr = new LinearLayout(ui.ctx);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout hTitleCol = new LinearLayout(ui.ctx);
            hTitleCol.setOrientation(LinearLayout.VERTICAL);
            hTitleCol.addView(ui.makeLabel("Favorite Artists", 22, Color.WHITE, true));
            hTitleCol.addView(ui.makeLabel("Swipe carousel · Tap center card for albums & songs", 12, Color.parseColor("#B8C4D4"), false));
            hdr.addView(hTitleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button addBtn = UiTokens.makeActionButton(ui.ctx, "+ Artist", Color.parseColor("#38FFFFFF"), Color.WHITE, 14, "Add favorite artist or playlist");
            Button refBtn = UiTokens.makeActionButton(ui.ctx, "Refresh", UiTokens.GRAPHITE, UiTokens.MINT, 14, "Refresh Apple Music catalog");
            addBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openAddArtistDialog(); } });
            refBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { loadLibrary(true); } });
            LinearLayout.LayoutParams hb = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hb.rightMargin = ui.dp(8);
            hdr.addView(addBtn, hb);
            LinearLayout.LayoutParams hbEnd = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hbEnd.rightMargin = ui.dp(92); // clear global Menu button
            hdr.addView(refBtn, hbEnd);
            browseWrap.addView(hdr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            carouselStage = new FrameLayout(ui.ctx);
            carouselStage.setClipChildren(false);
            carouselStage.setClipToPadding(false);
            initCarouselSlots();
            attachCarouselTouch();
            browseWrap.addView(carouselStage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // Floating Frosted Bottom Pill Bar (mirrors CoverFlow media pill bar)
            pillBar = new LinearLayout(ui.ctx);
            pillBar.setOrientation(LinearLayout.HORIZONTAL);
            pillBar.setGravity(Gravity.CENTER_VERTICAL);
            pillBar.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
            pillBar.setBackground(UiTokens.surface(Color.parseColor("#CC1A151D"), Color.parseColor("#DD0D0B12"), Color.parseColor("#38FFFFFF"), ui.dp(999), ui.dp(1)));

            FrameLayout prevBtn = makePillIcon(GlyphView.PREV, "Previous track");
            FrameLayout playBtn = makePillIcon(GlyphView.PLAY, "Play or pause");
            miniPlayGlyph = (GlyphView) playBtn.getChildAt(0);
            FrameLayout nextBtn = makePillIcon(GlyphView.NEXT, "Next track");
            prevBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { sendMedia("previous"); } });
            playBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { sendMedia("toggle"); } });
            nextBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { sendMedia("next"); } });

            LinearLayout miniNow = new LinearLayout(ui.ctx);
            miniNow.setOrientation(LinearLayout.HORIZONTAL);
            miniNow.setGravity(Gravity.CENTER_VERTICAL);
            miniNow.setPadding(ui.dp(8), ui.dp(4), ui.dp(12), ui.dp(4));
            miniNow.setBackground(UiTokens.surface(Color.parseColor("#8807090E"), Color.parseColor("#8811151D"), Color.parseColor("#24FFFFFF"), ui.dp(16), ui.dp(1)));
            UiTokens.makeFocusable(miniNow);
            miniNow.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onNavigate("music"); } });

            FrameLayout miniArtWrap = new FrameLayout(ui.ctx);
            miniArtWrap.setBackground(roundRect(Color.parseColor("#24FFFFFF"), UiTokens.HAIRLINE_14, ui.dp(8), ui.dp(1)));
            miniFallback = new GlyphView(ui.ctx, GlyphView.MUSIC, Color.WHITE);
            miniArtIv = new RoundedImageView(ui.ctx, ui.dp(8));
            miniArtIv.setVisibility(View.GONE);
            miniArtWrap.addView(miniFallback, new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER));
            miniArtWrap.addView(miniArtIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            miniNow.addView(miniArtWrap, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));

            LinearLayout miniTxt = new LinearLayout(ui.ctx);
            miniTxt.setOrientation(LinearLayout.VERTICAL);
            miniTxt.setPadding(ui.dp(10), 0, 0, 0);
            miniTrackTv = ui.makeLabel("Nothing playing", 13, Color.WHITE, true);
            miniTrackTv.setSingleLine(true);
            miniTrackTv.setEllipsize(TextUtils.TruncateAt.END);
            miniArtistTv = ui.makeLabel("Apple Music", 12, Color.parseColor("#B8C4D4"), false);
            miniArtistTv.setSingleLine(true);
            miniArtistTv.setEllipsize(TextUtils.TruncateAt.END);
            miniTxt.addView(miniTrackTv);
            miniTxt.addView(miniArtistTv);
            miniNow.addView(miniTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button openSongsBtn = UiTokens.makeActionButton(ui.ctx, "Songs", Color.parseColor("#30FFFFFF"), Color.WHITE, 12, "Open albums and songs for selected artist");
            openSongsBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openSelectedArtistDetail(); }
            });

            Button launchAmBtn = UiTokens.makeActionButton(ui.ctx, "Apple Music", Color.parseColor("#FA233B"), Color.WHITE, 12, "Open Apple Music on PC");
            launchAmBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        JSONObject o = new JSONObject();
                        o.put("kind", "shortcut");
                        o.put("id", "applemusic");
                        ui.sync.sendControl(o);
                    } catch (Exception ignored) {}
                }
            });

            LinearLayout.LayoutParams mGap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mGap.leftMargin = ui.dp(6);
            pillBar.addView(prevBtn);
            pillBar.addView(playBtn);
            pillBar.addView(nextBtn);
            LinearLayout.LayoutParams mnLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mnLp.leftMargin = ui.dp(8);
            mnLp.rightMargin = ui.dp(8);
            pillBar.addView(miniNow, mnLp);
            pillBar.addView(openSongsBtn, mGap);
            pillBar.addView(launchAmBtn, mGap);

            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pillLp.leftMargin = ui.dp(24);
            pillLp.rightMargin = ui.dp(24);
            pillLp.topMargin = ui.dp(6);
            browseWrap.addView(pillBar, pillLp);
            root.addView(browseWrap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // STAGE 2: Editorial Artist & Album Songs Detail Overlay (matches Image 2!)
            detailOverlay = new FrameLayout(ui.ctx);
            detailOverlay.setVisibility(View.GONE);
            detailOverlay.setClickable(true);
            detailOverlay.setBackgroundColor(Color.parseColor("#080B1A"));

            detailBackdropIv = new ImageView(ui.ctx);
            detailBackdropIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            detailBackdropIv.setAlpha(0.32f);
            UiTokens.setDecorative(detailBackdropIv);
            detailOverlay.addView(detailBackdropIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View detailTint = new View(ui.ctx);
            detailTint.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.parseColor("#C206122E"), Color.parseColor("#EA070B18")}
            ));
            UiTokens.setDecorative(detailTint);
            detailOverlay.addView(detailTint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            detailSplit = new LinearLayout(ui.ctx);
            detailSplit.setOrientation(LinearLayout.HORIZONTAL);
            detailSplit.setPadding(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            detailLeftCol = new LinearLayout(ui.ctx);
            detailLeftCol.setOrientation(LinearLayout.VERTICAL);

            LinearLayout dTopBtns = new LinearLayout(ui.ctx);
            dTopBtns.setGravity(Gravity.CENTER_VERTICAL);
            Button backBtn = UiTokens.makeActionButton(ui.ctx, "\u2190 Artists", Color.parseColor("#30FFFFFF"), Color.WHITE, 14, "Back to artists carousel");
            backBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeDetail(); } });
            removeArtistBtn = UiTokens.makeActionButton(ui.ctx, "Remove", Color.parseColor("#24FFFFFF"), UiTokens.CORAL, 12, "Remove artist from favorites");
            removeArtistBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { removeCurrentArtist(); } });
            LinearLayout.LayoutParams bSp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bSp.rightMargin = ui.dp(8);
            dTopBtns.addView(backBtn, bSp);
            dTopBtns.addView(removeArtistBtn);
            detailLeftCol.addView(dTopBtns);

            LinearLayout heroHead = new LinearLayout(ui.ctx);
            heroHead.setOrientation(LinearLayout.HORIZONTAL);
            heroHead.setGravity(Gravity.CENTER_VERTICAL);
            heroHead.setPadding(0, ui.dp(12), 0, ui.dp(10));
            FrameLayout dArtBox = new FrameLayout(ui.ctx);
            dArtBox.setBackground(roundRect(Color.parseColor("#28FFFFFF"), Color.parseColor("#44FFFFFF"), ui.dp(18), ui.dp(1)));
            detailArtIv = new RoundedImageView(ui.ctx, ui.dp(18));
            dArtBox.addView(detailArtIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams dabLp = new LinearLayout.LayoutParams(ui.dp(118), ui.dp(118));
            dabLp.rightMargin = ui.dp(14);
            heroHead.addView(dArtBox, dabLp);

            LinearLayout dNameCol = new LinearLayout(ui.ctx);
            dNameCol.setOrientation(LinearLayout.VERTICAL);
            detailArtistTv = ui.makeLabel("Artist", 26, Color.WHITE, true);
            detailArtistTv.setSingleLine(true);
            detailArtistTv.setEllipsize(TextUtils.TruncateAt.END);
            detailAlbumMetaTv = ui.makeLabel("Select an album below", 13, Color.parseColor("#C2CEE0"), false);
            detailAlbumMetaTv.setSingleLine(true);
            detailAlbumMetaTv.setEllipsize(TextUtils.TruncateAt.END);
            dNameCol.addView(detailArtistTv);
            dNameCol.addView(detailAlbumMetaTv);

            playAlbumBtn = UiTokens.makeActionButton(ui.ctx, "\u25B6 Play Album on Apple Music", Color.parseColor("#FA233B"), Color.WHITE, 14, "Play selected album on Apple Music");
            LinearLayout.LayoutParams pabLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pabLp.topMargin = ui.dp(10);
            dNameCol.addView(playAlbumBtn, pabLp);
            heroHead.addView(dNameCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            detailLeftCol.addView(heroHead);

            detailLeftCol.addView(ui.makeLabel("ALBUMS & PLAYLISTS", 12, Color.parseColor("#9DB0CB"), true));
            HorizontalScrollView albScroll = new HorizontalScrollView(ui.ctx);
            albScroll.setHorizontalScrollBarEnabled(false);
            albumsStrip = new LinearLayout(ui.ctx);
            albumsStrip.setOrientation(LinearLayout.HORIZONTAL);
            albumsStrip.setPadding(0, ui.dp(8), 0, ui.dp(6));
            albScroll.addView(albumsStrip);
            detailLeftCol.addView(albScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            detailRightCol = new LinearLayout(ui.ctx);
            detailRightCol.setOrientation(LinearLayout.VERTICAL);
            detailRightCol.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
            detailRightCol.setBackground(UiTokens.surface(Color.parseColor("#8811182E"), Color.parseColor("#AA090E1C"), Color.parseColor("#2EFFFFFF"), ui.dp(22), ui.dp(1)));

            tracksHdrTv = ui.makeLabel("Album Songs", 17, Color.WHITE, true);
            tracksHdrTv.setSingleLine(true);
            tracksHdrTv.setEllipsize(TextUtils.TruncateAt.END);
            tracksHdrTv.setPadding(ui.dp(4), 0, ui.dp(86), ui.dp(8));
            detailRightCol.addView(tracksHdrTv);

            ScrollView tScroll = new ScrollView(ui.ctx);
            tScroll.setVerticalScrollBarEnabled(false);
            tracksCol = new LinearLayout(ui.ctx);
            tracksCol.setOrientation(LinearLayout.VERTICAL);
            tScroll.addView(tracksCol);
            detailRightCol.addView(tScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            detailSplit.addView(detailLeftCol);
            detailSplit.addView(detailRightCol);
            detailOverlay.addView(detailSplit, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(detailOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            applyDetailResponsiveLayout();
            seedFallbackArtists();
            bindCarouselData();
        }

        private FrameLayout makePillIcon(int glyph, String desc) {
            FrameLayout f = new FrameLayout(ui.ctx);
            f.addView(new GlyphView(ui.ctx, glyph, Color.WHITE), new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            UiTokens.enforceTouchTarget(ui.ctx, f, 48, 48);
            UiTokens.makeFocusable(f);
            f.setContentDescription(desc);
            f.setBackground(UiTokens.controlDrawable(ui.ctx, Color.TRANSPARENT, Color.parseColor("#28FFFFFF"), Color.TRANSPARENT, 999));
            return f;
        }

        private void initCarouselSlots() {
            carouselStage.removeAllViews();
            slots.clear();
            slotIvs.clear();
            slotTitleTvs.clear();
            slotSubTvs.clear();
            slotInitTvs.clear();
            float camDist = ui.ctx.getResources().getDisplayMetrics().density * 7200f;
            for (int i = 0; i < 5; i++) {
                final int slotIdx = i;
                FrameLayout card = new FrameLayout(ui.ctx);
                card.setBackground(UiTokens.surface(Color.parseColor("#D01D1821"), Color.parseColor("#E00D0B12"), Color.parseColor("#52FFFFFF"), ui.dp(22), ui.dp(1)));
                card.setCameraDistance(camDist);

                TextView initTv = ui.makeLabel("A", 54, Color.argb(65, 255, 255, 255), true);
                initTv.setGravity(Gravity.CENTER);
                card.addView(initTv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                RoundedImageView iv = new RoundedImageView(ui.ctx, ui.dp(22));
                card.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                View scrim = new View(ui.ctx);
                GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Color.TRANSPARENT, Color.parseColor("#CC08060B"), Color.parseColor("#E808060B")});
                gd.setCornerRadius(ui.dp(22));
                scrim.setBackground(gd);
                UiTokens.setDecorative(scrim);
                card.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(92), Gravity.BOTTOM));

                LinearLayout cap = new LinearLayout(ui.ctx);
                cap.setOrientation(LinearLayout.VERTICAL);
                cap.setGravity(Gravity.CENTER_HORIZONTAL);
                cap.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(12));
                TextView title = ui.makeLabel("Artist", 18, Color.WHITE, true);
                title.setGravity(Gravity.CENTER);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                TextView sub = ui.makeLabel("Albums", 12, Color.parseColor("#CFD7E3"), false);
                sub.setGravity(Gravity.CENTER);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                cap.addView(title);
                cap.addView(sub);
                card.addView(cap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

                FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ui.dp(220), ui.dp(260), Gravity.CENTER);
                carouselStage.addView(card, clp);
                slots.add(card);
                slotIvs.add(iv);
                slotTitleTvs.add(title);
                slotSubTvs.add(sub);
                slotInitTvs.add(initTv);
            }
        }

        private void attachCarouselTouch() {
            carouselStage.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, MotionEvent ev) {
                    if (artists.isEmpty()) return false;
                    int act = ev.getActionMasked();
                    float cardSpan = Math.max(120f, isPortrait ? ui.dp(180) : ui.dp(210));
                    if (act == MotionEvent.ACTION_DOWN) {
                        if (snapAnim != null) { snapAnim.cancel(); snapAnim = null; }
                        touchStartX = ev.getX();
                        touchStartY = ev.getY();
                        draggingCarousel = false;
                        return true;
                    } else if (act == MotionEvent.ACTION_MOVE) {
                        float dx = ev.getX() - touchStartX;
                        if (Math.abs(dx) > ui.dp(10)) draggingCarousel = true;
                        if (draggingCarousel) {
                            dragFrac = Math.max(-2.2f, Math.min(2.2f, dx / cardSpan));
                            while (dragFrac <= -0.55f && artists.size() > 1) {
                                selectedIdx = (selectedIdx + 1) % artists.size();
                                dragFrac += 1f;
                                touchStartX -= cardSpan;
                                bindCarouselData();
                            }
                            while (dragFrac >= 0.55f && artists.size() > 1) {
                                selectedIdx = (selectedIdx - 1 + artists.size()) % artists.size();
                                dragFrac -= 1f;
                                touchStartX += cardSpan;
                                bindCarouselData();
                            }
                            layoutCarouselCards(false);
                        }
                        return true;
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        float dx = ev.getX() - touchStartX;
                        float dy = ev.getY() - touchStartY;
                        if (!draggingCarousel && Math.abs(dx) < ui.dp(18) && Math.abs(dy) < ui.dp(18) && act == MotionEvent.ACTION_UP) {
                            handleCarouselTap(ev.getX());
                        } else {
                            animateDragFracToZero();
                        }
                        draggingCarousel = false;
                        return true;
                    }
                    return false;
                }
            });
        }

        private void animateDragFracToZero() {
            if (Math.abs(dragFrac) < 0.01f || ui.sync.isEffectiveEco() || ui.sync.isReducedMotion()) {
                dragFrac = 0f;
                layoutCarouselCards(false);
                return;
            }
            if (snapAnim != null) snapAnim.cancel();
            snapAnim = android.animation.ValueAnimator.ofFloat(dragFrac, 0f);
            snapAnim.setDuration(200L);
            snapAnim.setInterpolator(new DecelerateInterpolator());
            snapAnim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(android.animation.ValueAnimator a) {
                    dragFrac = (Float) a.getAnimatedValue();
                    layoutCarouselCards(false);
                }
            });
            snapAnim.start();
        }

        private void handleCarouselTap(float tapX) {
            if (artists.isEmpty()) return;
            float cx = carouselStage.getWidth() * 0.5f;
            float cardW = isPortrait ? ui.dp(190) : ui.dp(226);
            float rel = (tapX - cx) / cardW;
            if (Math.abs(rel) < 0.45f) {
                openSelectedArtistDetail();
            } else {
                int step = rel > 0 ? 1 : -1;
                if (artists.size() > 1) {
                    selectedIdx = (selectedIdx + step + artists.size()) % artists.size();
                    dragFrac = step * 0.55f;
                    bindCarouselData();
                    animateDragFracToZero();
                }
            }
        }

        private void seedFallbackArtists() {
            if (!artists.isEmpty()) return;
            String[][] seeds = {
                {"The Weeknd", "Starboy · R&B/Soul", "#C22539", "#D4891C"},
                {"Cheema Y & Gur Sidhu", "Area 51 · Punjabi", "#0F766E", "#0284C7"},
                {"Drake", "Care Package · Hip-Hop", "#1E3A8A", "#7C3AED"},
                {"Don Toliver", "Heaven Or Hell · Hip-Hop", "#B45309", "#15803D"},
                {"Lithe", "Lost In Euphoria · R&B", "#6D28D9", "#EC4899"},
                {"Travis Scott", "UTOPIA · Hip-Hop", "#BE123C", "#F43F5E"},
                {"The Neighbourhood", "Wiped Out! · Alternative", "#334155", "#64748B"},
                {"Charlie Puth", "Voicenotes · Pop", "#C22539", "#D4891C"},
                {"Rihanna", "ANTI · Pop", "#BE123C", "#F43F5E"},
                {"Wiz Khalifa", "Rolling Papers · Hip-Hop", "#B45309", "#15803D"},
                {"Taylor Swift", "1989 · Pop", "#6D28D9", "#EC4899"},
                {"Arijit Singh", "Essential Hits · Soundtrack", "#0F766E", "#0284C7"}
            };
            for (String[] s : seeds) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", s[0]);
                    o.put("subtitle", s[1]);
                    o.put("accent", s[2]);
                    o.put("secondary", s[3]);
                    artists.add(o);
                } catch (Exception ignored) {}
            }
        }

        private void bindCarouselData() {
            if (artists.isEmpty()) seedFallbackArtists();
            int n = artists.size();
            if (selectedIdx >= n) selectedIdx = 0;
            for (int s = 0; s < 5; s++) {
                int rel = s - 2;
                int aIdx = ((selectedIdx + rel) % n + n) % n;
                JSONObject artObj = artists.get(aIdx);
                final FrameLayout card = slots.get(s);
                final RoundedImageView iv = slotIvs.get(s);
                TextView title = slotTitleTvs.get(s);
                TextView sub = slotSubTvs.get(s);
                TextView initTv = slotInitTvs.get(s);

                String name = artObj.optString("name", "Artist");
                title.setText(name);
                sub.setText(artObj.optString("subtitle", "Apple Music"));
                initTv.setText(name.length() > 0 ? name.substring(0, 1).toUpperCase(Locale.US) : "A");

                final boolean isCenter = (rel == 0);
                final int slotColor = parseColorSafe(artObj.optString("accent"), Color.parseColor("#C22539"));
                final int secColor = parseColorSafe(artObj.optString("secondary"), Color.parseColor("#D4891C"));
                card.setTag(name);
                iv.setBitmap(null);
                final String artPath = artObj.optString("artworkPath", "");
                if (artPath.length() > 0) {
                    ui.sync.loadBitmapAsync(artPath, 260, 260, true, new SyncEngine.DataCallback<Bitmap>() {
                        @Override public void onResult(Bitmap bmp) {
                            if (bmp != null && name.equals(card.getTag())) {
                                iv.setBitmap(bmp);
                                if (isCenter && currentDetailArtist == null) {
                                    int[] pal = sampleAmbientPalette(bmp);
                                    auraBg.setPaletteColors(pal[0], pal[1]);
                                }
                            }
                        }
                    });
                }
                if (isCenter) {
                    auraBg.setPaletteColors(slotColor, secColor);
                }
            }
            layoutCarouselCards(true);
        }

        private void layoutCarouselCards(boolean reorderZ) {
            int w = carouselStage.getWidth(), h = carouselStage.getHeight();
            int cardW = isPortrait ? ui.dp(196) : Math.min(ui.dp(236), Math.max(ui.dp(170), w > 0 ? (int) (w * 0.25f) : ui.dp(220)));
            int cardH = isPortrait ? ui.dp(248) : Math.min(ui.dp(280), Math.max(ui.dp(200), h > 0 ? (int) (h * 0.86f) : ui.dp(260)));

            for (int i = 0; i < slots.size(); i++) {
                FrameLayout card = slots.get(i);
                ViewGroup.LayoutParams lp = card.getLayoutParams();
                if (lp != null && (lp.width != cardW || lp.height != cardH)) {
                    lp.width = cardW;
                    lp.height = cardH;
                    card.setLayoutParams(lp);
                }
                float rel = (i - 2) + dragFrac;
                float absR = Math.abs(rel);
                float tx = rel * cardW * 0.62f;
                float sc = Math.max(0.62f, 1.0f - absR * 0.16f);
                float rot = Math.max(-34f, Math.min(34f, -rel * 20f));
                float alpha = Math.max(0.35f, 1.0f - absR * 0.22f);
                card.setTranslationX(tx);
                card.setScaleX(sc);
                card.setScaleY(sc);
                card.setRotationY(rot);
                card.setAlpha(alpha);
            }
            if (reorderZ || lastOrderedCenter != selectedIdx) {
                lastOrderedCenter = selectedIdx;
                // Back to front: -2, +2, -1, +1, center(0)
                int[] order = {0, 4, 1, 3, 2};
                for (int idx : order) {
                    if (idx < slots.size()) slots.get(idx).bringToFront();
                }
            }
        }

        private int parseColorSafe(String hex, int fallback) {
            try {
                if (hex != null && hex.length() > 0) return Color.parseColor(hex);
            } catch (Throwable ignored) {}
            return fallback;
        }

        public boolean isTouchInsideCarousel(float rawX, float rawY) {
            if (isDetailOpen() || carouselStage == null || carouselStage.getVisibility() != View.VISIBLE) return false;
            int[] loc = new int[2];
            carouselStage.getLocationOnScreen(loc);
            return rawX >= loc[0] && rawX <= loc[0] + carouselStage.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + carouselStage.getHeight();
        }

        public boolean isDetailOpen() {
            return detailOverlay != null && detailOverlay.getVisibility() == View.VISIBLE;
        }

        public void closeDetail() {
            if (detailOverlay != null) {
                detailOverlay.setVisibility(View.GONE);
                currentDetailArtist = null;
            }
        }

        private void openSelectedArtistDetail() {
            if (artists.isEmpty()) return;
            final JSONObject art = artists.get(selectedIdx);
            currentDetailArtist = art;
            currentDetailAlbum = null;
            String name = art.optString("name", "Artist");
            detailArtistTv.setText(name);
            detailBackdropIv.setImageBitmap(null);
            detailArtIv.setBitmap(null);
            String heroArt = art.optString("artworkPath", "");
            if (heroArt.length() > 0) {
                ui.sync.loadBitmapAsync(heroArt, 320, 320, true, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) {
                        if (bmp != null && currentDetailArtist == art && currentDetailAlbum == null) {
                            detailArtIv.setBitmap(bmp);
                            detailBackdropIv.setImageBitmap(bmp);
                        }
                    }
                });
            }
            buildAlbumsStrip(art);

            detailOverlay.setVisibility(View.VISIBLE);
            detailOverlay.bringToFront();
            if (!ui.sync.isEffectiveEco() && !ui.sync.isReducedMotion()) {
                detailOverlay.setScaleX(0.92f);
                detailOverlay.setScaleY(0.92f);
                detailOverlay.setAlpha(0f);
                detailOverlay.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(240L).setInterpolator(new DecelerateInterpolator(1.6f)).start();
            } else {
                detailOverlay.setScaleX(1f);
                detailOverlay.setScaleY(1f);
                detailOverlay.setAlpha(1f);
            }
        }

        private void buildAlbumsStrip(JSONObject art) {
            albumsStrip.removeAllViews();
            JSONArray albums = art.optJSONArray("albums");
            if (albums == null || albums.length() == 0) {
                detailAlbumMetaTv.setText("Connect PC to load albums & songs");
                tracksHdrTv.setText("Tracks unavailable offline");
                tracksCol.removeAllViews();
                tracksCol.addView(new UiTokens.StateCard(
                    ui.ctx,
                    "No Cached Albums",
                    "Tap Refresh while connected to your PC to load albums and tracklists from Apple Music.",
                    "Refresh",
                    new View.OnClickListener() { @Override public void onClick(View v) { loadLibrary(true); } }
                ));
                final String artUrl = art.optString("appleUrl", "https://music.apple.com");
                playAlbumBtn.setText("\u25B6 Open Artist on Apple Music");
                playAlbumBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { ui.sync.openInAppleMusic(artUrl, detailArtistTv.getText().toString()); }
                });
                return;
            }
            for (int i = 0; i < albums.length(); i++) {
                final JSONObject alb = albums.optJSONObject(i);
                if (alb == null) continue;
                String lbl = alb.optString("title", "Album");
                String yr = alb.optString("year", "");
                if (yr.length() > 0) lbl = lbl + " (" + yr + ")";
                final Button chip = UiTokens.makeActionButton(
                    ui.ctx, lbl, i == 0 ? UiTokens.TEXT_PRIMARY : Color.parseColor("#2AFFFFFF"),
                    i == 0 ? UiTokens.BASE_INK : Color.WHITE, 12, "Select album " + alb.optString("title")
                );
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.rightMargin = ui.dp(8);
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        for (int c = 0; c < albumsStrip.getChildCount(); c++) {
                            View b = albumsStrip.getChildAt(c);
                            if (b instanceof Button) {
                                boolean sel = (b == chip);
                                b.setBackground(UiTokens.controlDrawable(ui.ctx, sel ? UiTokens.TEXT_PRIMARY : Color.parseColor("#2AFFFFFF"), Color.parseColor("#44FFFFFF"), UiTokens.HAIRLINE_14, 14));
                                ((Button) b).setTextColor(sel ? UiTokens.BASE_INK : Color.WHITE);
                            }
                        }
                        selectAlbumInDetail(alb);
                    }
                });
                albumsStrip.addView(chip, clp);
            }
            JSONObject first = albums.optJSONObject(0);
            if (first != null) selectAlbumInDetail(first);
        }

        private void selectAlbumInDetail(final JSONObject alb) {
            currentDetailAlbum = alb;
            final String cid = alb.optString("collectionId", "");
            final String albTitle = alb.optString("title", "Album");
            final String yr = alb.optString("year", "");
            final String albUrl = alb.optString("appleUrl", "");
            detailAlbumMetaTv.setText(albTitle + (yr.length() > 0 ? (" · " + yr) : ""));
            tracksHdrTv.setText("Songs · " + albTitle);
            playAlbumBtn.setText("\u25B6 Play Album on Apple Music");
            playAlbumBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.sync.openInAppleMusic(albUrl, albTitle); }
            });
            String artPath = alb.optString("artworkPath", "");
            if (artPath.length() > 0) {
                ui.sync.loadBitmapAsync(artPath, 320, 320, true, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) {
                        if (bmp != null && currentDetailAlbum == alb) {
                            detailArtIv.setBitmap(bmp);
                            detailBackdropIv.setImageBitmap(bmp);
                        }
                    }
                });
            }
            tracksCol.removeAllViews();
            tracksCol.addView(ui.makeLabel("Loading album tracks...", 14, Color.parseColor("#C2CEE0"), false));
            ui.sync.fetchAppleAlbumTracks(cid, false, new SyncEngine.DataCallback<JSONObject>() {
                @Override public void onResult(JSONObject res) {
                    if (currentDetailAlbum != alb) return;
                    tracksCol.removeAllViews();
                    JSONArray tracks = res != null ? res.optJSONArray("tracks") : null;
                    if (tracks == null || tracks.length() == 0) {
                        tracksCol.addView(new UiTokens.StateCard(ui.ctx, "Tracks Unavailable", "Open in Apple Music directly to browse this release.", "Play in Apple Music", new View.OnClickListener() {
                            @Override public void onClick(View v) { ui.sync.openInAppleMusic(albUrl, albTitle); }
                        }));
                        return;
                    }
                    tracksHdrTv.setText(albTitle + " · " + tracks.length() + " Songs");
                    for (int i = 0; i < tracks.length(); i++) {
                        final JSONObject tr = tracks.optJSONObject(i);
                        if (tr == null) continue;
                        final String tTitle = tr.optString("title", "Track");
                        final String tUrl = tr.optString("appleUrl", albUrl);
                        int num = tr.optInt("number", i + 1);
                        int dur = tr.optInt("durationSec", 0);

                        LinearLayout row = new LinearLayout(ui.ctx);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(ui.dp(12), ui.dp(8), ui.dp(10), ui.dp(8));
                        row.setBackground(UiTokens.surface(Color.parseColor("#441C2540"), Color.parseColor("#550C1222"), Color.parseColor("#22FFFFFF"), ui.dp(14), ui.dp(1)));
                        UiTokens.enforceTouchTarget(ui.ctx, row, 48, 52);
                        UiTokens.makeFocusable(row);

                        TextView numTv = ui.makeLabel(num < 10 ? ("0" + num) : String.valueOf(num), 13, Color.parseColor("#8CA0BE"), true);
                        numTv.setMinWidth(ui.dp(28));
                        row.addView(numTv);

                        LinearLayout tMid = new LinearLayout(ui.ctx);
                        tMid.setOrientation(LinearLayout.VERTICAL);
                        tMid.setPadding(ui.dp(8), 0, ui.dp(8), 0);
                        TextView nameTv = ui.makeLabel(tTitle, 15, Color.WHITE, true);
                        nameTv.setSingleLine(true);
                        nameTv.setEllipsize(TextUtils.TruncateAt.END);
                        TextView durTv = ui.makeLabel(dur > 0 ? fmtSec(dur) : "Song", 12, Color.parseColor("#9FB0C8"), false);
                        tMid.addView(nameTv);
                        tMid.addView(durTv);
                        row.addView(tMid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        Button playSong = UiTokens.makeActionButton(ui.ctx, "\u25B6 Play", Color.parseColor("#32FA233B"), Color.WHITE, 12, "Play " + tTitle + " in Apple Music");
                        View.OnClickListener playClick = new View.OnClickListener() {
                            @Override public void onClick(View v) { ui.sync.openInAppleMusic(tUrl, tTitle); }
                        };
                        row.setOnClickListener(playClick);
                        playSong.setOnClickListener(playClick);
                        row.addView(playSong);

                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        rlp.bottomMargin = ui.dp(8);
                        tracksCol.addView(row, rlp);
                    }
                }
            });
        }

        private void removeCurrentArtist() {
            if (currentDetailArtist == null) return;
            final String name = currentDetailArtist.optString("name", "");
            if (name.length() == 0) return;
            ui.sync.updateFavoriteArtists("remove", name, new SyncEngine.DataCallback<JSONObject>() {
                @Override public void onResult(JSONObject res) {
                    closeDetail();
                    loadLibrary(false);
                }
            });
        }

        private void openAddArtistDialog() {
            LinearLayout wrap = new LinearLayout(ui.ctx);
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(8));

            LinearLayout sRow = new LinearLayout(ui.ctx);
            sRow.setOrientation(LinearLayout.HORIZONTAL);
            sRow.setGravity(Gravity.CENTER_VERTICAL);
            final EditText qEt = new EditText(ui.ctx);
            qEt.setHint("Artist name (e.g. Drake, Coldplay)");
            qEt.setSingleLine(true);
            Button goBtn = UiTokens.makeActionButton(ui.ctx, "Search", UiTokens.CYAN, UiTokens.BASE_INK, 14, "Search artists and albums");
            sRow.addView(qEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            sRow.addView(goBtn);
            wrap.addView(sRow);

            ScrollView sv = new ScrollView(ui.ctx);
            final LinearLayout resCol = new LinearLayout(ui.ctx);
            resCol.setOrientation(LinearLayout.VERTICAL);
            resCol.setPadding(0, ui.dp(10), 0, 0);
            sv.addView(resCol);
            wrap.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(240)));

            goBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    final String q = qEt.getText().toString().trim();
                    if (q.length() == 0) return;
                    resCol.removeAllViews();
                    resCol.addView(ui.makeLabel("Searching Apple Music...", 13, Color.GRAY, false));
                    ui.sync.searchAppleCatalog(q, new SyncEngine.DataCallback<JSONObject>() {
                        @Override public void onResult(JSONObject res) {
                            resCol.removeAllViews();
                            JSONArray items = res != null ? res.optJSONArray("items") : null;
                            if (items == null || items.length() == 0) {
                                resCol.addView(ui.makeLabel("No search results found. Tap Add Directly below.", 13, Color.GRAY, false));
                                return;
                            }
                            for (int i = 0; i < items.length(); i++) {
                                JSONObject it = items.optJSONObject(i);
                                if (it == null) continue;
                                final String artist = it.optString("artist", "");
                                final String album = it.optString("title", "");
                                LinearLayout r = new LinearLayout(ui.ctx);
                                r.setGravity(Gravity.CENTER_VERTICAL);
                                r.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
                                LinearLayout tc = new LinearLayout(ui.ctx);
                                tc.setOrientation(LinearLayout.VERTICAL);
                                TextView t1 = new TextView(ui.ctx);
                                t1.setText(artist);
                                t1.setTypeface(Typeface.DEFAULT_BOLD);
                                TextView t2 = new TextView(ui.ctx);
                                t2.setText(album);
                                tc.addView(t1);
                                tc.addView(t2);
                                r.addView(tc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                                Button addOne = UiTokens.makeActionButton(ui.ctx, "+ Add", UiTokens.MINT, UiTokens.BASE_INK, 12, "Add " + artist);
                                addOne.setOnClickListener(new View.OnClickListener() {
                                    @Override public void onClick(View vv) {
                                        ui.dismissActiveDialog();
                                        ui.sync.updateFavoriteArtists("add", artist, new SyncEngine.DataCallback<JSONObject>() {
                                            @Override public void onResult(JSONObject rj) { loadLibrary(false); }
                                        });
                                    }
                                });
                                r.addView(addOne);
                                resCol.addView(r);
                            }
                        }
                    });
                }
            });

            ui.showTrackedDialog(new android.app.AlertDialog.Builder(ui.ctx)
                .setTitle("Add Favorite Artist")
                .setView(wrap)
                .setPositiveButton("Add Typed Name", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        String name = qEt.getText().toString().trim();
                        if (name.length() > 0) {
                            ui.sync.updateFavoriteArtists("add", name, new SyncEngine.DataCallback<JSONObject>() {
                                @Override public void onResult(JSONObject res) { loadLibrary(false); }
                            });
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .create());
        }

        private void applyDetailResponsiveLayout() {
            if (isPortrait) {
                detailSplit.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lLp.bottomMargin = ui.dp(12);
                detailLeftCol.setLayoutParams(lLp);
                detailRightCol.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            } else {
                detailSplit.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.44f);
                lLp.rightMargin = ui.dp(16);
                detailLeftCol.setLayoutParams(lLp);
                detailRightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.56f));
            }
        }

        private void sendMedia(String act) {
            if (!ui.sync.isConnected()) {
                ui.nav.onShowPairDialog();
                return;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("kind", "media");
                o.put("action", act);
                ui.sync.sendControl(o);
            } catch (Exception ignored) {}
        }

        public void setActive(boolean on) {
            if (auraBg != null) auraBg.setActive(on);
            if (on) {
                refresh();
                if (!loadedOnce) loadLibrary(false);
            }
        }

        public void loadLibrary(final boolean force) {
            loadedOnce = true;
            final String prevName = (force && !artists.isEmpty() && selectedIdx < artists.size())
                ? artists.get(selectedIdx).optString("name", "") : "";
            ui.sync.fetchAppleLibrary(force, new SyncEngine.DataCallback<JSONObject>() {
                @Override public void onResult(JSONObject res) {
                    if (res == null) return;
                    JSONArray arr = res.optJSONArray("artists");
                    if (arr != null && arr.length() > 0) {
                        artists.clear();
                        int nextSel = 0;
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o != null) {
                                if (prevName.length() > 0 && prevName.equalsIgnoreCase(o.optString("name", ""))) {
                                    nextSel = artists.size();
                                }
                                artists.add(o);
                            }
                        }
                        selectedIdx = nextSel;
                        bindCarouselData();
                    }
                }
            });
        }

        public void refresh() {
            boolean online = ui.sync.isConnected();
            boolean hasTrack = online && ui.sync.mediaAvailable && !"Nothing playing".equals(ui.sync.mediaTitle);
            setIfDiff(miniTrackTv, hasTrack ? ui.sync.mediaTitle : (online ? "Apple Music Ready" : "PC Offline"));
            setIfDiff(miniArtistTv, hasTrack ? (ui.sync.mediaArtist.length() > 0 ? ui.sync.mediaArtist : "Playing on PC") : "Pick an artist to play");
            miniPlayGlyph.setGlyph(online && "Playing".equals(ui.sync.mediaStatus) ? GlyphView.PAUSE : GlyphView.PLAY, Color.WHITE);
            if (online && ui.sync.mediaArtId != null && ui.sync.mediaArtId.length() > 0 && !ui.sync.mediaArtId.equals(loadedMiniArtId)) {
                final String reqId = ui.sync.mediaArtId;
                loadedMiniArtId = reqId;
                ui.sync.loadBitmapAsync("/api/media/art?id=" + reqId, 96, 96, true, new SyncEngine.DataCallback<Bitmap>() {
                    @Override public void onResult(Bitmap bmp) {
                        if (bmp != null && reqId.equals(loadedMiniArtId)) {
                            miniArtIv.setBitmap(bmp);
                            miniArtIv.setVisibility(View.VISIBLE);
                            miniFallback.setVisibility(View.GONE);
                        }
                    }
                });
            } else if (!hasTrack) {
                loadedMiniArtId = "";
                miniArtIv.setVisibility(View.GONE);
                miniFallback.setVisibility(View.VISIBLE);
            }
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
    // 4. APPS & STREAM DECK PANEL (Responsive Grid + Separated System Macros)
    // =========================================================================
    public static final class AppsPanel {
        public final FrameLayout root;
        private final LinearLayout contentCol, gridWrap, macrosRow;
        private final ScrollView scroller;
        private final AmbientGlowView matrixBg;
        private final DashboardViews ui;
        private final UiTokens.StatusBadge connBadge;
        private final List<LinearLayout> cellViews = new ArrayList<LinearLayout>();
        private final List<TextView> cellHintViews = new ArrayList<TextView>();
        private int lastCols = -1;

        private static final String[][] APPS = {
            {"Browser", "browser"}, {"Files", "files"}, {"ChatGPT", "chatgpt"},
            {"Antigravity", "antigravity"}, {"GitHub", "github"}, {"Gemini", "gemini"},
            {"Claude", "claude"}, {"YouTube", "youtube"}, {"Elivate.in", "elivate"},
            {"PC Settings", "windows_settings"}, {"Calculator", "calculator"},
            {"Apple Music", "applemusic"}, {"Spotify", "spotify"}, {"Notepad", "notepad"},
            {"Snip Screen", "screenshot"}
        };
        private static final String[][] MACROS = {
            {"Desktop", "show_desktop"}, {"Task View", "task_view"},
            {"Mic Mute", "mic_mute"}, {"PC Mute", "media_mute"}, {"Lock PC", "lock_screen"}
        };

        public AppsPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    if (w > 0 && h > 0) {
                        post(new Runnable() {
                            @Override public void run() { rebuildAppsGridIfNeeded(); }
                        });
                    }
                }
            };
            root.setBackgroundColor(UiTokens.BASE_INK);

            matrixBg = new AmbientGlowView(ui.ctx, ui.sync, AmbientGlowView.MODE_MATRIX);
            root.addView(matrixBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            scroller = new ScrollView(ui.ctx);
            scroller.setFillViewport(true);
            contentCol = new LinearLayout(ui.ctx);
            contentCol.setOrientation(LinearLayout.VERTICAL);
            contentCol.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            LinearLayout hdrRow = new LinearLayout(ui.ctx);
            hdrRow.setGravity(Gravity.CENTER_VERTICAL);
            hdrRow.setPadding(0, 0, 0, ui.dp(10));
            hdrRow.addView(ui.makeLabel("Apps & Stream Deck", 22, UiTokens.TEXT_PRIMARY, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            connBadge = new UiTokens.StatusBadge(ui.ctx);
            hdrRow.addView(connBadge);
            contentCol.addView(hdrRow);

            gridWrap = new LinearLayout(ui.ctx);
            gridWrap.setOrientation(LinearLayout.VERTICAL);
            contentCol.addView(gridWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Explicitly separated System Macros section
            LinearLayout macroCard = new LinearLayout(ui.ctx);
            macroCard.setOrientation(LinearLayout.VERTICAL);
            macroCard.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            macroCard.setBackground(UiTokens.nocturneCard(ui.ctx, 20));
            LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mcLp.topMargin = ui.dp(12);

            macroCard.addView(ui.makeLabel("System Macros · Windows PC", 13, UiTokens.TEXT_SECONDARY, true));
            macrosRow = new LinearLayout(ui.ctx);
            macrosRow.setGravity(Gravity.LEFT);
            macrosRow.setPadding(0, ui.dp(8), 0, 0);
            for (final String[] m : MACROS) {
                final boolean isLock = "lock_screen".equals(m[1]);
                Button b = UiTokens.makeActionButton(
                    ui.ctx,
                    m[0],
                    isLock ? Color.parseColor("#3B1418") : UiTokens.GRAPHITE,
                    isLock ? UiTokens.CORAL : UiTokens.TEXT_PRIMARY,
                    14,
                    m[0] + " Windows system macro"
                );
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (isLock) confirmAndLock(m[0], m[1]);
                        else fireShortcut(m[0], m[1]);
                    }
                });
                LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mp.rightMargin = ui.dp(8);
                macrosRow.addView(b, mp);
            }
            macroCard.addView(wrapScrollRow(ui.ctx, macrosRow));
            contentCol.addView(macroCard, mcLp);

            TextView byline = ui.makeLabel("© 2026 Dhruv Aggarwal · All rights reserved", 12, UiTokens.TEXT_TERTIARY, false);
            byline.setGravity(Gravity.CENTER);
            byline.setPadding(0, ui.dp(10), 0, 0);
            contentCol.addView(byline);

            scroller.addView(contentCol);
            root.addView(scroller, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            rebuildAppsGridIfNeeded();
        }

        public void onOrientationChanged() {
            lastCols = -1;
            rebuildAppsGridIfNeeded();
        }

        private void rebuildAppsGridIfNeeded() {
            int wDp = ui.ctx.getResources().getConfiguration().screenWidthDp;
            int hDp = ui.ctx.getResources().getConfiguration().screenHeightDp;
            float fScale = ui.ctx.getResources().getConfiguration().fontScale;
            int cols = ClockMetrics.appsGridColumns(wDp > 0 ? wDp : 1024, hDp > 0 ? hDp : 600, fScale > 0 ? fScale : 1f);
            if (cols == lastCols && !cellViews.isEmpty()) return;
            lastCols = cols;

            gridWrap.removeAllViews();
            cellViews.clear();
            cellHintViews.clear();

            LinearLayout row = null;
            for (int i = 0; i < APPS.length; i++) {
                int col = i % cols;
                if (col == 0) {
                    row = new LinearLayout(ui.ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = ui.dp(8);
                    gridWrap.addView(row, rlp);
                }
                final String[] it = APPS[i];
                LinearLayout cell = new LinearLayout(ui.ctx);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                cell.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10));
                cell.setBackground(UiTokens.controlDrawable(ui.ctx, UiTokens.RAISED_INK, UiTokens.GRAPHITE, UiTokens.HAIRLINE_10, 18));
                UiTokens.enforceTouchTarget(ui.ctx, cell, 48, 48);
                UiTokens.makeFocusable(cell);
                cell.setContentDescription("Launch " + it[0] + " on Windows PC");

                AppLogoView logo = new AppLogoView(ui.ctx, it[1]);
                UiTokens.setDecorative(logo);
                cell.addView(logo, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));

                TextView lbl = ui.makeLabel(it[0], 12f, UiTokens.TEXT_PRIMARY, true);
                lbl.setGravity(Gravity.CENTER);
                lbl.setSingleLine(true);
                lbl.setEllipsize(TextUtils.TruncateAt.END);
                lbl.setPadding(0, ui.dp(6), 0, 0);
                cell.addView(lbl);

                TextView reqTv = ui.makeLabel("Requires PC", 12f, UiTokens.GOLD, false);
                reqTv.setGravity(Gravity.CENTER);
                reqTv.setSingleLine(true);
                cell.addView(reqTv);

                cell.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { fireShortcut(it[0], it[1]); }
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col < cols - 1) clp.rightMargin = ui.dp(8);
                row.addView(cell, clp);
                cellViews.add(cell);
                cellHintViews.add(reqTv);
            }
            if (row != null && APPS.length % cols != 0) {
                int rem = cols - (APPS.length % cols);
                for (int r = 0; r < rem; r++) {
                    row.addView(new View(ui.ctx), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
            }
            refresh();
        }

        private void confirmAndLock(final String label, final String id) {
            if (!ui.sync.isConnected()) {
                fireShortcut(label, id);
                return;
            }
            ui.showTrackedDialog(new android.app.AlertDialog.Builder(ui.ctx)
                .setTitle("Lock Windows PC?")
                .setMessage("This will immediately lock your Windows desktop session.")
                .setPositiveButton("Lock PC", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { fireShortcut(label, id); }
                })
                .setNegativeButton("Cancel", null)
                .create());
        }

        public void setActive(boolean on) {
            if (matrixBg != null) matrixBg.setActive(on);
        }

        private void fireShortcut(final String label, String id) {
            if (!ui.sync.isConnected()) {
                Toast.makeText(ui.ctx, label + " requires an active Windows companion connection.", Toast.LENGTH_LONG).show();
                ui.nav.onShowPairDialog();
                return;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("kind", "shortcut");
                o.put("id", id);
                Toast.makeText(ui.ctx, "Sending " + label + "...", Toast.LENGTH_SHORT).show();
                ui.sync.sendControl(o, new SyncEngine.ControlCallback() {
                    @Override public void onResult(boolean ok, String message) {
                        Toast.makeText(ui.ctx, ok ? (label + ": " + message) : (label + " failed: " + message), Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception ignored) {}
        }

        public void refresh() {
            boolean online = ui.sync.isConnected();
            if (online) {
                connBadge.setSyncState("Ready · " + ui.sync.getPcHostname(), UiTokens.MINT, "\u25CF");
            } else {
                connBadge.setSyncState("Requires PC · Offline", UiTokens.GOLD, "\u25CB");
            }
            for (int i = 0; i < cellViews.size(); i++) {
                cellViews.get(i).setAlpha(online ? 1f : 0.52f);
                cellHintViews.get(i).setVisibility(online ? View.GONE : View.VISIBLE);
            }
            for (int i = 0; i < macrosRow.getChildCount(); i++) {
                macrosRow.getChildAt(i).setAlpha(online ? 1f : 0.52f);
            }
        }
    }

    // =========================================================================
    // 5. CALM EMERALD FOCUS TAB (Deadline-based, Landscape Split / Portrait Stack)
    // =========================================================================
    public static final class FocusPanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final MintOrbitView orbitBg;
        private final LinearLayout centerCol;
        private final ScrollView portraitScroll;
        private final TextView timerTv, stateTv, sessionLabelTv, endTimeTv, progressMetaTv;
        private final UiTokens.StatusBadge syncBadge;
        private final FocusProgressView progBar;
        private final LinearLayout focusConflictRow;
        private final Button startBtn;
        private final List<Button> presetBtns = new ArrayList<Button>();
        private final long[] PRESET_MINS = {25, 50, 5, 15};
        private final SimpleDateFormat endTimeFmt = new SimpleDateFormat("h:mm a", Locale.US);
        private final Date tmpEndDate = new Date();
        private final Handler timerHandler = new Handler(Looper.getMainLooper());
        private boolean activeScreen = false;
        private boolean isPortrait = false;
        private boolean announcedDone = false;

        private final Runnable tick = new Runnable() {
            @Override public void run() {
                if (!activeScreen) return;
                updateTimerDisplay();
                if (ui.sync.focusEndMs > System.currentTimeMillis()) {
                    timerHandler.postDelayed(this, ui.sync.isEffectiveEco() ? 1000L : 500L);
                }
            }
        };

        public FocusPanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = ClockMetrics.isPortrait(w, h);
                    if (p != isPortrait) {
                        isPortrait = p;
                        post(new Runnable() {
                            @Override public void run() { applyResponsiveLayout(); }
                        });
                    }
                }
            };
            orbitBg = new MintOrbitView(ui.ctx, ui.sync);
            root.addView(orbitBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            portraitScroll = new ScrollView(ui.ctx);
            portraitScroll.setFillViewport(true);
            portraitScroll.setVerticalScrollBarEnabled(false);

            centerCol = new LinearLayout(ui.ctx);
            centerCol.setOrientation(LinearLayout.VERTICAL);
            centerCol.setGravity(Gravity.CENTER);
            centerCol.setPadding(ui.dp(24), ui.dp(14), ui.dp(24), ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            // Top centered metadata pills: Session Label + Sync State + Target End Time
            LinearLayout topMetaRow = new LinearLayout(ui.ctx);
            topMetaRow.setOrientation(LinearLayout.HORIZONTAL);
            topMetaRow.setGravity(Gravity.CENTER);

            sessionLabelTv = ui.makeLabel(ui.sync.focusLabel + " \u270E", 14, UiTokens.MINT, true);
            sessionLabelTv.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
            sessionLabelTv.setBackground(UiTokens.surface(Color.parseColor("#B411151D"), Color.parseColor("#B407090E"), Color.argb(72, 101, 230, 180), ui.dp(999), ui.dp(1)));
            UiTokens.enforceTouchTarget(ui.ctx, sessionLabelTv, 48, 48);
            UiTokens.makeFocusable(sessionLabelTv);
            sessionLabelTv.setContentDescription("Focus session label: " + ui.sync.focusLabel + ". Tap to edit.");
            sessionLabelTv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { promptEditSessionLabel(); }
            });

            syncBadge = new UiTokens.StatusBadge(ui.ctx);

            endTimeTv = ui.makeLabel("Ends --:--", 12, UiTokens.CYAN, true);
            endTimeTv.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
            endTimeTv.setBackground(UiTokens.surface(Color.parseColor("#B411151D"), Color.parseColor("#B407090E"), Color.argb(64, 100, 216, 255), ui.dp(999), ui.dp(1)));
            endTimeTv.setVisibility(View.GONE);

            LinearLayout.LayoutParams badgeGap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeGap.rightMargin = ui.dp(8);
            topMetaRow.addView(sessionLabelTv, badgeGap);
            topMetaRow.addView(syncBadge, badgeGap);
            topMetaRow.addView(endTimeTv);
            centerCol.addView(wrapScrollRow(ui.ctx, topMetaRow), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            stateTv = ui.makeLabel("Ready when you are", 16, Color.parseColor("#9DECD0"), false);
            stateTv.setGravity(Gravity.CENTER);
            stateTv.setPadding(0, ui.dp(10), 0, 0);
            centerCol.addView(stateTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            timerTv = ui.makeLabel("25:00", 86, Color.WHITE, true);
            UiTokens.applyTabular(timerTv);
            timerTv.setSingleLine(true);
            timerTv.setGravity(Gravity.CENTER);
            timerTv.setShadowLayer(12f, 0f, 3f, Color.argb(145, 0, 0, 0));
            if (Build.VERSION.SDK_INT >= 21) Api21Compat.setLetterSpacing(timerTv, -0.04f);
            timerTv.setPadding(0, ui.dp(2), 0, ui.dp(4));
            centerCol.addView(timerTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            progBar = new FocusProgressView(ui.ctx);
            UiTokens.setDecorative(progBar);
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(ui.dp(380), ui.dp(10));
            ptLp.gravity = Gravity.CENTER_HORIZONTAL;
            ptLp.bottomMargin = ui.dp(6);
            centerCol.addView(progBar, ptLp);

            progressMetaTv = ui.makeLabel("25 min goal · 100% remaining", 12, UiTokens.TEXT_SECONDARY, false);
            progressMetaTv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams pmLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pmLp.bottomMargin = ui.dp(14);
            centerCol.addView(progressMetaTv, pmLp);

            // Centered single-row presets (+5m quick boost alongside standard presets)
            LinearLayout preRow = new LinearLayout(ui.ctx);
            preRow.setOrientation(LinearLayout.HORIZONTAL);
            preRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pp.leftMargin = ui.dp(5);
            pp.rightMargin = ui.dp(5);
            for (int i = 0; i < PRESET_MINS.length; i++) {
                final long m = PRESET_MINS[i];
                Button b = UiTokens.makeActionButton(ui.ctx, m + "m", Color.parseColor("#2A5EF7C5"), Color.WHITE, 999, m + " minute focus preset");
                b.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setPreset(m * 60); } });
                preRow.addView(b, pp);
                presetBtns.add(b);
            }
            Button plus5Btn = UiTokens.makeActionButton(ui.ctx, "+5m", Color.parseColor("#22FFFFFF"), UiTokens.MINT, 999, "Add 5 minutes");
            plus5Btn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { extendByMinutes(5); } });
            preRow.addView(plus5Btn, pp);
            centerCol.addView(wrapScrollRow(ui.ctx, preRow), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout goRow = new LinearLayout(ui.ctx);
            goRow.setOrientation(LinearLayout.HORIZONTAL);
            goRow.setGravity(Gravity.CENTER);
            goRow.setPadding(0, ui.dp(14), 0, 0);
            startBtn = UiTokens.makeActionButton(ui.ctx, "Start", Color.parseColor("#5EF7C5"), Color.parseColor("#041910"), 999, "Start or pause focus session");
            startBtn.setMinimumWidth(ui.dp(144));
            Button rstBtn = UiTokens.makeActionButton(ui.ctx, "Reset", Color.parseColor("#26FFFFFF"), Color.WHITE, 999, "Reset focus timer");
            startBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleTimer(); } });
            rstBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setPreset(ui.sync.focusDuration > 0 ? ui.sync.focusDuration : 1500); } });
            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gp.leftMargin = ui.dp(6);
            gp.rightMargin = ui.dp(6);
            goRow.addView(startBtn, gp);
            goRow.addView(rstBtn, gp);
            centerCol.addView(goRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            focusConflictRow = new LinearLayout(ui.ctx);
            focusConflictRow.setOrientation(LinearLayout.HORIZONTAL);
            focusConflictRow.setGravity(Gravity.CENTER);
            focusConflictRow.setPadding(0, ui.dp(10), 0, 0);
            focusConflictRow.setVisibility(View.GONE);
            Button fKeepTab = UiTokens.makeActionButton(ui.ctx, "Keep Tablet", UiTokens.CYAN, UiTokens.BASE_INK, 999, "Keep tablet timer state");
            Button fKeepPc = UiTokens.makeActionButton(ui.ctx, "Keep PC", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 999, "Use PC timer state");
            fKeepTab.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.sync.resolveConflictKeepTablet(OutboxStore.DOC_FOCUS);
                    updateTimerDisplay();
                }
            });
            fKeepPc.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.sync.resolveConflictKeepPc(OutboxStore.DOC_FOCUS);
                    updateTimerDisplay();
                }
            });
            focusConflictRow.addView(fKeepTab, gp);
            focusConflictRow.addView(fKeepPc, gp);
            centerCol.addView(focusConflictRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            portraitScroll.addView(centerCol, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(portraitScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            applyResponsiveLayout();
        }

        private void promptEditSessionLabel() {
            final EditText et = new EditText(ui.ctx);
            et.setText(ui.sync.focusLabel);
            et.setSingleLine(true);
            ui.showTrackedDialog(new android.app.AlertDialog.Builder(ui.ctx)
                .setTitle("Focus Session Label")
                .setView(et)
                .setPositiveButton("Save", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        ui.sync.setFocusLabel(et.getText().toString());
                        updateTimerDisplay();
                    }
                })
                .setNegativeButton("Cancel", null)
                .create());
        }

        public void onOrientationChanged() {
            isPortrait = ui.ctx.getResources().getConfiguration().screenHeightDp > ui.ctx.getResources().getConfiguration().screenWidthDp;
            applyResponsiveLayout();
        }

        private void applyResponsiveLayout() {
            timerTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isPortrait ? 68 : 86);
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(ui.dp(isPortrait ? 280 : 380), ui.dp(10));
            ptLp.gravity = Gravity.CENTER_HORIZONTAL;
            ptLp.bottomMargin = ui.dp(6);
            progBar.setLayoutParams(ptLp);
        }

        private void refreshPresetStyles() {
            long durMins = Math.round(ui.sync.focusDuration / 60.0);
            for (int i = 0; i < presetBtns.size() && i < PRESET_MINS.length; i++) {
                boolean active = PRESET_MINS[i] == durMins;
                Button b = presetBtns.get(i);
                b.setBackground(UiTokens.controlDrawable(
                    ui.ctx,
                    active ? Color.parseColor("#545EF7C5") : Color.parseColor("#221C352B"),
                    Color.parseColor("#665EF7C5"),
                    active ? UiTokens.MINT : Color.argb(56, 94, 247, 197),
                    999
                ));
                b.setTextColor(active ? UiTokens.MINT : Color.WHITE);
            }
        }

        private void extendByMinutes(long mins) {
            announcedDone = false;
            long addSec = mins * 60L;
            long dur = (ui.sync.focusDuration > 0 ? ui.sync.focusDuration : 1500) + addSec;
            if (ui.sync.focusEndMs > System.currentTimeMillis()) {
                long rem = Math.max(1, (ui.sync.focusEndMs - System.currentTimeMillis() + 999L) / 1000L) + addSec;
                ui.sync.saveFocusRemote(dur, rem, System.currentTimeMillis() + rem * 1000L);
            } else {
                long left = (ui.sync.focusLeft > 0 ? ui.sync.focusLeft : 0L) + addSec;
                ui.sync.saveFocusRemote(dur, left, 0L);
            }
            updateTimerDisplay();
        }

        private void toggleTimer() {
            long dur = ui.sync.focusDuration > 0 ? ui.sync.focusDuration : 1500;
            announcedDone = false;
            if (ui.sync.focusEndMs > System.currentTimeMillis()) {
                long rem = Math.max(1, (ui.sync.focusEndMs - System.currentTimeMillis() + 999L) / 1000L);
                ui.sync.saveFocusRemote(dur, rem, 0L);
                timerHandler.removeCallbacks(tick);
            } else {
                long left = ui.sync.focusLeft > 0 ? ui.sync.focusLeft : dur;
                ui.sync.saveFocusRemote(dur, left, System.currentTimeMillis() + left * 1000L);
                if (activeScreen) {
                    timerHandler.removeCallbacks(tick);
                    timerHandler.post(tick);
                }
            }
            updateTimerDisplay();
        }

        private void setPreset(long sec) {
            announcedDone = false;
            timerHandler.removeCallbacks(tick);
            ui.sync.saveFocusRemote(sec, sec, 0L);
            updateTimerDisplay();
        }

        private void playSoftCompletionCue() {
            try {
                final android.media.ToneGenerator tg = new android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 45);
                tg.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 260);
                timerHandler.postDelayed(new Runnable() {
                    @Override public void run() {
                        try { tg.release(); } catch (Throwable ignored) {}
                    }
                }, 400L);
            } catch (Throwable ignored) {}
        }

        public void updateTimerDisplay() {
            long dur = Math.max(1, ui.sync.focusDuration);
            long left = ui.sync.focusLeft;
            boolean running = ui.sync.focusEndMs > 0;
            if (running) {
                left = Math.max(0, (ui.sync.focusEndMs - System.currentTimeMillis() + 999L) / 1000L);
                if (left == 0) {
                    stateTv.setText("Focus complete!");
                    startBtn.setText("Start");
                    endTimeTv.setVisibility(View.GONE);
                    timerHandler.removeCallbacks(tick);
                    if (!announcedDone) {
                        announcedDone = true;
                        UiTokens.announce(root, "Focus session complete");
                        playSoftCompletionCue();
                    }
                    ui.sync.saveFocusRemote(dur, 0, 0L);
                } else {
                    stateTv.setText("Focus session active");
                    startBtn.setText("Pause");
                    tmpEndDate.setTime(ui.sync.focusEndMs);
                    setIfDiff(endTimeTv, "Ends " + endTimeFmt.format(tmpEndDate));
                    endTimeTv.setVisibility(View.VISIBLE);
                }
            } else {
                stateTv.setText(left == 0 ? "Focus complete!" : "Ready when you are");
                startBtn.setText("Start");
                endTimeTv.setVisibility(View.GONE);
            }
            setIfDiff(sessionLabelTv, ui.sync.focusLabel + " \u270E");
            sessionLabelTv.setContentDescription("Focus session label: " + ui.sync.focusLabel + ". Tap to edit.");
            setIfDiff(timerTv, fmtSec(left));
            progBar.setProgressFrac((float) left / (float) dur);
            int pctLeft = Math.max(0, Math.min(100, Math.round((left * 100f) / dur)));
            long elapsedMin = Math.max(0L, (dur - left) / 60L);
            String metaStr = running
                ? (elapsedMin + "m elapsed · " + pctLeft + "% remaining")
                : (Math.round(dur / 60.0) + " min goal · " + pctLeft + "% remaining");
            setIfDiff(progressMetaTv, metaStr);
            refreshPresetStyles();
            if (orbitBg != null) orbitBg.setIntense(running && left > 0);

            String docSt = ui.sync.getDocumentSyncStatus(OutboxStore.DOC_FOCUS);
            boolean hasConflict = "Conflict".equals(docSt);
            focusConflictRow.setVisibility(hasConflict ? View.VISIBLE : View.GONE);
            int stCol = "Synced".equals(docSt) ? UiTokens.MINT : ("Syncing".equals(docSt) ? UiTokens.CYAN : (hasConflict ? UiTokens.CORAL : UiTokens.GOLD));
            syncBadge.setSyncState("Focus · " + docSt, stCol, hasConflict ? "!" : ("Synced".equals(docSt) ? "\u2713" : "\u25CC"));
        }

        public void setActive(boolean on) {
            activeScreen = on;
            timerHandler.removeCallbacks(tick);
            if (orbitBg != null) orbitBg.setActive(on);
            if (on) {
                updateTimerDisplay();
                if (ui.sync.focusEndMs > System.currentTimeMillis()) {
                    timerHandler.post(tick);
                }
            }
        }
    }

    // =========================================================================
    // 6. DEDICATED NOTES & CHECKLIST TAB (Debounced Outbox, Conflict & Undo)
    // =========================================================================
    public static final class NotesPanel {
        public final LinearLayout root;
        private final DashboardViews ui;
        private final EditText noteEt, todoEt;
        private final LinearLayout editorListSplit, notePane, todoWrap, todoList, tabsRow, conflictBanner, undoBanner;
        private final Button bNote, bList, undoBtn, keepTabBtn, keepPcBtn, mergeBtn;
        private final TextView charCountTv, conflictMsgTv, undoMsgTv;
        private final UiTokens.StatusBadge statusBadge;
        private final Handler debounceHandler = new Handler(Looper.getMainLooper());
        private boolean suppress = false;
        private boolean pendingNoteSave = false;
        private boolean splitLandscape = false;
        private boolean showingNotesTab = true;
        private String lastDeletedItemJson = "";
        private int lastDeletedIdx = -1;

        private final Runnable debouncedNoteSave = new Runnable() {
            @Override public void run() {
                pendingNoteSave = false;
                String txt = noteEt.getText().toString();
                if (txt.length() > 2000) txt = txt.substring(0, 2000);
                ui.sync.saveNoteRemote(txt);
                updateStatusHeader();
            }
        };

        public void flushPendingSave() {
            debounceHandler.removeCallbacks(debouncedNoteSave);
            if (!pendingNoteSave) return;
            pendingNoteSave = false;
            String txt = noteEt.getText().toString();
            if (txt.length() > 2000) txt = txt.substring(0, 2000);
            ui.sync.saveNoteRemote(txt);
            updateStatusHeader();
        }

        public NotesPanel(final DashboardViews ui) {
            this.ui = ui;
            int[] pal = ui.getThemeColors();
            root = new LinearLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    if (w > 0 && h > 0) {
                        post(new Runnable() { @Override public void run() { applyResponsiveLayout(); } });
                    }
                }
            };
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(pal[0]);
            root.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            // Header bar: Tabs (in Portrait) + StatusBadge + char count
            LinearLayout topHdr = new LinearLayout(ui.ctx);
            topHdr.setGravity(Gravity.CENTER_VERTICAL);
            topHdr.setPadding(0, 0, 0, ui.dp(8));

            tabsRow = new LinearLayout(ui.ctx);
            bNote = UiTokens.makeActionButton(ui.ctx, "Notes", UiTokens.GOLD, UiTokens.BASE_INK, 16, "Switch to notes editor");
            bList = UiTokens.makeActionButton(ui.ctx, "Checklist", ui.neutralFill(), pal[2], 16, "Switch to checklist");
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.rightMargin = ui.dp(8);
            tabsRow.addView(bNote, bp);
            tabsRow.addView(bList, bp);
            topHdr.addView(tabsRow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            charCountTv = ui.makeLabel("0 / 2,000", 12, pal[3], false);
            UiTokens.applyTabular(charCountTv);
            topHdr.addView(charCountTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) {{ rightMargin = ui.dp(8); }});

            statusBadge = new UiTokens.StatusBadge(ui.ctx);
            topHdr.addView(statusBadge);
            root.addView(topHdr);

            // Conflict resolution banner (shown when Outbox detects revision mismatch on reconnect)
            conflictBanner = new LinearLayout(ui.ctx);
            conflictBanner.setOrientation(LinearLayout.VERTICAL);
            conflictBanner.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            conflictBanner.setBackground(UiTokens.surface(Color.parseColor("#332214"), UiTokens.RAISED_INK, UiTokens.GOLD, ui.dp(16), ui.dp(1)));
            conflictBanner.setVisibility(View.GONE);
            conflictMsgTv = ui.makeLabel("Conflict detected between Tablet draft and PC copy.", 13, UiTokens.TEXT_PRIMARY, true);
            conflictBanner.addView(conflictMsgTv);
            LinearLayout cBtns = new LinearLayout(ui.ctx);
            cBtns.setPadding(0, ui.dp(8), 0, 0);
            keepTabBtn = UiTokens.makeActionButton(ui.ctx, "Keep Tablet", UiTokens.CYAN, UiTokens.BASE_INK, 12, "Overwrite PC copy with tablet draft");
            keepPcBtn = UiTokens.makeActionButton(ui.ctx, "Keep PC", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 12, "Discard tablet draft and load PC copy");
            mergeBtn = UiTokens.makeActionButton(ui.ctx, "Merge Copy", UiTokens.MINT, UiTokens.BASE_INK, 12, "Combine tablet and PC text safely");
            LinearLayout.LayoutParams cbp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cbp.rightMargin = ui.dp(8);
            cBtns.addView(keepTabBtn, cbp);
            cBtns.addView(keepPcBtn, cbp);
            cBtns.addView(mergeBtn);
            conflictBanner.addView(wrapScrollRow(ui.ctx, cBtns));
            LinearLayout.LayoutParams cbWrap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cbWrap.bottomMargin = ui.dp(8);
            root.addView(conflictBanner, cbWrap);

            // Split container (Landscape side-by-side / Portrait single-pane)
            editorListSplit = new LinearLayout(ui.ctx);
            editorListSplit.setOrientation(LinearLayout.HORIZONTAL);

            notePane = new LinearLayout(ui.ctx);
            notePane.setOrientation(LinearLayout.VERTICAL);
            int[] nPal = ui.getThemeColors();
            boolean nLight = ui.isLightTheme();
            noteEt = new EditText(ui.ctx);
            noteEt.setHint("Note saved locally & synced reliably with PC...");
            noteEt.setTextColor(nLight ? nPal[2] : UiTokens.TEXT_PRIMARY);
            noteEt.setHintTextColor(nLight ? nPal[3] : UiTokens.TEXT_TERTIARY);
            noteEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            noteEt.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(2000) });
            noteEt.setBackground(nLight ? ui.makeCard(nPal[1], nPal[5]).getBackground() : UiTokens.nocturneCard(ui.ctx, 20));
            noteEt.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
            noteEt.setGravity(Gravity.TOP | Gravity.LEFT);
            noteEt.setText(ui.sync.noteText);
            noteEt.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    charCountTv.setText(s.length() + " / 2,000");
                    if (suppress) return;
                    debounceHandler.removeCallbacks(debouncedNoteSave);
                    pendingNoteSave = true;
                    statusBadge.setSyncState("Saved locally · Pending sync", UiTokens.GOLD, "\u25CF");
                    debounceHandler.postDelayed(debouncedNoteSave, 350L);
                }
            });
            notePane.addView(noteEt, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            editorListSplit.addView(notePane);

            todoWrap = new LinearLayout(ui.ctx);
            todoWrap.setOrientation(LinearLayout.VERTICAL);
            todoWrap.setBackground(nLight ? ui.makeCard(nPal[1], nPal[5]).getBackground() : UiTokens.nocturneCard(ui.ctx, 20));
            todoWrap.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));

            undoBanner = new LinearLayout(ui.ctx);
            undoBanner.setGravity(Gravity.CENTER_VERTICAL);
            undoBanner.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
            undoBanner.setBackground(UiTokens.surface(ui.neutralFill(), nLight ? nPal[1] : UiTokens.BASE_INK, nPal[4], ui.dp(14), ui.dp(1)));
            undoBanner.setVisibility(View.GONE);
            undoMsgTv = ui.makeLabel("Task removed", 13, nLight ? nPal[2] : UiTokens.TEXT_PRIMARY, false);
            undoBtn = UiTokens.makeActionButton(ui.ctx, "Undo", nPal[4], nLight ? Color.WHITE : UiTokens.BASE_INK, 12, "Restore deleted task");
            undoBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { restoreDeletedTodo(); } });
            undoBanner.addView(undoMsgTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            undoBanner.addView(undoBtn);
            todoWrap.addView(undoBanner);

            ScrollView tsv = new ScrollView(ui.ctx);
            todoList = new LinearLayout(ui.ctx);
            todoList.setOrientation(LinearLayout.VERTICAL);
            tsv.addView(todoList);
            todoWrap.addView(tsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // Sticky IME-safe add bar at bottom of checklist
            LinearLayout addRow = new LinearLayout(ui.ctx);
            addRow.setGravity(Gravity.CENTER_VERTICAL);
            addRow.setPadding(0, ui.dp(8), 0, 0);
            todoEt = new EditText(ui.ctx);
            todoEt.setHint("Add checklist task...");
            todoEt.setTextColor(nLight ? nPal[2] : UiTokens.TEXT_PRIMARY);
            todoEt.setHintTextColor(nLight ? nPal[3] : UiTokens.TEXT_TERTIARY);
            todoEt.setSingleLine(true);
            todoEt.setBackground(UiTokens.surface(ui.neutralFill(), nLight ? nPal[1] : UiTokens.BASE_INK, nLight ? nPal[5] : UiTokens.HAIRLINE_16, ui.dp(14), ui.dp(1)));
            todoEt.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            UiTokens.enforceTouchTarget(ui.ctx, todoEt, 48, 48);
            Button addBtn = UiTokens.makeActionButton(ui.ctx, "Add Task", UiTokens.GOLD, UiTokens.BASE_INK, 14, "Add item to checklist");
            addBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { addTodo(); } });
            LinearLayout.LayoutParams teLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            teLp.rightMargin = ui.dp(8);
            addRow.addView(todoEt, teLp);
            addRow.addView(addBtn);
            todoWrap.addView(addRow);

            editorListSplit.addView(todoWrap);
            root.addView(editorListSplit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            bNote.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showingNotesTab = true; applyResponsiveLayout(); }
            });
            bList.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showingNotesTab = false; applyResponsiveLayout(); }
            });

            keepTabBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    debounceHandler.removeCallbacks(debouncedNoteSave);
                    pendingNoteSave = false;
                    if (ui.sync.getOutbox().hasConflict(OutboxStore.DOC_NOTES)) {
                        String txt = noteEt.getText().toString();
                        if (txt.length() > 2000) txt = txt.substring(0, 2000);
                        ui.sync.saveNoteRemote(txt);
                        ui.sync.resolveConflictKeepTablet(OutboxStore.DOC_NOTES);
                    }
                    if (ui.sync.getOutbox().hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                        ui.sync.resolveConflictKeepTablet(OutboxStore.DOC_PRODUCTIVITY);
                    }
                    refresh();
                }
            });
            keepPcBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    debounceHandler.removeCallbacks(debouncedNoteSave);
                    pendingNoteSave = false;
                    if (ui.sync.getOutbox().hasConflict(OutboxStore.DOC_NOTES)) {
                        ui.sync.resolveConflictKeepPc(OutboxStore.DOC_NOTES);
                        suppress = true;
                        noteEt.setText(ui.sync.noteText);
                        suppress = false;
                        charCountTv.setText(ui.sync.noteText.length() + " / 2,000");
                    }
                    if (ui.sync.getOutbox().hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                        ui.sync.resolveConflictKeepPc(OutboxStore.DOC_PRODUCTIVITY);
                        rebuildTodos();
                    }
                    updateStatusHeader();
                }
            });
            mergeBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    debounceHandler.removeCallbacks(debouncedNoteSave);
                    pendingNoteSave = false;
                    if (ui.sync.getOutbox().hasConflict(OutboxStore.DOC_NOTES)) {
                        OutboxStore.ConflictState cs = ui.sync.getOutbox().getConflict(OutboxStore.DOC_NOTES);
                        String srv = cs != null ? cs.serverPayload : null;
                        String srvTxt = "";
                        try { if (srv != null) srvTxt = new JSONObject(srv).optString("text", ""); } catch (Exception ignored) {}
                        String merged = noteEt.getText().toString();
                        if (srvTxt.length() > 0 && !merged.equals(srvTxt)) {
                            merged = merged + "\n\n--- PC Copy ---\n" + srvTxt;
                            if (merged.length() > 2000) merged = merged.substring(0, 2000);
                        }
                        ui.sync.resolveConflictMerge(OutboxStore.DOC_NOTES, merged);
                        suppress = true;
                        noteEt.setText(merged);
                        suppress = false;
                        charCountTv.setText(merged.length() + " / 2,000");
                    }
                    if (ui.sync.getOutbox().hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                        OutboxStore.ConflictState pcs = ui.sync.getOutbox().getConflict(OutboxStore.DOC_PRODUCTIVITY);
                        try {
                            JSONArray tabArr = ui.sync.todos != null ? ui.sync.todos : new JSONArray();
                            JSONArray srvArr = new JSONArray();
                            if (pcs != null && pcs.serverPayload != null) {
                                srvArr = new JSONObject(pcs.serverPayload).optJSONArray("todos");
                                if (srvArr == null) srvArr = new JSONArray();
                            }
                            JSONArray mergedTodos = new JSONArray();
                            java.util.HashSet<String> seenText = new java.util.HashSet<String>();
                            for (int i = 0; i < tabArr.length() && mergedTodos.length() < 60; i++) {
                                JSONObject o = tabArr.optJSONObject(i);
                                if (o != null) {
                                    mergedTodos.put(o);
                                    seenText.add(o.optString("text", "").trim().toLowerCase(java.util.Locale.US));
                                }
                            }
                            for (int i = 0; i < srvArr.length() && mergedTodos.length() < 60; i++) {
                                JSONObject o = srvArr.optJSONObject(i);
                                if (o != null) {
                                    String norm = o.optString("text", "").trim().toLowerCase(java.util.Locale.US);
                                    if (norm.length() > 0 && seenText.add(norm)) {
                                        mergedTodos.put(o);
                                    }
                                }
                            }
                            JSONObject mp = new JSONObject();
                            mp.put("todos", mergedTodos);
                            mp.put("reminders", new JSONArray());
                            ui.sync.resolveConflictMerge(OutboxStore.DOC_PRODUCTIVITY, mp.toString());
                            rebuildTodos();
                        } catch (Exception ignored) {
                            ui.sync.resolveConflictKeepTablet(OutboxStore.DOC_PRODUCTIVITY);
                        }
                    }
                    updateStatusHeader();
                }
            });

            charCountTv.setText(noteEt.getText().length() + " / 2,000");
            applyResponsiveLayout();
            rebuildTodos();
            updateStatusHeader();
        }

        public void onOrientationChanged() {
            applyResponsiveLayout();
        }

        private void applyResponsiveLayout() {
            int wDp = ui.ctx.getResources().getConfiguration().screenWidthDp;
            int hDp = ui.ctx.getResources().getConfiguration().screenHeightDp;
            splitLandscape = wDp >= 720 && wDp > hDp;
            if (splitLandscape) {
                tabsRow.setVisibility(View.INVISIBLE);
                notePane.setVisibility(View.VISIBLE);
                todoWrap.setVisibility(View.VISIBLE);
                editorListSplit.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.5f);
                nLp.rightMargin = ui.dp(12);
                notePane.setLayoutParams(nLp);
                todoWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.5f));
            } else {
                tabsRow.setVisibility(View.VISIBLE);
                notePane.setVisibility(showingNotesTab ? View.VISIBLE : View.GONE);
                todoWrap.setVisibility(showingNotesTab ? View.GONE : View.VISIBLE);
                notePane.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                todoWrap.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                int[] npal = ui.getThemeColors();
                int inBg = ui.neutralFill();
                int inFg = npal[2];
                bNote.setBackground(UiTokens.controlDrawable(ui.ctx, showingNotesTab ? UiTokens.GOLD : inBg, inBg, ui.isLightTheme() ? Color.parseColor("#1F1D1D1F") : UiTokens.HAIRLINE_14, 16));
                bNote.setTextColor(showingNotesTab ? UiTokens.BASE_INK : inFg);
                bList.setBackground(UiTokens.controlDrawable(ui.ctx, !showingNotesTab ? UiTokens.GOLD : inBg, inBg, ui.isLightTheme() ? Color.parseColor("#1F1D1D1F") : UiTokens.HAIRLINE_14, 16));
                bList.setTextColor(!showingNotesTab ? UiTokens.BASE_INK : inFg);
            }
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
                updateStatusHeader();
            } catch (Exception ignored) {}
        }

        private void deleteTodo(int idx) {
            try {
                JSONArray cur = new JSONArray(ui.sync.todos.toString());
                if (idx < 0 || idx >= cur.length()) return;
                lastDeletedItemJson = cur.getJSONObject(idx).toString();
                lastDeletedIdx = idx;
                JSONArray next = new JSONArray();
                for (int i = 0; i < cur.length(); i++) {
                    if (i != idx) next.put(cur.get(i));
                }
                ui.sync.saveProductivityRemote(next);
                undoMsgTv.setText("Removed task");
                undoBanner.setVisibility(View.VISIBLE);
                rebuildTodos();
                updateStatusHeader();
            } catch (Exception ignored) {}
        }

        private void restoreDeletedTodo() {
            if (lastDeletedItemJson.length() == 0) return;
            try {
                JSONObject item = new JSONObject(lastDeletedItemJson);
                JSONArray cur = new JSONArray(ui.sync.todos.toString());
                JSONArray next = new JSONArray();
                int insertAt = Math.max(0, Math.min(cur.length(), lastDeletedIdx));
                boolean inserted = false;
                for (int i = 0; i < cur.length(); i++) {
                    if (i == insertAt) {
                        next.put(item);
                        inserted = true;
                    }
                    next.put(cur.get(i));
                }
                if (!inserted) next.put(item);
                lastDeletedItemJson = "";
                undoBanner.setVisibility(View.GONE);
                ui.sync.saveProductivityRemote(next);
                rebuildTodos();
                updateStatusHeader();
            } catch (Exception ignored) {}
        }

        private void rebuildTodos() {
            todoList.removeAllViews();
            JSONArray arr = ui.sync.todos != null ? ui.sync.todos : new JSONArray();
            if (arr.length() == 0) {
                todoList.addView(new UiTokens.StateCard(ui.ctx, "Checklist Empty", "Add a task below to save locally and sync with Windows.", null, null));
                return;
            }
            for (int i = 0; i < arr.length(); i++) {
                final int idx = i;
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                LinearLayout row = new LinearLayout(ui.ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(ui.dp(6), ui.dp(4), ui.dp(4), ui.dp(4));
                UiTokens.enforceTouchTarget(ui.ctx, row, 48, 48);

                int[] nPal = ui.getThemeColors();
                boolean nLight = ui.isLightTheme();
                CheckBox cb = new CheckBox(ui.ctx);
                cb.setText(o.optString("text"));
                cb.setTextColor(nLight ? nPal[2] : UiTokens.TEXT_PRIMARY);
                cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                cb.setChecked(o.optBoolean("done", false));
                UiTokens.enforceTouchTarget(ui.ctx, cb, 48, 48);
                cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        try {
                            JSONArray next = new JSONArray(ui.sync.todos.toString());
                            JSONObject rowObj = next.optJSONObject(idx);
                            if (rowObj != null) {
                                rowObj.put("done", isChecked);
                                ui.sync.saveProductivityRemote(next);
                                updateStatusHeader();
                            }
                        } catch (Exception ignored) {}
                    }
                });
                row.addView(cb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                Button delBtn = UiTokens.makeActionButton(ui.ctx, "Delete", ui.neutralFill(), nLight ? Color.parseColor("#B91C1C") : UiTokens.CORAL, 12, "Delete task " + o.optString("text"));
                delBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { deleteTodo(idx); }
                });
                row.addView(delBtn);
                todoList.addView(row);
            }
        }

        private void updateStatusHeader() {
            boolean noteConflict = ui.sync.getOutbox().hasConflict(OutboxStore.DOC_NOTES);
            boolean todoConflict = ui.sync.getOutbox().hasConflict(OutboxStore.DOC_PRODUCTIVITY);
            conflictBanner.setVisibility((noteConflict || todoConflict) ? View.VISIBLE : View.GONE);

            String docSt = splitLandscape
                ? ((noteConflict || todoConflict) ? "Conflict"
                    : ("Syncing".equals(ui.sync.getDocumentSyncStatus(OutboxStore.DOC_NOTES))
                        || "Syncing".equals(ui.sync.getDocumentSyncStatus(OutboxStore.DOC_PRODUCTIVITY))) ? "Syncing"
                    : ("Saved locally".equals(ui.sync.getDocumentSyncStatus(OutboxStore.DOC_NOTES))
                        || "Saved locally".equals(ui.sync.getDocumentSyncStatus(OutboxStore.DOC_PRODUCTIVITY))) ? "Saved locally"
                    : ui.sync.getDocumentSyncStatus(OutboxStore.DOC_NOTES))
                : (showingNotesTab
                    ? ui.sync.getDocumentSyncStatus(OutboxStore.DOC_NOTES)
                    : ui.sync.getDocumentSyncStatus(OutboxStore.DOC_PRODUCTIVITY));
            if ("Conflict".equals(docSt)) {
                statusBadge.setSyncState("Conflict · Action Needed", UiTokens.CORAL, "!");
            } else if ("Syncing".equals(docSt)) {
                statusBadge.setSyncState("Syncing...", UiTokens.CYAN, "\u25CC");
            } else if ("Saved locally".equals(docSt)) {
                statusBadge.setSyncState("Saved locally · Queued", UiTokens.GOLD, "\u25CF");
            } else if ("Offline".equals(docSt)) {
                statusBadge.setOffline("");
            } else {
                statusBadge.setSyncState("Synced with PC", UiTokens.MINT, "\u2713");
            }
        }

        public void refresh() {
            if (!noteEt.hasFocus()
                && !pendingNoteSave
                && !ui.sync.getOutbox().hasPending(OutboxStore.DOC_NOTES)
                && !ui.sync.getOutbox().hasConflict(OutboxStore.DOC_NOTES)
                && !ui.sync.noteText.equals(noteEt.getText().toString())) {
                suppress = true;
                noteEt.setText(ui.sync.noteText);
                suppress = false;
                charCountTv.setText(ui.sync.noteText.length() + " / 2,000");
            }
            if (!ui.sync.getOutbox().hasPending(OutboxStore.DOC_PRODUCTIVITY)
                && !ui.sync.getOutbox().hasConflict(OutboxStore.DOC_PRODUCTIVITY)) {
                rebuildTodos();
            }
            updateStatusHeader();
        }
    }

    // =========================================================================
    // 7. SETTINGS, ACCESSIBILITY, DATA & REDACTED DIAGNOSTICS TAB
    // =========================================================================
    public static final class SettingsPanel {
        public final LinearLayout root;
        private final DashboardViews ui;
        private final TextView diagTv, identitySummaryTv, photoSyncProgTv;
        private final Button wifiBtn, usbBtn, fmtBtn, routineBtn, homeMediaBtn, reducedMotionBtn, autoBatteryBtn;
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
            root.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            LinearLayout sHdr = new LinearLayout(ui.ctx);
            sHdr.setOrientation(LinearLayout.HORIZONTAL);
            sHdr.setGravity(Gravity.CENTER_VERTICAL);
            sHdr.addView(ui.makeLabel("Settings & Diagnostics", 22, pal[2], true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            sHdr.addView(ui.makeLabel("Designed by Dhruv Aggarwal", 12, pal[3], false));
            root.addView(sHdr);

            ScrollView sv = new ScrollView(ui.ctx);
            LinearLayout col = new LinearLayout(ui.ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(0, ui.dp(10), 0, ui.dp(16));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.rightMargin = ui.dp(8);
            LinearLayout.LayoutParams cardGap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardGap.topMargin = ui.dp(12);

            // 1. CONNECTION SECTION
            LinearLayout connCard = ui.makeCard(pal[1] == pal[0] ? UiTokens.RAISED_INK : pal[1], pal[5]);
            connCard.addView(ui.makeLabel("1 · Connection", 16, pal[2], true));
            LinearLayout cBtns = new LinearLayout(ui.ctx);
            cBtns.setPadding(0, ui.dp(8), 0, 0);
            Button pairBtn = UiTokens.makeActionButton(ui.ctx, "Pair / Change PC", UiTokens.CYAN, UiTokens.BASE_INK, 14, "Open Windows companion pairing screen");
            Button recBtn = UiTokens.makeActionButton(ui.ctx, "Reconnect", ui.neutralFill(), pal[2], 14, "Reconnect companion transport");
            wifiBtn = UiTokens.makeActionButton(ui.ctx, "Wi-Fi TCP", ui.neutralFill(), pal[2], 14, "Prefer Wi-Fi TCP connection");
            usbBtn = UiTokens.makeActionButton(ui.ctx, "USB ADB", ui.neutralFill(), pal[2], 14, "Prefer USB ADB tethered connection");
            pairBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.nav.onShowPairDialog(); } });
            recBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ui.sync.reconnectNow(); } });
            wifiBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.sync.setConnConfig("wifi", ui.sync.getServerIp(), 8780, 8781); refresh(); }
            });
            usbBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { ui.sync.setConnConfig("usb", "127.0.0.1", 8780, 8783); refresh(); }
            });
            cBtns.addView(pairBtn, sp);
            cBtns.addView(recBtn, sp);
            cBtns.addView(wifiBtn, sp);
            cBtns.addView(usbBtn);
            connCard.addView(wrapScrollRow(ui.ctx, cBtns));
            col.addView(connCard);

            // 2. APPEARANCE SECTION
            LinearLayout appCard = ui.makeCard(pal[1] == pal[0] ? UiTokens.RAISED_INK : pal[1], pal[5]);
            appCard.addView(ui.makeLabel("2 · Appearance & Clock", 16, pal[2], true));

            LinearLayout appTogRow = new LinearLayout(ui.ctx);
            appTogRow.setPadding(0, ui.dp(8), 0, ui.dp(8));
            fmtBtn = UiTokens.makeActionButton(ui.ctx, "12h Clock", UiTokens.GRAPHITE, pal[2], 14, "Toggle 12 or 24 hour time format");
            fmtBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean next = !ui.sync.getPrefs().getBoolean("time_24h", false);
                    ui.sync.getPrefs().edit().putBoolean("time_24h", next).apply();
                    refresh();
                }
            });
            routineBtn = UiTokens.makeActionButton(ui.ctx, "Auto Routines", UiTokens.GRAPHITE, pal[2], 14, "Toggle automatic day and night home layouts");
            routineBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean next = !ui.sync.getPrefs().getBoolean("auto_routines", false);
                    ui.sync.getPrefs().edit().putBoolean("auto_routines", next).apply();
                    refresh();
                }
            });
            homeMediaBtn = UiTokens.makeActionButton(ui.ctx, "Home Media Card", UiTokens.GRAPHITE, pal[2], 14, "Toggle media card on Home screen");
            homeMediaBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.sync.setHomeMediaEnabled(!ui.sync.isHomeMediaEnabled());
                    refresh();
                }
            });
            appTogRow.addView(fmtBtn, sp);
            appTogRow.addView(routineBtn, sp);
            appTogRow.addView(homeMediaBtn);
            appCard.addView(wrapScrollRow(ui.ctx, appTogRow));

            LinearLayout layRow = new LinearLayout(ui.ctx);
            layRow.setPadding(0, 0, 0, ui.dp(8));
            String[][] layouts = {{"desk","Desk 2x2"},{"modular","Modular"},{"minimal","Minimal"},{"photo","Photo"}};
            for (final String[] ly : layouts) {
                Button b = UiTokens.makeActionButton(ui.ctx, ly[1], UiTokens.GRAPHITE, pal[2], 14, "Home layout: " + ly[1]);
                layoutBtns.add(b);
                layoutKeys.add(ly[0]);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        ui.sync.getPrefs().edit().putString("home_layout", ly[0]).apply();
                        refresh();
                    }
                });
                layRow.addView(b, sp);
            }
            appCard.addView(wrapScrollRow(ui.ctx, layRow));

            LinearLayout thRow = new LinearLayout(ui.ctx);
            String[][] themes = {{"midnight","Nocturne"},{"silver","Silver"},{"cream","Cream"},{"ocean","Ocean"},{"sage","Sage"},{"warm","Warm"},{"blush","Blush"}};
            for (final String[] th : themes) {
                Button b = UiTokens.makeActionButton(ui.ctx, th[1], UiTokens.GRAPHITE, pal[2], 14, "Color theme: " + th[1]);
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
            appCard.addView(wrapScrollRow(ui.ctx, thRow));
            col.addView(appCard, cardGap);

            // 3. PERFORMANCE SECTION
            LinearLayout perfCard = ui.makeCard(pal[1] == pal[0] ? UiTokens.RAISED_INK : pal[1], pal[5]);
            perfCard.addView(ui.makeLabel("3 · Performance & Power", 16, pal[2], true));
            LinearLayout perfRow = new LinearLayout(ui.ctx);
            perfRow.setPadding(0, ui.dp(8), 0, 0);
            String[] pModes = {"eco", "balanced", "visual"};
            String[] pNames = {"Eco", "Balanced", "Visual"};
            for (int i = 0; i < pModes.length; i++) {
                final String pm = pModes[i];
                Button b = UiTokens.makeActionButton(ui.ctx, pNames[i], UiTokens.GRAPHITE, pal[2], 14, "Performance profile: " + pNames[i]);
                perfBtns.add(b);
                perfKeys.add(pm);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        ui.sync.setScreenAndPerf(null, pm);
                        refresh();
                    }
                });
                perfRow.addView(b, sp);
            }
            autoBatteryBtn = UiTokens.makeActionButton(ui.ctx, "Auto Eco <=20%", UiTokens.GRAPHITE, pal[2], 14, "Automatically switch to Eco on low unplugged battery");
            autoBatteryBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.sync.setAutoBatteryEco(!ui.sync.isAutoBatteryEco());
                    refresh();
                }
            });
            perfRow.addView(autoBatteryBtn);
            perfCard.addView(wrapScrollRow(ui.ctx, perfRow));
            col.addView(perfCard, cardGap);

            // 4. ACCESSIBILITY & PERSONALIZATION SECTION
            LinearLayout a11yCard = ui.makeCard(pal[1] == pal[0] ? UiTokens.RAISED_INK : pal[1], pal[5]);
            a11yCard.addView(ui.makeLabel("4 · Accessibility & Personalization", 16, pal[2], true));
            LinearLayout aRow = new LinearLayout(ui.ctx);
            aRow.setPadding(0, ui.dp(8), 0, 0);
            reducedMotionBtn = UiTokens.makeActionButton(ui.ctx, "Reduced Motion: Off", UiTokens.GRAPHITE, pal[2], 14, "Disable parallax, particles and slide motion");
            reducedMotionBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.sync.setReducedMotion(!ui.sync.isReducedMotion());
                    refresh();
                }
            });
            Button horIdBtn = UiTokens.makeActionButton(ui.ctx, "Horoscope Sign", ui.neutralFill(), ui.isLightTheme() ? Color.parseColor("#8A5A00") : UiTokens.GOLD, 14, "Configure horoscope zodiac sign and birthdate");
            horIdBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { promptHoroscopeIdentity(); }
            });
            aRow.addView(reducedMotionBtn, sp);
            aRow.addView(horIdBtn);
            a11yCard.addView(wrapScrollRow(ui.ctx, aRow));
            identitySummaryTv = ui.makeLabel("", 12, pal[3], false);
            identitySummaryTv.setPadding(0, ui.dp(8), 0, 0);
            a11yCard.addView(identitySummaryTv);
            col.addView(a11yCard, cardGap);

            // 5. DATA & OFFLINE SECTION
            LinearLayout dataCard = ui.makeCard(pal[1] == pal[0] ? UiTokens.RAISED_INK : pal[1], pal[5]);
            dataCard.addView(ui.makeLabel("5 · Data & Offline Storage", 16, pal[2], true));
            photoSyncProgTv = ui.makeLabel("Offline library ready", 12, pal[3], false);
            photoSyncProgTv.setPadding(0, ui.dp(4), 0, ui.dp(6));
            dataCard.addView(photoSyncProgTv);

            LinearLayout mRow = new LinearLayout(ui.ctx);
            Button apkBtn = UiTokens.makeActionButton(ui.ctx, "Download APK", UiTokens.GOLD, UiTokens.BASE_INK, 14, "Download latest PhoneBox APK from PC");
            Button migBtn = UiTokens.makeActionButton(ui.ctx, "Import PC Data", UiTokens.CYAN, UiTokens.BASE_INK, 14, "Import settings, notes and wallpapers from PC");
            Button syncPhotosBtn = UiTokens.makeActionButton(ui.ctx, "Sync All Offline", UiTokens.MINT, UiTokens.BASE_INK, 14, "Store album and cloud photos on tablet");
            Button clrBtn = UiTokens.makeActionButton(ui.ctx, "Clear Temp Cache", ui.neutralFill(), ui.isLightTheme() ? Color.parseColor("#B91C1C") : UiTokens.CORAL, 14, "Clear temporary image and lyrics cache");
            Button webBtn = UiTokens.makeActionButton(ui.ctx, "Browser Fallback", ui.neutralFill(), pal[2], 14, "Open legacy ES5 web UI in browser");

            apkBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    String host = ui.sync.getEffectiveHost();
                    if (host == null || host.length() == 0) {
                        Toast.makeText(ui.ctx, "Connect companion first to download APK", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        ui.ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://" + host + ":" + ui.sync.getHttpPort() + "/download/PhoneBox.apk")));
                    } catch (Exception ignored) {
                        Toast.makeText(ui.ctx, "Open /download/PhoneBox.apk from companion in browser", Toast.LENGTH_LONG).show();
                    }
                }
            });
            migBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    final String prevTh = ui.sync.getPrefs().getString("theme", "midnight");
                    ui.sync.migrateFromCompanion(new SyncEngine.DataCallback<Boolean>() {
                        @Override public void onResult(Boolean ok) {
                            Toast.makeText(ui.ctx, ok ? "Migrated companion data safely!" : "Connect PC first.", Toast.LENGTH_LONG).show();
                            String nextTh = ui.sync.getPrefs().getString("theme", "midnight");
                            if (ok && !prevTh.equals(nextTh)) {
                                ui.nav.onThemeChanged();
                                return;
                            }
                            refresh();
                        }
                    });
                }
            });
            syncPhotosBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    final SyncEngine.CancelSignal sig = new SyncEngine.CancelSignal();
                    ui.sync.syncAllPhotosToTablet(sig, new SyncEngine.SyncProgressCallback() {
                        @Override public void onProgress(int done, int total, String currentItem) {
                            photoSyncProgTv.setText("Syncing " + (done + 1) + "/" + Math.max(1, total) + "...");
                        }
                        @Override public void onFinished(boolean cancelled, String summary) {
                            photoSyncProgTv.setText(summary);
                            Toast.makeText(ui.ctx, summary, Toast.LENGTH_LONG).show();
                            refresh();
                        }
                    });
                }
            });
            clrBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ui.showTrackedDialog(new android.app.AlertDialog.Builder(ui.ctx)
                        .setTitle("Clear Temporary Cache?")
                        .setMessage("Clears temporary downloaded caches and in-memory thumbnails only. Your notes, checklist, pairing credentials, settings, and saved personal photos are preserved.")
                        .setPositiveButton("Clear Cache", new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int w) {
                                ui.cache.clearTempCache();
                                Toast.makeText(ui.ctx, "Temporary cache cleared. Personal photos & data preserved.", Toast.LENGTH_SHORT).show();
                                refresh();
                            }
                        })
                        .setNegativeButton("Cancel", null)
                        .create());
                }
            });
            webBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    String host = ui.sync.getEffectiveHost();
                    if (host == null || host.length() == 0) { Toast.makeText(ui.ctx, "Pair over Wi-Fi first", Toast.LENGTH_SHORT).show(); return; }
                    try {
                        ui.ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://" + host + ":" + ui.sync.getHttpPort() + "/")));
                    } catch (Exception ignored) {
                        Toast.makeText(ui.ctx, "No browser installed; open http://" + host + ":" + ui.sync.getHttpPort() + "/", Toast.LENGTH_LONG).show();
                    }
                }
            });
            mRow.addView(apkBtn, sp);
            mRow.addView(migBtn, sp);
            mRow.addView(syncPhotosBtn, sp);
            mRow.addView(clrBtn, sp);
            mRow.addView(webBtn);
            dataCard.addView(wrapScrollRow(ui.ctx, mRow));
            col.addView(dataCard, cardGap);

            // 6. ABOUT & REDACTED DIAGNOSTICS SECTION
            LinearLayout aboutCard = ui.makeCard(pal[1] == pal[0] ? UiTokens.RAISED_INK : pal[1], pal[5]);
            aboutCard.addView(ui.makeLabel("6 · About & Diagnostics (Redacted)", 16, pal[2], true));
            diagTv = ui.makeLabel("Loading diagnostics...", 13, pal[3], false);
            diagTv.setPadding(0, ui.dp(8), 0, ui.dp(10));
            aboutCard.addView(diagTv);

            LinearLayout ghWrap = new LinearLayout(ui.ctx);
            ghWrap.setOrientation(LinearLayout.HORIZONTAL);
            ghWrap.setGravity(Gravity.CENTER_VERTICAL);
            Button ghBtn = UiTokens.makeActionButton(ui.ctx, "GitHub: @dhruvaggarwal2810", ui.neutralFill(), pal[2], 14, "Open Dhruv Aggarwal GitHub profile");
            ghBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        ui.ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/dhruvaggarwal2810")));
                    } catch (Exception ignored) {
                        Toast.makeText(ui.ctx, "https://github.com/dhruvaggarwal2810", Toast.LENGTH_LONG).show();
                    }
                }
            });
            ghWrap.addView(ghBtn, sp);
            ghWrap.addView(ui.makeLabel("PhoneBox v2.7.2 · © 2026 Dhruv Aggarwal · All rights reserved", 12, pal[3], false));
            aboutCard.addView(wrapScrollRow(ui.ctx, ghWrap));
            col.addView(aboutCard, cardGap);

            sv.addView(col);
            root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        private void promptHoroscopeIdentity() {
            LinearLayout box = new LinearLayout(ui.ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(6));

            final EditText signEt = new EditText(ui.ctx);
            signEt.setHint("Zodiac sign (e.g. scorpio, aries, leo)");
            signEt.setText(ui.sync.horoscopeSign);
            box.addView(signEt);

            final EditText bdayEt = new EditText(ui.ctx);
            bdayEt.setHint("Birthdate label (e.g. 28 Oct)");
            bdayEt.setText(ui.sync.horoscopeBirthdate);
            box.addView(bdayEt);

            ui.showTrackedDialog(new android.app.AlertDialog.Builder(ui.ctx)
                .setTitle("Horoscope Personalization")
                .setView(box)
                .setPositiveButton("Save", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        ui.sync.setHoroscopeIdentity(signEt.getText().toString(), bdayEt.getText().toString());
                        refresh();
                    }
                })
                .setNegativeButton("Cancel", null)
                .create());
        }

        public void onOrientationChanged() {
            refresh();
        }

        private void stylePill(Button b, boolean active, int[] pal) {
            boolean light = ui.isLightTheme();
            int offBg = light ? Color.parseColor("#E5E8EF") : UiTokens.GRAPHITE;
            int offPress = light ? Color.parseColor("#D5DCE6") : Color.parseColor("#253042");
            int stroke = light ? Color.parseColor("#1F1D1D1F") : (active ? UiTokens.HAIRLINE_16 : UiTokens.HAIRLINE_10);
            b.setBackground(UiTokens.controlDrawable(ui.ctx, active ? pal[4] : offBg, offPress, stroke, 14));
            b.setTextColor(active ? (light ? Color.WHITE : UiTokens.BASE_INK) : pal[2]);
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

            boolean hm = ui.sync.isHomeMediaEnabled();
            homeMediaBtn.setText(hm ? "Home Media: On" : "Home Media: Off");
            stylePill(homeMediaBtn, hm, pal);

            boolean rm = ui.sync.isReducedMotion();
            reducedMotionBtn.setText(rm ? "Reduced Motion: On" : "Reduced Motion: Off");
            stylePill(reducedMotionBtn, rm, pal);

            boolean ab = ui.sync.isAutoBatteryEco();
            autoBatteryBtn.setText(ab ? "Auto Eco <=20%: On" : "Auto Eco <=20%: Off");
            stylePill(autoBatteryBtn, ab, pal);

            OfflineHoroscope.Reading sm = OfflineHoroscope.generate(ui.sync.horoscopeSign, ui.sync.horoscopeBirthdate, System.currentTimeMillis());
            identitySummaryTv.setText("Horoscope sign: " + sm.name + " · Birthdate: "
                + (ui.sync.horoscopeBirthdate.length() > 0 ? ui.sync.horoscopeBirthdate : "Unspecified")
                + " · Device ID: " + ui.sync.getDeviceId());

            Runtime rt = Runtime.getRuntime();
            long usedMem = rt.totalMemory() - rt.freeMemory();
            long maxMem = rt.maxMemory();
            String lastAge = ui.sync.getLastSuccessMs() > 0
                ? ((System.currentTimeMillis() - ui.sync.getLastSuccessMs()) / 1000L) + "s ago"
                : "Never";
            String hostSafe = SessionAuth.redactSecrets(ui.sync.getPcHostname() + " (" + ui.sync.getEffectiveHost() + ")");

            diagTv.setText(
                "API Core v1 · Transport: " + ui.sync.getTransportMode() + " · Host: " + hostSafe
                + "\nPC Chromium Renderer: " + (ui.sync.isDesktopRendererActive() ? "Active (Desktop Mode)" : "Suspended (Native Power Save)")
                + "\nLast sync: " + lastAge + " · Msgs: " + ui.sync.getMsgCount() + " · Rx: " + fmtBytes(ui.sync.getBytesRx()) + " · Outbox pending: " + ui.sync.getOutbox().getPendingCount()
                + "\nPerf: " + ui.sync.getPerfMode().toUpperCase(Locale.US) + (ui.sync.isLowBatteryEco() ? " (Low Battery Auto-Eco)" : "") + " · Java Heap: " + fmtBytes(usedMem) + " / " + fmtBytes(maxMem)
                + "\nBitmap MemCache: " + ui.cache.getMemCacheSizeKb() + " / " + ui.cache.getMemCacheMaxKb() + " KB · Disk Cache ("
                + (ui.cache.isUsingExternalStorage() ? "External/SD" : "Internal") + "): " + fmtBytes(ui.cache.getDiskUsageBytes()) + " (" + fmtBytes(ui.cache.getAvailableStorageBytes()) + " free)"
            );
        }
    }

    // =========================================================================
    // 8. PERSONALIZED HOROSCOPE PANEL (Sign-Isolated, Portrait Safe, Cooldown)
    // =========================================================================
    public static final class HoroscopePanel {
        public final FrameLayout root;
        private final DashboardViews ui;
        private final AmbientGlowView cosmicBg;
        private final TextView eyeTv, titleTv, dateTv, bdayBadge;
        private final TextView symbolTv, signNameTv, signDatesTv, sourceBadgeTv, readingTv;
        private final TextView luckyNumTv, luckyColorTv, moodTv, loveValTv, careerValTv, wellnessValTv;
        private final TextView trait1Tv, trait2Tv, trait3Tv, alignHdrTv;
        private final View loveBarFill, careerBarFill, wellnessBarFill;
        private final Button refBtn;
        private final LinearLayout bodySplit, leftCard, rightCol;
        private final ScrollView panelScroll;
        private boolean isPortrait = false;
        private boolean loadedOnce = false;
        private long reqSeq = 0L;

        public HoroscopePanel(final DashboardViews ui) {
            this.ui = ui;
            root = new FrameLayout(ui.ctx) {
                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    super.onSizeChanged(w, h, ow, oh);
                    final boolean p = ClockMetrics.isPortrait(w, h);
                    if (p != isPortrait) {
                        isPortrait = p;
                        post(new Runnable() { @Override public void run() { applyOrientation(); } });
                    }
                }
            };
            GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{UiTokens.BASE_INK, Color.parseColor("#18122E"), Color.parseColor("#0B0814")}
            );
            root.setBackground(bg);

            cosmicBg = new AmbientGlowView(ui.ctx, ui.sync, true);
            root.addView(cosmicBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            panelScroll = new ScrollView(ui.ctx);
            panelScroll.setFillViewport(true);

            LinearLayout inner = new LinearLayout(ui.ctx);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(UiTokens.DOCK_CLEARANCE_DP));

            LinearLayout hdr = new LinearLayout(ui.ctx);
            hdr.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout titleCol = new LinearLayout(ui.ctx);
            titleCol.setOrientation(LinearLayout.VERTICAL);
            eyeTv = ui.makeLabel("MY DAILY HOROSCOPE", 12f, Color.parseColor("#FF9E7A"), true);
            titleTv = ui.makeLabel("Scorpio", 26, UiTokens.TEXT_PRIMARY, true);
            dateTv = ui.makeLabel("Today's Alignment", 13f, UiTokens.TEXT_SECONDARY, false);
            titleCol.addView(eyeTv);
            titleCol.addView(titleTv);
            titleCol.addView(dateTv);
            hdr.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            bdayBadge = ui.makeLabel("28 OCT", 12f, UiTokens.GOLD, true);
            bdayBadge.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
            bdayBadge.setBackground(roundRect(Color.parseColor("#1EFFD584"), Color.parseColor("#44FFD584"), ui.dp(999), ui.dp(1)));

            refBtn = UiTokens.makeActionButton(ui.ctx, "Refresh", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 16, "Refresh daily horoscope");
            refBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (ui.sync.isHoroscopeRefreshOnCooldown()) {
                        Toast.makeText(ui.ctx, "Please wait a few seconds before refreshing again.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    loadSign(true);
                }
            });
            LinearLayout.LayoutParams bSp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bSp.leftMargin = ui.dp(8);
            bSp.rightMargin = ui.dp(92); // clear global 48dp+ Menu button cleanly
            hdr.addView(bdayBadge);
            hdr.addView(refBtn, bSp);
            LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hdrLp.bottomMargin = ui.dp(12);
            inner.addView(hdr, hdrLp);

            bodySplit = new LinearLayout(ui.ctx);
            bodySplit.setOrientation(LinearLayout.HORIZONTAL);

            leftCard = new LinearLayout(ui.ctx);
            leftCard.setOrientation(LinearLayout.VERTICAL);
            leftCard.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16));
            leftCard.setBackground(UiTokens.nocturneCard(ui.ctx, 24));

            LinearLayout heroRow = new LinearLayout(ui.ctx);
            heroRow.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout symBadge = new FrameLayout(ui.ctx);
            symBadge.setBackground(roundRect(Color.parseColor("#22FFD584"), Color.parseColor("#44FFD584"), ui.dp(16), ui.dp(1)));
            symbolTv = ui.makeLabel("\u264F", 30, UiTokens.GOLD, true);
            symbolTv.setGravity(Gravity.CENTER);
            symBadge.addView(symbolTv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams sbWrap = new LinearLayout.LayoutParams(ui.dp(50), ui.dp(50));
            LinearLayout heroMeta = new LinearLayout(ui.ctx);
            heroMeta.setOrientation(LinearLayout.VERTICAL);
            heroMeta.setPadding(ui.dp(12), 0, ui.dp(8), 0);
            signNameTv = ui.makeLabel("Scorpio", 20, UiTokens.TEXT_PRIMARY, true);
            signDatesTv = ui.makeLabel("Oct 23 - Nov 21 · Water · Pluto", 12, UiTokens.TEXT_SECONDARY, false);
            heroMeta.addView(signNameTv);
            heroMeta.addView(signDatesTv);
            heroRow.addView(symBadge, sbWrap);
            heroRow.addView(heroMeta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            sourceBadgeTv = ui.makeLabel("Offline daily reading", 12, UiTokens.BASE_INK, true);
            sourceBadgeTv.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            sourceBadgeTv.setBackground(roundRect(UiTokens.GOLD, Color.TRANSPARENT, ui.dp(999), 0));
            heroRow.addView(sourceBadgeTv);
            leftCard.addView(heroRow);

            View divider = new View(ui.ctx);
            divider.setBackgroundColor(UiTokens.HAIRLINE_14);
            LinearLayout.LayoutParams dvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1));
            dvLp.topMargin = ui.dp(10);
            dvLp.bottomMargin = ui.dp(4);
            leftCard.addView(divider, dvLp);

            readingTv = ui.makeLabel("Loading your daily reading...", 18f, UiTokens.TEXT_PRIMARY, false);
            readingTv.setLineSpacing(ui.dp(5), 1.28f);
            readingTv.setPadding(0, ui.dp(8), 0, ui.dp(10));
            leftCard.addView(readingTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout traitsRow = new LinearLayout(ui.ctx);
            traitsRow.setGravity(Gravity.CENTER_VERTICAL);
            traitsRow.setPadding(0, ui.dp(6), 0, 0);
            trait1Tv = makeTraitChip("WATER ELEMENT");
            trait2Tv = makeTraitChip("PLUTO");
            trait3Tv = makeTraitChip("REFLECTION ONLY");
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.rightMargin = ui.dp(6);
            traitsRow.addView(trait1Tv, tlp);
            traitsRow.addView(trait2Tv, tlp);
            traitsRow.addView(trait3Tv);
            leftCard.addView(wrapScrollRow(ui.ctx, traitsRow));

            rightCol = new LinearLayout(ui.ctx);
            rightCol.setOrientation(LinearLayout.VERTICAL);

            LinearLayout chipRow = new LinearLayout(ui.ctx);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            luckyNumTv = addMiniStat(chipRow, "LUCKY NO.", "--", UiTokens.GOLD, 0.25f);
            luckyColorTv = addMiniStat(chipRow, "COLOR", "--", UiTokens.VIOLET, 0.42f);
            moodTv = addMiniStat(chipRow, "MOOD", "--", UiTokens.MINT, 0.33f);
            rightCol.addView(chipRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout metersCard = new LinearLayout(ui.ctx);
            metersCard.setOrientation(LinearLayout.VERTICAL);
            metersCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
            metersCard.setBackground(UiTokens.nocturneCard(ui.ctx, 22));
            LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mcLp.topMargin = ui.dp(10);

            alignHdrTv = ui.makeLabel("DAILY ALIGNMENT", 12, Color.parseColor("#FF9E7A"), true);
            alignHdrTv.setPadding(0, 0, 0, ui.dp(8));
            metersCard.addView(alignHdrTv);

            View[] barsOut = new View[2];
            loveValTv = addScoreBar(metersCard, "Love & Harmony", UiTokens.CORAL, barsOut);
            loveBarFill = barsOut[0];
            careerValTv = addScoreBar(metersCard, "Career & Focus", UiTokens.CYAN, barsOut);
            careerBarFill = barsOut[0];
            wellnessValTv = addScoreBar(metersCard, "Energy & Vitality", UiTokens.MINT, barsOut);
            wellnessBarFill = barsOut[0];

            TextView ownTv = ui.makeLabel("For daily reflection & entertainment only · © 2026 Dhruv Aggarwal", 12f, UiTokens.TEXT_TERTIARY, false);
            ownTv.setPadding(0, ui.dp(6), 0, 0);
            metersCard.addView(ownTv);
            rightCol.addView(metersCard, mcLp);

            bodySplit.addView(leftCard);
            bodySplit.addView(rightCol);
            inner.addView(bodySplit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            panelScroll.addView(inner);
            root.addView(panelScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            applyOrientation();
            renderPayload(ui.sync.horoscopeData != null
                ? ui.sync.horoscopeData
                : SyncEngine.buildOfflineHoroscope(ui.sync.horoscopeSign, ui.sync.horoscopeBirthdate));
        }

        private TextView makeTraitChip(String txt) {
            TextView tr = ui.makeLabel(txt, 12f, UiTokens.TEXT_SECONDARY, true);
            tr.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            tr.setBackground(roundRect(UiTokens.GRAPHITE, UiTokens.HAIRLINE_10, ui.dp(999), ui.dp(1)));
            return tr;
        }

        private TextView addMiniStat(LinearLayout parent, String label, String val, int accent, float weight) {
            LinearLayout box = new LinearLayout(ui.ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
            box.setBackground(UiTokens.nocturneCard(ui.ctx, 18));
            TextView lblTv = ui.makeLabel(label, 12f, UiTokens.TEXT_SECONDARY, true);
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
            row.setPadding(0, ui.dp(4), 0, ui.dp(4));
            TextView nameTv = ui.makeLabel(title, 13.5f, UiTokens.TEXT_PRIMARY, true);
            TextView pctTv = ui.makeLabel("85%", 13.5f, color, true);
            UiTokens.applyTabular(pctTv);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(pctTv);
            parent.addView(row);

            FrameLayout track = new FrameLayout(ui.ctx);
            track.setBackground(roundRect(UiTokens.GRAPHITE, Color.TRANSPARENT, ui.dp(999), 0));
            View fill = new View(ui.ctx);
            fill.setBackground(roundRect(color, Color.TRANSPARENT, ui.dp(999), 0));
            track.addView(fill, new FrameLayout.LayoutParams(ui.dp(120), ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(10));
            tLp.bottomMargin = ui.dp(8);
            parent.addView(track, tLp);
            fillOut[0] = fill;
            return pctTv;
        }

        private int lastLovePct = 85, lastCareerPct = 88, lastWellnessPct = 84;

        public void onOrientationChanged() {
            isPortrait = ui.ctx.getResources().getConfiguration().screenHeightDp > ui.ctx.getResources().getConfiguration().screenWidthDp;
            applyOrientation();
            setBarWidth(loveBarFill, lastLovePct);
            setBarWidth(careerBarFill, lastCareerPct);
            setBarWidth(wellnessBarFill, lastWellnessPct);
        }

        private void applyOrientation() {
            if (isPortrait) {
                bodySplit.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lLp.bottomMargin = ui.dp(12);
                leftCard.setLayoutParams(lLp);
                leftCard.setMinimumHeight(ui.dp(240));
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                bodySplit.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.58f);
                lLp.rightMargin = ui.dp(12);
                leftCard.setLayoutParams(lLp);
                leftCard.setMinimumHeight(ui.dp(360));
                rightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.42f));
            }
        }

        private void loadSign(boolean force) {
            final long seq = ++reqSeq;
            final String curSign = OfflineHoroscope.normalizeSign(ui.sync.horoscopeSign);
            final String curToday = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            refBtn.setText("Loading...");
            ui.sync.loadHoroscope(curSign, force, new SyncEngine.DataCallback<JSONObject>() {
                @Override public void onResult(JSONObject res) {
                    refBtn.setText("Refresh");
                    if (seq != reqSeq || res == null) return;
                    String respSign = OfflineHoroscope.normalizeSign(res.optString("sign", curSign));
                    String respDateKey = res.optString("dateKey", curToday);
                    if (OfflineHoroscope.shouldAcceptResponse(respSign, respDateKey, ui.sync.horoscopeSign, curToday)) {
                        renderPayload(res);
                    }
                }
            });
        }

        private void setBarWidth(final View fill, final int pct) {
            if (fill == null || !(fill.getParent() instanceof View)) return;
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
            String signName = h.optString("name", "Scorpio");
            String bdate = ui.sync.horoscopeBirthdate;
            String cacheDate = h.optString("date", "Today");
            setIfDiff(eyeTv, bdate.length() > 0 ? ("MY DAILY HOROSCOPE · BORN " + bdate.toUpperCase(Locale.US)) : "MY DAILY HOROSCOPE");
            setIfDiff(titleTv, signName);
            setIfDiff(bdayBadge, (bdate.length() > 0 ? bdate.toUpperCase(Locale.US) + " · " : "") + signName.toUpperCase(Locale.US));
            setIfDiff(dateTv, cacheDate + " · Cached daily guidance");
            setIfDiff(symbolTv, h.optString("symbol", "\u264F"));
            setIfDiff(signNameTv, signName);
            String el = h.optString("element", "Water");
            String pl = h.optString("planet", "Pluto");
            setIfDiff(signDatesTv, h.optString("dates", "Oct 23 - Nov 21") + " · " + el + " · " + pl);
            setIfDiff(trait1Tv, el.toUpperCase(Locale.US) + " ELEMENT");
            setIfDiff(trait2Tv, pl.toUpperCase(Locale.US));
            setIfDiff(alignHdrTv, signName.toUpperCase(Locale.US) + " DAILY ALIGNMENT");

            boolean live = "live".equals(h.optString("source", ""));
            setIfDiff(sourceBadgeTv, live ? "Live · " + cacheDate : "Offline daily reading · " + cacheDate);
            setIfDiff(readingTv, h.optString("horoscope", ""));
            setIfDiff(luckyNumTv, String.valueOf(h.optInt("luckyNumber", 7)));
            setIfDiff(luckyColorTv, h.optString("luckyColor", "Gold"));
            setIfDiff(moodTv, h.optString("mood", "Focused"));
            int love = h.optInt("love", 85);
            int career = h.optInt("career", 88);
            int wellness = h.optInt("wellness", 84);
            lastLovePct = love;
            lastCareerPct = career;
            lastWellnessPct = wellness;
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
            String normSign = OfflineHoroscope.normalizeSign(ui.sync.horoscopeSign);
            if (!loadedOnce || (ui.sync.horoscopeData == null)
                || !normSign.equalsIgnoreCase(ui.sync.horoscopeData.optString("sign", ""))) {
                loadedOnce = true;
                renderPayload(SyncEngine.buildOfflineHoroscope(ui.sync.horoscopeSign, ui.sync.horoscopeBirthdate));
                loadSign(false);
            } else {
                renderPayload(ui.sync.horoscopeData);
            }
        }
    }
}
