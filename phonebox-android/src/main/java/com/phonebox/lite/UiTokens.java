package com.phonebox.lite;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * "Nocturne Glass / Living Ink" design tokens, accessible touch/focus primitives,
 * and reusable common UI state components (Loading, Empty, Offline, Error, Sync Pending).
 * Compatible with Android 4.2.2 (API 17+).
 */
public final class UiTokens {

    // Living Ink Surfaces
    public static final int BASE_INK = Color.parseColor("#07090E");
    public static final int RAISED_INK = Color.parseColor("#11151D");
    public static final int GRAPHITE = Color.parseColor("#1B202A");
    public static final int DOCK_SURFACE = Color.parseColor("#F011151D");

    // Contrast-verified Text (all >= 4.5:1 on Graphite/Raised Ink)
    public static final int TEXT_PRIMARY = Color.parseColor("#F6F7FA");
    public static final int TEXT_SECONDARY = Color.parseColor("#A6AFBF");
    public static final int TEXT_TERTIARY = Color.parseColor("#8C96A8");

    // Instrument Accents
    public static final int CORAL = Color.parseColor("#FF675C");
    public static final int CYAN = Color.parseColor("#64D8FF");
    public static final int VIOLET = Color.parseColor("#8B7CFF");
    public static final int MINT = Color.parseColor("#65E6B4");
    public static final int CRIMSON = Color.parseColor("#C22539");
    public static final int CRIMSON_DEEP = Color.parseColor("#6D1221");
    public static final int GOLD = Color.parseColor("#F2C66D");

    // Hairlines (10-16% white alpha)
    public static final int HAIRLINE_10 = Color.parseColor("#1AFFFFFF");
    public static final int HAIRLINE_14 = Color.parseColor("#24FFFFFF");
    public static final int HAIRLINE_16 = Color.parseColor("#29FFFFFF");

    // Spacing scale (dp)
    public static final int SP_4 = 4;
    public static final int SP_8 = 8;
    public static final int SP_12 = 12;
    public static final int SP_16 = 16;
    public static final int SP_20 = 20;
    public static final int SP_24 = 24;
    public static final int SP_32 = 32;
    public static final int DOCK_CLEARANCE_DP = 72;

    private UiTokens() {}

    public static int dp(Context ctx, int value) {
        float d = ctx.getResources().getDisplayMetrics().density;
        return Math.max(1, Math.round(value * d));
    }

