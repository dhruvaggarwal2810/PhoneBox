package com.phonebox.lite;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Pure native Android Canvas renderer (API 17+) for EMO & Eilik desk robot companions.
 */
public final class RobotCanvasView extends View {
    public interface SpeechListener { void onSpeech(String text); }

    private static final class Particle {
        String glyph;
        float x, y, vx, vy, life;
        int color;
    }

    private final SyncEngine sync;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final Path path = new Path();
    private final Random rng = new Random();
    private final List<Particle> particles = new ArrayList<Particle>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Typeface tfBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);

    private Shader bgShader, auraCyanShader, auraLoveShader, eilikBaseShader, eilikTorsoShader, eilikHeadShader, emoCubeShader, emoBezelShader;
    private Shader furCreamShader, furCaramelShader, pandaWhiteShader;
    private float cachedSc = 1f;
    private String lastSpeech = "";

    private SpeechListener speechListener;
    public static final String[] PET_STYLES = {"emo", "eilik", "mochi", "biscuit", "boba"};
    private String botStyle = "emo"; // "emo" | "eilik" | "mochi" | "biscuit" | "boba"
    private String mode = "auto";
    private String mood = "happy";
    private long moodUntil = 0L;
    private long petUntil = 0L;
    private boolean running = false;

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            invalidate();
            String perf = sync.getPerfMode();
            long ms = "eco".equals(perf) ? 180L : ("visual".equals(perf) ? 33L : 48L);
            handler.postDelayed(this, ms);
        }
    };

    public RobotCanvasView(Context ctx, SyncEngine sync) {
        super(ctx);
        this.sync = sync;
        this.botStyle = sync.getPrefs().getString("robot_style", "emo");
    }

    public void setSpeechListener(SpeechListener l) { this.speechListener = l; }
    public String getBotStyle() { return botStyle; }

    public void setBotStyle(String style) {
        this.botStyle = style != null ? style : "emo";
        sync.getPrefs().edit().putString("robot_style", this.botStyle).apply();
        spawn("★", 6, Color.parseColor("#ffd60a"));
        emitSpeech(petGreeting(this.botStyle));
        invalidate();
    }

    public void toggleBotStyle() {
        int nextIdx = 0;
        for (int i = 0; i < PET_STYLES.length; i++) {
            if (PET_STYLES[i].equals(botStyle)) {
                nextIdx = (i + 1) % PET_STYLES.length;
                break;
            }
        }
        setBotStyle(PET_STYLES[nextIdx]);
    }

    private String petGreeting(String s) {
        if ("eilik".equals(s)) return "Hi! I'm Eilik ♥";
        if ("mochi".equals(s)) return "Purr~ I'm Mochi Kitty ♥";
        if ("biscuit".equals(s)) return "Woof! Biscuit is happy ★";
        if ("boba".equals(s)) return "Cozy Boba Panda vibes ♪";
        return "Yo! EMO on skateboard ♪";
    }

    public void setGesture(String nextMode) {
        this.mode = nextMode;
        if (!"auto".equals(nextMode)) {
            this.mood = nextMode;
            this.moodUntil = System.currentTimeMillis() + 9000L;
            if ("love".equals(nextMode)) spawn("♥", 6, Color.parseColor("#ff5e8a"));
            else if ("sparkle".equals(nextMode)) spawn("★", 6, Color.parseColor("#ffd60a"));
            else if ("dance".equals(nextMode)) spawn("♪", 5, Color.parseColor("#3bf0ff"));
            else if ("sleepy".equals(nextMode)) spawn("Z", 3, Color.parseColor("#aaaaff"));
        }
        String label = "wave".equals(nextMode) ? "*wave* Hi there!" : "love".equals(nextMode) ? "Aww thank you ♥"
            : "dance".equals(nextMode) ? "Dance party! ♪" : "wink".equals(nextMode) ? "Wink! Looking sharp"
            : "sparkle".equals(nextMode) ? "Shiny ideas ★" : "sleepy".equals(nextMode) ? "Nap mode... zZz"
            : "Auto mood active ♪";
        emitSpeech(label);
        invalidate();
    }

    public void setActive(boolean active) {
        if (active == running) return;
        running = active;
        handler.removeCallbacks(loop);
        if (active) handler.post(loop);
    }

    @Override
    protected void onSizeChanged(int pw, int ph, int oldw, int oldh) {
        super.onSizeChanged(pw, ph, oldw, oldh);
        if (pw <= 0 || ph <= 0) return;
        float sc = Math.min(pw / 520f, ph / 350f);
        cachedSc = sc;
        float cx = pw / 2f, cy = ph * 0.43f, bodyY = cy + 88f * sc, baseY = bodyY + 58f * sc;
        float hH = 144f * sc, cW = 166f * sc, cH = 148f * sc;
        bgShader = new RadialGradient(pw * 0.5f, ph * 0.42f, Math.max(pw, ph) * 0.72f,
            Color.parseColor("#1a2b46"), Color.parseColor("#0a0d15"), Shader.TileMode.CLAMP);
        auraCyanShader = new RadialGradient(cx, cy + 12f * sc, 190f * sc, Color.argb(64, 59, 240, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP);
        auraLoveShader = new RadialGradient(cx, cy + 12f * sc, 190f * sc, Color.argb(72, 255, 94, 138), Color.TRANSPARENT, Shader.TileMode.CLAMP);
        eilikBaseShader = new LinearGradient(cx, baseY - 12f * sc, cx, baseY + 12f * sc, Color.parseColor("#f5f8fc"), Color.parseColor("#bcc6d4"), Shader.TileMode.CLAMP);
        eilikTorsoShader = new LinearGradient(cx - 60f * sc, bodyY - 40f * sc, cx + 60f * sc, bodyY + 56f * sc, Color.WHITE, Color.parseColor("#c3cedc"), Shader.TileMode.CLAMP);
        eilikHeadShader = new LinearGradient(cx, cy - hH / 2f, cx, cy + hH / 2f, Color.WHITE, Color.parseColor("#c3cedc"), Shader.TileMode.CLAMP);
        emoCubeShader = new LinearGradient(0, -cH / 2f, 0, cH / 2f, Color.parseColor("#363448"), Color.parseColor("#1e1d2a"), Shader.TileMode.CLAMP);
        emoBezelShader = new LinearGradient(-cW * 0.4f, -cH * 0.4f, cW * 0.4f, cH * 0.4f, Color.parseColor("#d2d7e0"), Color.parseColor("#8c92a0"), Shader.TileMode.CLAMP);
        furCreamShader = new LinearGradient(cx, cy - 80f * sc, cx, bodyY + 60f * sc, Color.parseColor("#fffaf0"), Color.parseColor("#e7d8c5"), Shader.TileMode.CLAMP);
        furCaramelShader = new LinearGradient(cx, cy - 80f * sc, cx, bodyY + 60f * sc, Color.parseColor("#fad089"), Color.parseColor("#d68a3e"), Shader.TileMode.CLAMP);
        pandaWhiteShader = new LinearGradient(cx, cy - 80f * sc, cx, bodyY + 60f * sc, Color.parseColor("#ffffff"), Color.parseColor("#dce3ec"), Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDetachedFromWindow() {
        setActive(false);
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP) {
            petUntil = System.currentTimeMillis() + 3600L;
            spawn("♥", 7, Color.parseColor("#ff5e8a"));
            emitSpeech("Hehe! That tickles ♥");
            invalidate();
        }
        return true;
    }

    private void emitSpeech(String s) {
        if (s != null && !s.equals(lastSpeech)) {
            lastSpeech = s;
            if (speechListener != null) speechListener.onSpeech(s);
        }
    }

    private void spawn(String glyph, int count, int color) {
        for (int i = 0; i < count; i++) {
            Particle pt = new Particle();
            pt.glyph = glyph; pt.color = color; pt.life = 1f;
            pt.x = 0.28f + rng.nextFloat() * 0.44f;
            pt.y = 0.36f + rng.nextFloat() * 0.22f;
            pt.vx = (rng.nextFloat() - 0.5f) * 0.008f;
            pt.vy = -0.005f - rng.nextFloat() * 0.008f;
            particles.add(pt);
        }
        while (particles.size() > 26) particles.remove(0);
    }

    @Override
    protected void onDraw(Canvas c) {
        int pw = getWidth(), ph = getHeight();
        if (pw <= 0 || ph <= 0) return;
        long now = System.currentTimeMillis();
        float t = now / 1000f;
        boolean playing = sync.mediaAvailable && "Playing".equals(sync.mediaStatus);
        String activeMood = mood;

        if ("auto".equals(mode)) {
            if (now < petUntil) activeMood = "love";
            else if (playing) { activeMood = "dance"; emitSpeech("Vibing to " + sync.mediaTitle + " ♪"); }
            else if (sync.focusEndMs > 0) { activeMood = "sparkle"; emitSpeech("Stay focused! You got this ★"); }
            else if (now > moodUntil) {
                String[] pool = {"happy", "wave", "wink", "sparkle", "love"};
                activeMood = pool[(int) (t / 7) % pool.length];
                mood = activeMood;
                moodUntil = now + 6800L;
                emitSpeech("wave".equals(mood) ? "*wave* Hello friend!" : "love".equals(mood) ? "Happy to keep you company ♥"
                    : "wink".equals(mood) ? "Hehe! Tap me anytime" : "sparkle".equals(mood) ? "Ready for ideas ★"
                    : "Hi! Tap me for cute gestures ♪");
            }
        } else if (now > moodUntil && !"sleepy".equals(mode) && !"dance".equals(mode)) {
            mode = "auto";
        }

        // Background gradient (cached in onSizeChanged)
        p.setShader(bgShader);
        c.drawRect(0, 0, pw, ph, p);
        p.setShader(null);

        float sc = cachedSc;
        boolean isEilik = "eilik".equals(botStyle);
        float beat = "dance".equals(activeMood) ? (float) Math.abs(Math.sin(t * 7.5)) : (playing ? (float) Math.abs(Math.sin(t * 5.2)) : 0f);
        float hop = now < petUntil ? -(float) Math.abs(Math.sin(t * 10)) * 12f * sc : 0f;
        float bobY = ("dance".equals(activeMood) ? (float) Math.sin(t * 7.5) * 8f * sc : (float) Math.sin(t * 2.2) * 4.5f * sc) + hop;
        float baseCx = pw / 2f, baseCy = ph * 0.43f;
        float cx = baseCx, cy = baseCy + bobY;
        int accent = "love".equals(activeMood) ? Color.parseColor("#ff5e8a")
            : "sparkle".equals(activeMood) ? Color.parseColor("#ffd60a")
            : "sleepy".equals(activeMood) ? Color.parseColor("#9f9bff")
            : Color.parseColor("#3bf0ff");

        // Starfield ambient specks
        if (!"eco".equals(sync.getPerfMode())) {
            for (int si = 0; si < 8; si++) {
                float sx = ((float) Math.sin(si * 12.7 + t * 0.28) * 0.42f + 0.5f) * pw;
                float sy = ((float) Math.cos(si * 9.3 + t * 0.22) * 0.36f + 0.45f) * ph;
                int a = Math.round((0.14f + 0.22f * (float) Math.abs(Math.sin(t * 1.8 + si))) * 255);
                p.setColor(Color.argb(a, 130, 235, 255));
                c.drawCircle(sx, sy, (1.6f + (si % 3) * 0.9f) * sc, p);
            }
        }

        // Ambient aura glow (translated cleanly with cached Shader)
        c.save();
        c.translate(0, bobY);
        p.setShader("love".equals(activeMood) ? auraLoveShader : auraCyanShader);
        c.drawCircle(baseCx, baseCy + 12f * sc, 190f * sc, p);
        p.setShader(null);

        // Tap ripple
        if (now < petUntil) {
            float rfFrac = (1f - (petUntil - now) / 3600f) * 4f % 1f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3f * sc);
            p.setColor(Color.argb(Math.round(160 * (1f - rfFrac)), 255, 94, 138));
            c.drawCircle(baseCx, baseCy + 12f * sc, (80f + rfFrac * 140f) * sc, p);
            p.setStyle(Paint.Style.FILL);
        }

        if ("eilik".equals(botStyle)) {
            drawEilik(c, baseCx, baseCy, sc, t, activeMood, accent, now);
        } else if ("mochi".equals(botStyle)) {
            drawMochiKitty(c, baseCx, baseCy, sc, t, activeMood, accent, now);
        } else if ("biscuit".equals(botStyle)) {
            drawBiscuitPuppy(c, baseCx, baseCy, sc, t, activeMood, accent, now);
        } else if ("boba".equals(botStyle)) {
            drawBobaPanda(c, baseCx, baseCy, sc, t, activeMood, accent, now);
        } else {
            drawEmo(c, baseCx, baseCy - bobY, ph, bobY, sc, t, beat, activeMood, accent, now);
        }
        c.restore();

        // Autonomous ambient particles
        if ("dance".equals(activeMood) && rng.nextFloat() < 0.08f) spawn("♪", 1, Color.parseColor("#3bf0ff"));
        else if ("love".equals(activeMood) && rng.nextFloat() < 0.07f) spawn("♥", 1, Color.parseColor("#ff5e8a"));
        else if ("sparkle".equals(activeMood) && rng.nextFloat() < 0.08f) spawn("★", 1, Color.parseColor("#ffd60a"));
        else if ("sleepy".equals(activeMood) && rng.nextFloat() < 0.05f) spawn("Z", 1, Color.parseColor("#aaaaff"));

        p.setTypeface(tfBold);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(20f * sc);
        for (int i = particles.size() - 1; i >= 0; i--) {
            Particle pt = particles.get(i);
            pt.x += pt.vx; pt.y += pt.vy; pt.life -= 0.025f;
            if (pt.life <= 0) { particles.remove(i); continue; }
            p.setColor(Color.argb(Math.round(pt.life * 255), Color.red(pt.color), Color.green(pt.color), Color.blue(pt.color)));
            c.drawText(pt.glyph, pt.x * pw, pt.y * ph, p);
        }
        p.setAlpha(255);
    }

    private void drawEilik(Canvas c, float cx, float cy, float sc, float t, String mood, int accent, long now) {
        float bodyY = cy + 88f * sc, baseY = bodyY + 58f * sc;
        p.setColor(Color.argb(115, 0, 0, 0));
        rf.set(cx - 114f * sc, baseY - 8f * sc, cx + 114f * sc, baseY + 24f * sc);
        c.drawOval(rf, p);
        p.setShader(eilikBaseShader);
        rf.set(cx - 102f * sc, baseY - 15f * sc, cx + 102f * sc, baseY + 15f * sc);
        c.drawOval(rf, p);
        p.setShader(null);

        // Waving left arm & hanging right arm
        c.save();
        c.translate(cx - 56f * sc, bodyY - 14f * sc);
        float waveL = (float) Math.toDegrees("wave".equals(mood) ? (2.34 + Math.sin(t * 9) * 0.28) : (2.32 + Math.sin(t * 2.2) * 0.14));
        c.rotate(waveL);
        p.setColor(Color.parseColor("#edf2f7"));
        rf.set(-12f * sc, -4f * sc, 14f * sc, 64f * sc); c.drawRoundRect(rf, 13f * sc, 13f * sc, p);
        p.setColor(Color.parseColor("#6fd8cc"));
        rf.set(5f * sc, 4f * sc, 14f * sc, 58f * sc); c.drawRoundRect(rf, 4.5f * sc, 4.5f * sc, p);
        c.restore();

        c.save();
        c.translate(cx + 58f * sc, bodyY - 16f * sc);
        c.rotate((float) Math.toDegrees("dance".equals(mood) ? (-0.28 - Math.sin(t * 7.5) * 0.32) : (-0.2 + Math.sin(t * 2.1) * 0.08)));
        p.setColor(Color.parseColor("#edf2f7"));
        rf.set(-12f * sc, -4f * sc, 14f * sc, 62f * sc); c.drawRoundRect(rf, 13f * sc, 13f * sc, p);
        p.setColor(Color.parseColor("#6fd8cc"));
        rf.set(4f * sc, 4f * sc, 13f * sc, 56f * sc); c.drawRoundRect(rf, 4.5f * sc, 4.5f * sc, p);
        c.restore();

        // Torso
        p.setShader(eilikTorsoShader);
        rf.set(cx - 60f * sc, bodyY - 52f * sc, cx + 60f * sc, bodyY + 60f * sc); c.drawOval(rf, p);
        p.setShader(null);
        p.setColor(Color.parseColor("#202632"));
        rf.set(cx - 24f * sc, bodyY - 46f * sc, cx + 24f * sc, bodyY - 34f * sc); c.drawRoundRect(rf, 6f * sc, 6f * sc, p);
        p.setColor(Color.parseColor("#6fd8cc"));
        rf.set(cx - 32f * sc, bodyY - 38f * sc, cx + 32f * sc, bodyY - 20f * sc); c.drawRoundRect(rf, 9f * sc, 9f * sc, p);
        rf.set(cx - 10f * sc, bodyY - 32f * sc, cx + 10f * sc, bodyY + 4f * sc); c.drawRoundRect(rf, 10f * sc, 10f * sc, p);
        p.setColor(Color.argb(140, 22, 38, 44));
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(12f * sc);
        c.drawText("Eilik", cx + 16f * sc, bodyY - 6f * sc, p);

        // Dome Head + mint top cap + dark visor
        float hW = 180f * sc, hH = 144f * sc;
        p.setShader(eilikHeadShader);
        rf.set(cx - hW / 2f, cy - hH / 2f, cx + hW / 2f, cy + hH / 2f); c.drawRoundRect(rf, 64f * sc, 64f * sc, p);
        p.setShader(null);
        p.setColor(Color.parseColor("#6fd8cc"));
        rf.set(cx - 44f * sc, cy - hH / 2f - 2f * sc, cx + 44f * sc, cy - hH / 2f + 9f * sc); c.drawRoundRect(rf, 5f * sc, 5f * sc, p);
        p.setColor(Color.parseColor("#11151d"));
        rf.set(cx - 68f * sc, cy - 38f * sc, cx + 68f * sc, cy + 54f * sc); c.drawRoundRect(rf, 44f * sc, 44f * sc, p);
        drawEyesAndCheeks(c, cx - 28f * sc, cx + 28f * sc, cy + 4f * sc, false, cx, cy + 8f * sc, sc, t, mood, accent, now);
    }

    private void drawEmo(Canvas c, float cx, float cy, int ph, float bobY, float sc, float t, float beat, String mood, int accent, long now) {
        float boardY = ph * 0.84f - bobY;
        float tiltDeg = (float) Math.toDegrees("dance".equals(mood) ? Math.sin(t * 7.5) * 0.04 : Math.sin(t * 1.8) * 0.015);
        p.setColor(Color.argb(Math.round((0.12f + beat * 0.14f) * 255), 59, 240, 255));
        rf.set(cx - 145f * sc, boardY + 7f * sc, cx + 145f * sc, boardY + 31f * sc); c.drawOval(rf, p);
        p.setColor(Color.argb(122, 0, 0, 0));
        rf.set(cx - 128f * sc, boardY + 7f * sc, cx + 128f * sc, boardY + 29f * sc); c.drawOval(rf, p);

        c.save();
        c.translate(cx, boardY);
        c.rotate(tiltDeg);
        // Sculpted curved skateboard deck with upturned kicktails
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(Color.parseColor("#aeb5c4")); p.setStrokeWidth(10f * sc);
        path.reset();
        path.moveTo(-136f * sc, -14f * sc);
        path.quadTo(-116f * sc, 2f * sc, -88f * sc, 2f * sc);
        path.lineTo(88f * sc, 2f * sc);
        path.quadTo(116f * sc, 2f * sc, 136f * sc, -14f * sc);
        c.drawPath(path, p);
        p.setColor(Color.parseColor("#323542")); p.setStrokeWidth(5f * sc);
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);

        // Legs + boots + vertical LED pills
        float legY = (cy + bobY) + 62f * sc - boardY;
        p.setColor(Color.parseColor("#282738"));
        rf.set(-48f * sc, legY, -22f * sc, -12f * sc); c.drawRoundRect(rf, 8f * sc, 8f * sc, p);
        rf.set(22f * sc, legY, 48f * sc, -12f * sc); c.drawRoundRect(rf, 8f * sc, 8f * sc, p);
        p.setColor(Color.parseColor("#323144"));
        rf.set(-64f * sc, -30f * sc, -10f * sc, -3f * sc); c.drawRoundRect(rf, 9f * sc, 9f * sc, p);
        rf.set(10f * sc, -30f * sc, 64f * sc, -3f * sc); c.drawRoundRect(rf, 9f * sc, 9f * sc, p);
        p.setColor(Color.parseColor("#5e45e6"));
        rf.set(-62f * sc, -8f * sc, -12f * sc, -3f * sc); c.drawRoundRect(rf, 2.5f * sc, 2.5f * sc, p);
        rf.set(12f * sc, -8f * sc, 62f * sc, -3f * sc); c.drawRoundRect(rf, 2.5f * sc, 2.5f * sc, p);
        p.setColor(Color.parseColor("#7c64ff"));
        rf.set(-39f * sc, -21f * sc, -35f * sc, -12f * sc); c.drawRoundRect(rf, 2f * sc, 2f * sc, p);
        rf.set(35f * sc, -21f * sc, 39f * sc, -12f * sc); c.drawRoundRect(rf, 2f * sc, 2f * sc, p);
        c.restore();

        // Head + Purple Over-Ear Headphones
        c.save();
        c.translate(cx, cy + bobY);
        c.rotate((float) Math.toDegrees("dance".equals(mood) ? Math.sin(t * 7.5) * 0.05 : Math.sin(t * 1.4) * 0.025));
        float cW = 166f * sc, cH = 148f * sc;
        p.setStyle(Paint.Style.STROKE);
        p.setColor(Color.parseColor("#4e3dd8")); p.setStrokeWidth(10f * sc);
        rf.set(-cW * 0.62f, -6f * sc - cW * 0.62f, cW * 0.62f, -6f * sc + cW * 0.62f);
        c.drawArc(rf, 184f, 172f, false, p);
        p.setColor(accent); p.setStrokeWidth(3.5f * sc);
        c.drawArc(rf, 223f, 15f, false, p);
        c.drawArc(rf, 302f, 15f, false, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.parseColor("#4e3dd8"));
        rf.set(-cW / 2f - 22f * sc, -36f * sc, -cW / 2f + 6f * sc, 36f * sc); c.drawRoundRect(rf, 13f * sc, 13f * sc, p);
        rf.set(cW / 2f - 6f * sc, -36f * sc, cW / 2f + 22f * sc, 36f * sc); c.drawRoundRect(rf, 13f * sc, 13f * sc, p);
        p.setStyle(Paint.Style.STROKE); p.setColor(accent); p.setStrokeWidth((2.4f + beat * 1.8f) * sc);
        rf.set(-cW / 2f - 17f * sc, -26f * sc, -cW / 2f - 4f * sc, 26f * sc); c.drawRoundRect(rf, 6f * sc, 6f * sc, p);
        rf.set(cW / 2f + 4f * sc, -26f * sc, cW / 2f + 17f * sc, 26f * sc); c.drawRoundRect(rf, 6f * sc, 6f * sc, p);
        p.setStyle(Paint.Style.FILL);

        // Cube head + brushed silver bezel + dark face
        p.setShader(emoCubeShader);
        rf.set(-cW / 2f, -cH / 2f, cW / 2f, cH / 2f); c.drawRoundRect(rf, 40f * sc, 40f * sc, p);
        p.setShader(emoBezelShader);
        rf.set(-cW * 0.41f, -cH * 0.39f, cW * 0.41f, cH * 0.39f); c.drawRoundRect(rf, 30f * sc, 30f * sc, p);
        p.setShader(null);
        p.setColor(Color.parseColor("#12141c"));
        rf.set(-cW * 0.37f, -cH * 0.34f, cW * 0.37f, cH * 0.34f); c.drawRoundRect(rf, 25f * sc, 25f * sc, p);
        p.setColor(Color.parseColor("#090b10"));
        c.drawCircle(0, -cH * 0.35f, 5.5f * sc, p);
        drawEyesAndCheeks(c, -28f * sc, 28f * sc, -2f * sc, true, 0f, 0f, sc, t, mood, accent, now);
        c.restore();
    }

    private void drawEyesAndCheeks(Canvas c, float eyeLX, float eyeRX, float eyeY, boolean sq, float hCx, float hCy, float sc, float t, String mood, int accent, long now) {
        int blushA = ("love".equals(mood) || now < petUntil) ? 165 : 70;
        p.setColor(Color.argb(blushA, 255, 110, 148));
        rf.set(hCx - 61f * sc, hCy + 17f * sc, hCx - 35f * sc, hCy + 31f * sc); c.drawOval(rf, p);
        rf.set(hCx + 35f * sc, hCy + 17f * sc, hCx + 61f * sc, hCy + 31f * sc); c.drawOval(rf, p);

        float blink = (t % 4.2f > 4.05f) ? 0.12f : 1.0f;
        float lx = (float) Math.sin(t * 0.95) * 5f * sc, ly = (float) Math.cos(t * 0.75) * 2.5f * sc;
        p.setColor(accent);
        if ("love".equals(mood)) {
            float ps = 1f + (float) Math.sin(t * 6.5) * 0.12f;
            p.setColor(Color.parseColor("#ff5e8a"));
            drawHeart(c, eyeLX, eyeY + 7f * sc, 20f * sc * ps);
            drawHeart(c, eyeRX, eyeY + 7f * sc, 20f * sc * ps);
        } else if ("sparkle".equals(mood)) {
            drawStar(c, eyeLX, eyeY, 20f * sc, t);
            drawStar(c, eyeRX, eyeY, 20f * sc, t);
        } else if ("sleepy".equals(mood)) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(5f * sc);
            rf.set(eyeLX - 16f * sc, eyeY - 12f * sc, eyeLX + 16f * sc, eyeY + 12f * sc); c.drawArc(rf, 10f, 160f, false, p);
            rf.set(eyeRX - 16f * sc, eyeY - 12f * sc, eyeRX + 16f * sc, eyeY + 12f * sc); c.drawArc(rf, 10f, 160f, false, p);
            p.setStyle(Paint.Style.FILL);
        } else if ("dance".equals(mood)) {
            if (sq) {
                float eb = (float) Math.sin(t * 10.5) * 3.5f * sc;
                drawSquareEye(c, eyeLX + lx * 0.6f, eyeY - 6f * sc + eb, sc, blink, accent);
                drawSquareEye(c, eyeRX + lx * 0.6f, eyeY - 6f * sc + eb, sc, blink, accent);
            } else {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(5f * sc);
                rf.set(eyeLX - 16f * sc, eyeY - 14f * sc, eyeLX + 16f * sc, eyeY + 10f * sc); c.drawArc(rf, 205f, 130f, false, p);
                rf.set(eyeRX - 16f * sc, eyeY - 14f * sc, eyeRX + 16f * sc, eyeY + 10f * sc); c.drawArc(rf, 205f, 130f, false, p);
                p.setStyle(Paint.Style.FILL);
            }
            for (int b = 0; b < 5; b++) {
                float bh = (5f + (float) Math.abs(Math.sin(t * 9.5 + b * 0.9)) * 12f) * sc;
                rf.set(hCx - 28f * sc + b * 12.5f * sc, eyeY + 25f * sc - bh / 2f, hCx - 21.5f * sc + b * 12.5f * sc, eyeY + 25f * sc + bh / 2f);
                c.drawRoundRect(rf, 3f * sc, 3f * sc, p);
            }
        } else if (sq) {
            drawSquareEye(c, eyeLX + lx, eyeY + ly, sc, blink, accent);
            drawSquareEye(c, eyeRX + lx, eyeY + ly, sc, blink, accent);
        } else {
            rf.set(eyeLX + lx - 16f * sc, eyeY + ly - 19f * sc * blink, eyeLX + lx + 16f * sc, eyeY + ly + 19f * sc * blink); c.drawOval(rf, p);
            rf.set(eyeRX + lx - 16f * sc, eyeY + ly - 19f * sc * blink, eyeRX + lx + 16f * sc, eyeY + ly + 19f * sc * blink); c.drawOval(rf, p);
        }
    }

    private void drawSquareEye(Canvas c, float ex, float ey, float sc, float blink, int accent) {
        float ew = 30f * sc, eh = 30f * sc * blink, cr = Math.min(9f * sc, eh / 2f);
        p.setColor(accent);
        rf.set(ex - ew / 2f, ey - eh / 2f, ex + ew / 2f, ey + eh / 2f);
        c.drawRoundRect(rf, cr, cr, p);
        if (blink > 0.4f) {
            p.setColor(Color.argb(115, 255, 255, 255));
            rf.set(ex - ew * 0.28f, ey - eh * 0.30f, ex + ew * 0.04f, ey - eh * 0.08f);
            c.drawRoundRect(rf, 3f * sc, 3f * sc, p);
        }
    }

    private void drawHeart(Canvas c, float hx, float hy, float sz) {
        path.reset();
        path.moveTo(hx, hy + sz * 0.35f);
        path.cubicTo(hx - sz, hy - sz * 0.4f, hx - sz * 0.5f, hy - sz * 1.1f, hx, hy - sz * 0.4f);
        path.cubicTo(hx + sz * 0.5f, hy - sz * 1.1f, hx + sz, hy - sz * 0.4f, hx, hy + sz * 0.35f);
        c.drawPath(path, p);
    }

    private void drawStar(Canvas c, float sx, float sy, float r, float t) {
        path.reset();
        for (int i = 0; i < 8; i++) {
            double ang = i * Math.PI / 4 + t * 1.5;
            float rad = (i % 2 == 0) ? r : r * 0.42f;
            float x = sx + (float) Math.cos(ang) * rad, y = sy + (float) Math.sin(ang) * rad;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        path.close();
        c.drawPath(path, p);
    }

    private void drawMochiKitty(Canvas c, float cx, float cy, float sc, float t, String mood, int accent, long now) {
        float bodyY = cy + 84f * sc, baseY = bodyY + 54f * sc;
        p.setColor(Color.argb(110, 0, 0, 0));
        rf.set(cx - 102f * sc, baseY - 6f * sc, cx + 102f * sc, baseY + 22f * sc);
        c.drawOval(rf, p);

        // Wagging curved tail
        float tailWag = (float) Math.sin(t * ("dance".equals(mood) || now < petUntil ? 8f : 3.2f)) * 18f * sc;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(18f * sc);
        p.setColor(Color.parseColor("#f0dfc8"));
        path.reset();
        path.moveTo(cx + 46f * sc, bodyY + 34f * sc);
        path.quadTo(cx + 106f * sc, bodyY + 18f * sc + tailWag * 0.4f, cx + 96f * sc, bodyY - 22f * sc + tailWag);
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);

        // Body + caramel calico patch
        p.setShader(furCreamShader);
        rf.set(cx - 58f * sc, bodyY - 46f * sc, cx + 58f * sc, bodyY + 56f * sc);
        c.drawOval(rf, p);
        p.setShader(null);
        p.setColor(Color.parseColor("#e8a87c"));
        rf.set(cx + 12f * sc, bodyY - 12f * sc, cx + 54f * sc, bodyY + 36f * sc);
        c.drawOval(rf, p);

        // Collar & golden bell
        p.setColor(Color.parseColor("#ff6b8b"));
        rf.set(cx - 42f * sc, bodyY - 42f * sc, cx + 42f * sc, bodyY - 30f * sc);
        c.drawRoundRect(rf, 6f * sc, 6f * sc, p);
        p.setColor(Color.parseColor("#ffd60a"));
        c.drawCircle(cx, bodyY - 26f * sc, 9f * sc, p);

        // Pointed cat ears with pink insides
        float earWig = (now < petUntil ? (float) Math.sin(t * 14f) * 4f : (float) Math.sin(t * 2f) * 2f) * sc;
        for (int s = -1; s <= 1; s += 2) {
            path.reset();
            path.moveTo(cx + s * 22f * sc, cy - 52f * sc);
            path.lineTo(cx + s * 76f * sc, cy - 102f * sc + earWig * s);
            path.lineTo(cx + s * 74f * sc, cy - 22f * sc);
            path.close();
            p.setColor(s < 0 ? Color.parseColor("#fff5e6") : Color.parseColor("#e49d6c"));
            c.drawPath(path, p);

            path.reset();
            path.moveTo(cx + s * 32f * sc, cy - 52f * sc);
            path.lineTo(cx + s * 66f * sc, cy - 86f * sc + earWig * s);
            path.lineTo(cx + s * 64f * sc, cy - 34f * sc);
            path.close();
            p.setColor(Color.parseColor("#ff9ebc"));
            c.drawPath(path, p);
        }

        // Round kitty head
        p.setShader(furCreamShader);
        rf.set(cx - 84f * sc, cy - 66f * sc, cx + 84f * sc, cy + 68f * sc);
        c.drawOval(rf, p);
        p.setShader(null);
        // Cute brown forehead patch
        p.setColor(Color.parseColor("#544038"));
        rf.set(cx - 72f * sc, cy - 62f * sc, cx - 18f * sc, cy - 18f * sc);
        c.drawOval(rf, p);

        // Kitty eyes, whiskers, pink nose & :3 mouth
        drawAnimalFace(c, cx, cy, sc, t, mood, now, Color.parseColor("#241b17"), Color.parseColor("#ff84a8"), true);
    }

    private void drawBiscuitPuppy(Canvas c, float cx, float cy, float sc, float t, String mood, int accent, long now) {
        float bodyY = cy + 84f * sc, baseY = bodyY + 54f * sc;
        p.setColor(Color.argb(110, 0, 0, 0));
        rf.set(cx - 104f * sc, baseY - 6f * sc, cx + 104f * sc, baseY + 22f * sc);
        c.drawOval(rf, p);

        // Happy wagging puppy tail
        float wag = (float) Math.sin(t * ("dance".equals(mood) || now < petUntil ? 12f : 5.5f)) * 24f * sc;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(18f * sc);
        p.setColor(Color.parseColor("#e39d52"));
        path.reset();
        path.moveTo(cx + 46f * sc, bodyY + 30f * sc);
        path.quadTo(cx + 92f * sc, bodyY + 12f * sc, cx + 98f * sc + wag * 0.4f, bodyY - 22f * sc);
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);

        // Plump golden body + cream belly
        p.setShader(furCaramelShader);
        rf.set(cx - 60f * sc, bodyY - 46f * sc, cx + 60f * sc, bodyY + 56f * sc);
        c.drawOval(rf, p);
        p.setShader(null);
        p.setColor(Color.parseColor("#fff3df"));
        rf.set(cx - 32f * sc, bodyY - 26f * sc, cx + 32f * sc, bodyY + 46f * sc);
        c.drawOval(rf, p);

        // Teal collar + tag
        p.setColor(Color.parseColor("#38bdf8"));
        rf.set(cx - 44f * sc, bodyY - 44f * sc, cx + 44f * sc, bodyY - 30f * sc);
        c.drawRoundRect(rf, 7f * sc, 7f * sc, p);
        p.setColor(Color.parseColor("#ffd60a"));
        c.drawCircle(cx, bodyY - 24f * sc, 9f * sc, p);

        // Floppy puppy ears on left/right (bounce smoothly!)
        float flap = (float) Math.sin(t * (now < petUntil || "dance".equals(mood) ? 10f : 2.6f)) * 8f;
        for (int s = -1; s <= 1; s += 2) {
            c.save();
            c.translate(cx + s * 68f * sc, cy - 36f * sc);
            c.rotate(s * (18f + flap));
            p.setColor(Color.parseColor("#b96f2d"));
            rf.set(-22f * sc, 0f, 22f * sc, 82f * sc);
            c.drawRoundRect(rf, 20f * sc, 20f * sc, p);
            c.restore();
        }

        // Head + cream snout oval
        p.setShader(furCaramelShader);
        rf.set(cx - 82f * sc, cy - 66f * sc, cx + 82f * sc, cy + 68f * sc);
        c.drawOval(rf, p);
        p.setShader(null);
        p.setColor(Color.parseColor("#fff2dc"));
        rf.set(cx - 44f * sc, cy + 4f * sc, cx + 44f * sc, cy + 56f * sc);
        c.drawOval(rf, p);

        drawAnimalFace(c, cx, cy, sc, t, mood, now, Color.parseColor("#241911"), Color.parseColor("#3d2618"), false);
        // Cute happy pink tongue when excited or petted
        if (now < petUntil || "love".equals(mood) || "dance".equals(mood)) {
            p.setColor(Color.parseColor("#ff6b8b"));
            rf.set(cx - 10f * sc, cy + 32f * sc, cx + 10f * sc, cy + 48f * sc);
            c.drawRoundRect(rf, 9f * sc, 9f * sc, p);
        }
    }

    private void drawBobaPanda(Canvas c, float cx, float cy, float sc, float t, String mood, int accent, long now) {
        float bodyY = cy + 84f * sc, baseY = bodyY + 56f * sc;
        p.setColor(Color.argb(110, 0, 0, 0));
        rf.set(cx - 108f * sc, baseY - 6f * sc, cx + 108f * sc, baseY + 22f * sc);
        c.drawOval(rf, p);

        // Chubby charcoal panda arms (waving playfully!)
        for (int s = -1; s <= 1; s += 2) {
            c.save();
            c.translate(cx + s * 52f * sc, bodyY - 22f * sc);
            float armA = s < 0 && "wave".equals(mood) ? (-125f + (float) Math.sin(t * 9f) * 20f)
                : (s * (-24f + (float) Math.sin(t * 2.4f) * 8f));
            c.rotate(armA);
            p.setColor(Color.parseColor("#1f2430"));
            rf.set(-16f * sc, -4f * sc, 16f * sc, 56f * sc);
            c.drawRoundRect(rf, 16f * sc, 16f * sc, p);
            c.restore();
        }

        // Panda body + black shoulder band + feet
        p.setShader(pandaWhiteShader);
        rf.set(cx - 64f * sc, bodyY - 46f * sc, cx + 64f * sc, bodyY + 58f * sc);
        c.drawOval(rf, p);
        p.setShader(null);
        p.setColor(Color.parseColor("#1f2430"));
        rf.set(cx - 56f * sc, bodyY - 42f * sc, cx + 56f * sc, bodyY - 18f * sc);
        c.drawRoundRect(rf, 16f * sc, 16f * sc, p);
        // Cute sitting panda feet
        rf.set(cx - 58f * sc, baseY - 24f * sc, cx - 18f * sc, baseY + 10f * sc); c.drawOval(rf, p);
        rf.set(cx + 18f * sc, baseY - 24f * sc, cx + 58f * sc, baseY + 10f * sc); c.drawOval(rf, p);
        p.setColor(Color.parseColor("#ff9ebc"));
        c.drawCircle(cx - 38f * sc, baseY - 6f * sc, 7f * sc, p);
        c.drawCircle(cx + 38f * sc, baseY - 6f * sc, 7f * sc, p);

        // Charcoal round panda ears
        float bobE = (now < petUntil ? (float) Math.sin(t * 12f) * 4f : (float) Math.sin(t * 2f) * 1.5f) * sc;
        p.setColor(Color.parseColor("#1f2430"));
        c.drawCircle(cx - 64f * sc, cy - 58f * sc + bobE, 26f * sc, p);
        c.drawCircle(cx + 64f * sc, cy - 58f * sc - bobE, 26f * sc, p);

        // Big white round panda head
        p.setShader(pandaWhiteShader);
        rf.set(cx - 86f * sc, cy - 64f * sc, cx + 86f * sc, cy + 68f * sc);
        c.drawOval(rf, p);
        p.setShader(null);

        // Signature tilted dark panda eye patches
        for (int s = -1; s <= 1; s += 2) {
            c.save();
            c.translate(cx + s * 32f * sc, cy - 2f * sc);
            c.rotate(s * -16f);
            p.setColor(Color.parseColor("#1f2430"));
            rf.set(-22f * sc, -26f * sc, 22f * sc, 24f * sc);
            c.drawOval(rf, p);
            c.restore();
        }

        // Panda white inner eyes + rosy cheeks + smile
        drawAnimalFace(c, cx, cy, sc, t, mood, now, Color.WHITE, Color.parseColor("#1f2430"), false);

        // Floating bamboo leaf accent beside panda
        p.setColor(Color.parseColor("#4ade80"));
        c.save();
        c.translate(cx + 88f * sc, bodyY - 2f * sc);
        c.rotate((float) Math.sin(t * 2.2f) * 10f);
        rf.set(-8f * sc, -26f * sc, 8f * sc, 6f * sc);
        c.drawOval(rf, p);
        c.restore();
    }

    private void drawAnimalFace(Canvas c, float cx, float cy, float sc, float t, String mood, long now, int eyeCol, int noseCol, boolean whiskers) {
        // Rosy cheeks
        int blushA = ("love".equals(mood) || now < petUntil) ? 175 : 95;
        p.setColor(Color.argb(blushA, 255, 118, 152));
        rf.set(cx - 64f * sc, cy + 12f * sc, cx - 36f * sc, cy + 28f * sc); c.drawOval(rf, p);
        rf.set(cx + 36f * sc, cy + 12f * sc, cx + 64f * sc, cy + 28f * sc); c.drawOval(rf, p);

        float lx = cx - 30f * sc, rx = cx + 30f * sc, ey = cy - 4f * sc;
        float blink = (t % 4.1f > 3.96f) ? 0.14f : 1.0f;
        float lookX = (float) Math.sin(t * 0.9f) * 3.5f * sc;
        if ("love".equals(mood)) {
            float ps = 1f + (float) Math.sin(t * 6.5) * 0.12f;
            p.setColor(Color.parseColor("#ff5e8a"));
            drawHeart(c, lx, ey + 4f * sc, 14f * sc * ps);
            drawHeart(c, rx, ey + 4f * sc, 14f * sc * ps);
        } else if ("sparkle".equals(mood)) {
            p.setColor(Color.parseColor("#ffd60a"));
            drawStar(c, lx, ey, 14f * sc, t);
            drawStar(c, rx, ey, 14f * sc, t);
        } else if ("sleepy".equals(mood)) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(4.5f * sc);
            p.setColor(eyeCol);
            rf.set(lx - 13f * sc, ey - 8f * sc, lx + 13f * sc, ey + 10f * sc); c.drawArc(rf, 10f, 160f, false, p);
            rf.set(rx - 13f * sc, ey - 8f * sc, rx + 13f * sc, ey + 10f * sc); c.drawArc(rf, 10f, 160f, false, p);
            p.setStyle(Paint.Style.FILL);
        } else {
            p.setColor(eyeCol);
            rf.set(lx - 11f * sc, ey - 13f * sc * blink, lx + 11f * sc, ey + 13f * sc * blink); c.drawOval(rf, p);
            rf.set(rx - 11f * sc, ey - 13f * sc * blink, rx + 11f * sc, ey + 13f * sc * blink); c.drawOval(rf, p);
            if (blink > 0.4f) {
                p.setColor(eyeCol == Color.WHITE ? Color.parseColor("#1a202c") : Color.WHITE);
                if (eyeCol == Color.WHITE) {
                    c.drawCircle(lx + lookX * 0.5f, ey, 6.5f * sc, p);
                    c.drawCircle(rx + lookX * 0.5f, ey, 6.5f * sc, p);
                    p.setColor(Color.WHITE);
                    c.drawCircle(lx - 3f * sc, ey - 3f * sc, 2.5f * sc, p);
                    c.drawCircle(rx - 3f * sc, ey - 3f * sc, 2.5f * sc, p);
                } else {
                    c.drawCircle(lx - 3.5f * sc + lookX * 0.4f, ey - 4f * sc, 3.8f * sc, p);
                    c.drawCircle(rx - 3.5f * sc + lookX * 0.4f, ey - 4f * sc, 3.8f * sc, p);
                }
            }
        }

        // Cute nose & ":3" / "w" smile
        p.setColor(noseCol);
        rf.set(cx - 8f * sc, cy + 12f * sc, cx + 8f * sc, cy + 23f * sc);
        c.drawOval(rf, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3.2f * sc);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(Color.parseColor("#4a3732"));
        rf.set(cx - 13f * sc, cy + 18f * sc, cx, cy + 31f * sc); c.drawArc(rf, 10f, 160f, false, p);
        rf.set(cx, cy + 18f * sc, cx + 13f * sc, cy + 31f * sc); c.drawArc(rf, 10f, 160f, false, p);

        if (whiskers) {
            p.setColor(Color.argb(125, 110, 92, 82));
            p.setStrokeWidth(2.2f * sc);
            c.drawLine(cx - 52f * sc, cy + 8f * sc, cx - 78f * sc, cy + 2f * sc, p);
            c.drawLine(cx - 54f * sc, cy + 18f * sc, cx - 80f * sc, cy + 20f * sc, p);
            c.drawLine(cx + 52f * sc, cy + 8f * sc, cx + 78f * sc, cy + 2f * sc, p);
            c.drawLine(cx + 54f * sc, cy + 18f * sc, cx + 80f * sc, cy + 20f * sc, p);
        }
        p.setStyle(Paint.Style.FILL);
    }
}