    public static Typeface safeTypeface(String family, Typeface fallback) {
        try {
            Typeface tf = Typeface.create(family, Typeface.NORMAL);
            return tf != null ? tf : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static Typeface typefaceLight() {
        return safeTypeface("sans-serif-light", Typeface.SANS_SERIF);
    }

    public static Typeface typefaceMedium() {
        if (Build.VERSION.SDK_INT >= 21) {
            return Api21Compat.typefaceMedium();
        }
        return Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    }

    public static Typeface typefaceRegular() {
        return Typeface.SANS_SERIF;
    }

    public static void applyTabular(TextView tv) {
        if (tv != null && Build.VERSION.SDK_INT >= 21) {
            try {
                Api21Compat.setFontFeatureSettings(tv, "tnum");
            } catch (Throwable ignored) {}
        }
    }

    private static final class Api21Compat {
        static Typeface typefaceMedium() {
            try {
                Typeface tf = Typeface.create("sans-serif-medium", Typeface.NORMAL);
                return tf != null ? tf : Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
            } catch (Throwable ignored) {
                return Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
            }
        }

        static void setFontFeatureSettings(TextView tv, String settings) {
            tv.setFontFeatureSettings(settings);
        }
    }

    public static float safeCaptionSp(float sp) {
        return Math.max(12f, sp);
    }

    public static GradientDrawable surface(int fillTop, int fillBot, int strokeColor, int radiusPx, int strokePx) {
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{fillTop, fillBot});
        gd.setCornerRadius(radiusPx);
        if (strokePx > 0) gd.setStroke(strokePx, strokeColor);
        return gd;
    }

    public static GradientDrawable nocturneCard(Context ctx, int radiusDp) {
        return surface(RAISED_INK, BASE_INK, HAIRLINE_14, dp(ctx, radiusDp), dp(ctx, 1));
    }

    /** Focus-ring + pressed + disabled aware background drawable for API 17+. */
    public static Drawable controlDrawable(Context ctx, int normalFill, int pressedFill, int strokeColor, int radiusDp) {
        int r = dp(ctx, radiusDp);
        int s = dp(ctx, 1);
        int focusStroke = dp(ctx, 2);

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(pressedFill);
        focused.setCornerRadius(r);
        focused.setStroke(focusStroke, CYAN);

        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(pressedFill);
        pressed.setCornerRadius(r);
        pressed.setStroke(s, HAIRLINE_16);

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(normalFill);
        normal.setCornerRadius(r);
        if (strokeColor != Color.TRANSPARENT) normal.setStroke(s, strokeColor);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public static void enforceTouchTarget(Context ctx, View v, int minWdp, int minHdp) {
        if (v == null) return;
        int w = dp(ctx, Math.max(48, minWdp));
        int h = dp(ctx, Math.max(48, minHdp));
        v.setMinimumWidth(w);
        v.setMinimumHeight(h);
        if (v instanceof TextView) {
            ((TextView) v).setMinWidth(w);
            ((TextView) v).setMinHeight(h);
        }
    }

    public static void makeFocusable(View v) {
        if (v != null) {
            v.setFocusable(true);
            v.setClickable(true);
        }
    }

    public static void setDecorative(View v) {
        if (v != null && Build.VERSION.SDK_INT >= 16) {
            v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    public static void announce(View anchor, CharSequence text) {
        if (anchor != null && text != null && Build.VERSION.SDK_INT >= 16) {
            try {
                anchor.announceForAccessibility(text);
            } catch (Throwable ignored) {}
        }
    }

    public static boolean isTouchExplorationEnabled(Context ctx) {
        try {
            AccessibilityManager am = (AccessibilityManager) ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            return am != null && am.isEnabled() && am.isTouchExplorationEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Button makeActionButton(Context ctx, String label, int bg, int fg, int radiusDp, String contentDesc) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(typefaceMedium());
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(ctx, 16), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10));
        int luminance = (Color.red(bg) * 299 + Color.green(bg) * 587 + Color.blue(bg) * 114) / 1000;
        int pressed = luminance > 180
            ? Color.argb(
                Color.alpha(bg),
                Math.max(0, Color.red(bg) - 24),
                Math.max(0, Color.green(bg) - 24),
                Math.max(0, Color.blue(bg) - 24))
            : Color.argb(
                Math.min(255, Color.alpha(bg) + 28),
                Math.min(255, Color.red(bg) + 22),
                Math.min(255, Color.green(bg) + 22),
                Math.min(255, Color.blue(bg) + 22));
        b.setBackground(controlDrawable(ctx, bg, pressed, HAIRLINE_14, radiusDp));
        enforceTouchTarget(ctx, b, 48, 48);
        makeFocusable(b);
        b.setContentDescription(contentDesc != null ? contentDesc : label);
        return b;
    }

    /** Persistent small badge for Offline / Sync Pending / Synced / Conflict status (icon+text, not color alone). */
    public static final class StatusBadge extends LinearLayout {
        private final TextView iconTv;
        private final TextView labelTv;

        public StatusBadge(Context ctx) {
            super(ctx);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
            setBackground(surface(GRAPHITE, RAISED_INK, HAIRLINE_14, dp(ctx, 999), dp(ctx, 1)));

            iconTv = new TextView(ctx);
            iconTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            iconTv.setTypeface(typefaceMedium());
            iconTv.setPadding(0, 0, dp(ctx, 6), 0);

            labelTv = new TextView(ctx);
            labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            labelTv.setTypeface(typefaceMedium());
            labelTv.setTextColor(TEXT_PRIMARY);
            labelTv.setSingleLine(true);
            labelTv.setEllipsize(TextUtils.TruncateAt.END);

            addView(iconTv);
            addView(labelTv);
        }

        public void setOffline(String lastUpdated) {
            iconTv.setText("\u25CB");
            iconTv.setTextColor(GOLD);
            String txt = (lastUpdated != null && lastUpdated.length() > 0)
                ? ("Offline · Last sync " + lastUpdated)
                : "Offline · Local features active";
            labelTv.setText(txt);
            labelTv.setTextColor(TEXT_PRIMARY);
            setContentDescription(txt);
        }

        public void setSyncState(String stateText, int accentColor, String glyph) {
            iconTv.setText(glyph);
            iconTv.setTextColor(accentColor);
            labelTv.setText(stateText);
            labelTv.setTextColor(TEXT_PRIMARY);
            setContentDescription(stateText);
        }
    }

    /** Reusable Empty / Error / Offline state card with explanation, optional diag code, and 48dp CTA. */
    public static final class StateCard extends LinearLayout {
        private final TextView titleTv;
        private final TextView bodyTv;
        private final TextView codeTv;
        public final Button actionBtn;

        public StateCard(Context ctx, String title, String body, String buttonLabel, View.OnClickListener onAction) {
            super(ctx);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(dp(ctx, 20), dp(ctx, 20), dp(ctx, 20), dp(ctx, 20));
            setBackground(nocturneCard(ctx, 22));

            titleTv = new TextView(ctx);
            titleTv.setText(title);
            titleTv.setTextColor(TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            titleTv.setTypeface(typefaceMedium());
            titleTv.setGravity(Gravity.CENTER);
            addView(titleTv);

            bodyTv = new TextView(ctx);
            bodyTv.setText(body);
            bodyTv.setTextColor(TEXT_SECONDARY);
            bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            bodyTv.setGravity(Gravity.CENTER);
            bodyTv.setPadding(0, dp(ctx, 8), 0, dp(ctx, 14));
            addView(bodyTv);

            codeTv = new TextView(ctx);
            codeTv.setTextColor(TEXT_TERTIARY);
            codeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            codeTv.setVisibility(View.GONE);
            codeTv.setPadding(0, 0, 0, dp(ctx, 10));
            addView(codeTv);

            actionBtn = makeActionButton(ctx, buttonLabel != null ? buttonLabel : "Retry", GRAPHITE, TEXT_PRIMARY, 14, buttonLabel);
            if (onAction != null) actionBtn.setOnClickListener(onAction);
            actionBtn.setVisibility(buttonLabel != null ? View.VISIBLE : View.GONE);
            addView(actionBtn, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        public void update(String title, String body, String diagCode, String btnText) {
            titleTv.setText(title);
            bodyTv.setText(body);
            if (diagCode != null && diagCode.length() > 0) {
                codeTv.setText("Code: " + SessionAuth.redactSecrets(diagCode));
                codeTv.setVisibility(View.VISIBLE);
            } else {
                codeTv.setVisibility(View.GONE);
            }
            if (btnText != null) {
                actionBtn.setText(btnText);
                actionBtn.setContentDescription(btnText);
                actionBtn.setVisibility(View.VISIBLE);
            } else {
                actionBtn.setVisibility(View.GONE);
            }
        }
    }

    /** Low-motion loading placeholder: static in Eco/Reduced Motion, gentle pulse in Balanced/Visual. */
    public static final class LoadingShimmer extends View {
        private ValueAnimator anim;
        private boolean animated = false;

        public LoadingShimmer(Context ctx) {
            super(ctx);
            setBackground(surface(GRAPHITE, RAISED_INK, HAIRLINE_10, dp(ctx, 14), dp(ctx, 1)));
            setDecorative(this);
        }

        public void setAnimated(boolean enable) {
            this.animated = enable;
            if (!enable) {
                stopAnim();
                setAlpha(0.75f);
            } else if (isShown()) {
                startAnim();
            }
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility != VISIBLE || !isShown()) {
                stopAnim();
            } else if (animated) {
                startAnim();
            }
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility != VISIBLE) {
                stopAnim();
            } else if (animated && isShown()) {
                startAnim();
            }
        }

        private void startAnim() {
            if (anim != null || !animated) return;
            anim = ValueAnimator.ofFloat(0.45f, 0.90f);
            anim.setDuration(1100L);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setRepeatMode(ValueAnimator.REVERSE);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    setAlpha((Float) a.getAnimatedValue());
                }
            });
            anim.start();
        }

        private void stopAnim() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            stopAnim();
            super.onDetachedFromWindow();
        }
    }
}
