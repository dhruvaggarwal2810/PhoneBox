package com.phonebox.lite;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Fullscreen Nocturne Glass ambient desk companion for HP 7 Plus (Android 4.2.2 API 17).
 * - Landscape: centered horizontally scrollable 48dp+ dock + face rail + 1-row pet gestures
 * - Portrait: 4-primary dock + More sheet + 3x2 pet gesture tray + persistent 48dp Menu affordance
 * - GestureDetector + pointer ID swipe handling respecting sliders/inputs/scrollers/TalkBack
 * - Embedded orientation-safe PairingOverlayView, low-battery auto-Eco receiver, and memory trimming
 */
public final class MainActivity extends Activity implements SyncEngine.Listener, DashboardViews.NavCallback, ComponentCallbacks2 {

    private static final String[] TAB_IDS = {"home", "clock", "photos", "music", "artists", "horoscope", "robot", "apps", "focus", "notes", "settings"};
    private static final String[] TAB_LABELS = {"Home", "Clock", "Photos", "Music", "Artists", "Horoscope", "Robot", "Apps", "Focus", "Notes", "Settings"};
    private static final String[] PORTRAIT_PRIMARY_TABS = {"home", "clock", "music", "focus"};
    private static final String[] PORTRAIT_PRIMARY_LABELS = {"Home", "Clock", "Music", "Focus"};
    private static final int[] FACE_SWATCH_COLORS = {
        Color.parseColor("#FF7D46"), Color.parseColor("#32DA8E"), Color.parseColor("#8BA8C6"),
        Color.parseColor("#64D8FF"), Color.parseColor("#E83B2E"), Color.parseColor("#8B7CFF"),
        Color.parseColor("#2A6FBB"), Color.parseColor("#1D2A3F"), Color.parseColor("#EB3D7E"),
        Color.parseColor("#4B59E5"), Color.parseColor("#F7C838"), Color.parseColor("#FF453A"),
        Color.parseColor("#FF675C"), Color.parseColor("#A594FF"), Color.parseColor("#3596EE"),
        Color.parseColor("#F6F7FA")
    };

    private AssetCache cache;
    private SyncEngine sync;
    private DashboardViews ui;

    private FrameLayout rootFrame;
    private FrameLayout stageFrame;
    private View dimOverlay;
    private Button ambientMenuBtn;
    private LinearLayout dockBar;
    private HorizontalScrollView dockScroll;
    private HorizontalScrollView facePickerBar;

    private FrameLayout robotOverlayWrap;
    private LinearLayout robotHudBox;
    private TextView robotSpeechTv;
    private Button robotPetBtn;
    private final List<Button> robotGestureBtns = new ArrayList<Button>();

    private PairingOverlayView pairingOverlay;
    private FrameLayout moreOverlay;
    private FrameLayout petPickerOverlay;

    private ClockCanvasView clockView;
    private TextView clockSemanticTv;
    private RobotCanvasView robotView;
    private DashboardViews.HomePanel homePanel;
    private DashboardViews.PhotosPanel photosPanel;
    private DashboardViews.MusicPanel musicPanel;
    private DashboardViews.ArtistsPanel artistsPanel;
    private DashboardViews.HoroscopePanel horoscopePanel;
    private DashboardViews.AppsPanel appsPanel;
    private DashboardViews.FocusPanel focusPanel;
    private DashboardViews.NotesPanel notesPanel;
    private DashboardViews.SettingsPanel settingsPanel;

    private final List<Button> navBtns = new ArrayList<Button>();
    private final List<String> navBtnIds = new ArrayList<String>();
    private Button dimBtn;

    private String currentTab = "clock";
    private int dimLevel = 0; // 0 = off, 1 = 35%, 2 = 68%
    private final View[] tabViews = new View[TAB_IDS.length];
    private Bitmap pendingClockBmp = null;
    private AlertDialog crashDialog;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private int touchSlop;

    private static final java.util.concurrent.atomic.AtomicBoolean sCrashHandlerInstalled = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile java.lang.ref.WeakReference<MainActivity> sCrashContextRef = new java.lang.ref.WeakReference<MainActivity>(null);

    private GestureDetector swipeDetector;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float downX = 0f, downY = 0f;
    private float downRawX = 0f, downRawY = 0f;
    private boolean downInExcluded = false;
    private boolean downInAmbientBar = false;
    private boolean swipeTriggered = false;

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            if (level >= 0 && scale > 0) {
                int pct = (level * 100) / scale;
                boolean lowUnplugged = (plugged == 0) && pct <= 20;
                sync.setLowBatteryEco(lowUnplugged);
                if (clockView != null) clockView.rescheduleTicker();
                if (robotView != null) robotView.rescheduleLoop();
            }
        }
    };

    private final Runnable autoHideDock = new Runnable() {
        @Override public void run() {
            hideAmbientControls();
        }
    };

    private final Runnable ambientClockMinuteTick = new Runnable() {
        @Override public void run() {
            if ("home".equals(currentTab) && homePanel != null) homePanel.refresh();
            else if ("photos".equals(currentTab) && photosPanel != null) photosPanel.updateClockText();
            uiHandler.postDelayed(this, 10000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashRecorder();
        try {
            requestWindowFeature(Window.FEATURE_NO_TITLE);
        } catch (Throwable ignored) {}
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyLowProfile();

        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        cache = new AssetCache(this);
        sync = new SyncEngine(this, cache);
        ui = new DashboardViews(this, sync, cache, this);
        initGestureDetector();

        buildLayout();
        setContentView(rootFrame);

        try {
            registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (Throwable ignored) {}

        sync.addListener(this);
        sync.start();

        String savedWp = sync.getPrefs().getString("selected_wp", "");
        if (savedWp.length() > 0) loadClockWallpaper(savedWp);

        String lastTab = sync.getPrefs().getString("active_tab", "clock");
        switchTab(lastTab, true);

        final String lastCrash = sync.getPrefs().getString("last_crash", "");
        if (lastCrash.length() > 0) {
            uiHandler.postDelayed(new Runnable() {
                @Override public void run() { showCrashRecoveryDialog(lastCrash); }
            }, 350L);
        } else if (!sync.isPaired()) {
            uiHandler.postDelayed(new Runnable() {
                @Override public void run() { onShowPairDialog(); }
            }, 350L);
        }
    }

    private void installCrashRecorder() {
        sCrashContextRef = new java.lang.ref.WeakReference<MainActivity>(this);
        if (!sCrashHandlerInstalled.compareAndSet(false, true)) return;
        final Context appCtx = getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable ex) {
                recordCrashSync(appCtx, thread != null ? thread.getName() : "unknown", ex);
                if (prev != null) {
                    prev.uncaughtException(thread, ex);
                }
            }
        });
    }

    private static void recordCrashSync(Context appCtx, String threadName, Throwable ex) {
        try {
            String rawTrace = "Thread: " + threadName + "\n" + Log.getStackTraceString(ex);
            String trace = SessionAuth.redactSecrets(rawTrace);
            appCtx.getSharedPreferences("phonebox_native", MODE_PRIVATE)
                .edit()
                .putString("last_crash", trace)
                .putString("active_tab", "clock")
                .commit();
            File f = new File(appCtx.getFilesDir(), "last_crash.txt");
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(trace.getBytes("UTF-8"));
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {}
    }

    private void showCrashRecoveryDialog(String trace) {
        if (isFinishing() || (crashDialog != null && crashDialog.isShowing())) return;
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(trace);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(UiTokens.dp(this, 14), UiTokens.dp(this, 10), UiTokens.dp(this, 14), UiTokens.dp(this, 10));
        sv.addView(tv);
        crashDialog = new AlertDialog.Builder(this)
            .setTitle("PhoneBox Recovered From Error")
            .setView(sv)
            .setPositiveButton("Clear & Continue", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    sync.getPrefs().edit().remove("last_crash").apply();
                    if (!sync.isPaired()) onShowPairDialog();
                }
            })
            .setNegativeButton("Close", null)
            .create();
        try { crashDialog.show(); } catch (Throwable ignored) {}
    }

    private void initGestureDetector() {
        swipeDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null || downInExcluded || isAnyModalOpen() || UiTokens.isTouchExplorationEnabled(MainActivity.this)) {
                    return false;
                }
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                float minDist = UiTokens.dp(MainActivity.this, 64);
                float minVel = UiTokens.dp(MainActivity.this, 220);

                if (Math.abs(dx) > minDist && Math.abs(dx) > Math.abs(dy) * 1.35f && Math.abs(velocityX) > minVel && Math.abs(velocityX) > Math.abs(velocityY)) {
                    int cur = tabIndex(currentTab);
                    int dir = dx < 0 ? 1 : -1;
                    int nextIdx = (cur + dir + TAB_IDS.length) % TAB_IDS.length;
                    swipeTriggered = true;
                    switchTab(TAB_IDS[nextIdx], false, dir);
                    return true;
                }
                int h = rootFrame.getHeight();
                if (dy < -UiTokens.dp(MainActivity.this, 36) && Math.abs(dy) > Math.abs(dx) * 1.2f && e1.getY() > h * 0.65f) {
                    swipeTriggered = true;
                    showAmbientControls();
                    return true;
                }
                return false;
            }
        });
    }

    private void applyLowProfile() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LOW_PROFILE);
        } catch (Throwable ignored) {}
    }

    private boolean isPortrait() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg.screenHeightDp > 0 && cfg.screenWidthDp > 0) {
            return cfg.screenHeightDp > cfg.screenWidthDp;
        }
        return cfg.orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    private void buildLayout() {
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(UiTokens.BASE_INK);

        stageFrame = new FrameLayout(this);
        rootFrame.addView(stageFrame, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Software screen dimmer overlay (touch-transparent)
        dimOverlay = new View(this);
        dimOverlay.setBackgroundColor(Color.TRANSPARENT);
        dimOverlay.setClickable(false);
        UiTokens.setDecorative(dimOverlay);
        rootFrame.addView(dimOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Persistent 48dp Menu affordance on immersive screens (Clock/Photos/Music/Horoscope/Robot)
        ambientMenuBtn = UiTokens.makeActionButton(this, "Menu", Color.parseColor("#C811151D"), UiTokens.TEXT_PRIMARY, 16, "Show navigation dock and screen controls");
        FrameLayout.LayoutParams ambLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
        ambLp.topMargin = UiTokens.dp(this, 12);
        ambLp.rightMargin = UiTokens.dp(this, 14);
        ambientMenuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showAmbientControls(); }
        });
        ambientMenuBtn.setVisibility(View.GONE);
        rootFrame.addView(ambientMenuBtn, ambLp);

        // Scrollable Clock Face picker with miniature swatches + >=12sp labels + 48dp touch height
        buildFacePickerBar();

        // Responsive bottom navigation dock
        buildDock();
        refreshFacePickerSelection();
    }

    private void buildFacePickerBar() {
        facePickerBar = new HorizontalScrollView(this);
        facePickerBar.setHorizontalScrollBarEnabled(false);
        facePickerBar.setHorizontalFadingEdgeEnabled(true);
        facePickerBar.setFadingEdgeLength(UiTokens.dp(this, 24));
        facePickerBar.setBackground(UiTokens.surface(Color.parseColor("#EB11151D"), Color.parseColor("#EB07090E"), UiTokens.HAIRLINE_16, UiTokens.dp(this, 22), UiTokens.dp(this, 1)));

        LinearLayout fpRow = new LinearLayout(this);
        fpRow.setOrientation(LinearLayout.HORIZONTAL);
        fpRow.setPadding(UiTokens.dp(this, 8), UiTokens.dp(this, 6), UiTokens.dp(this, 8), UiTokens.dp(this, 6));

        for (int i = 0; i < ClockCanvasView.FACES.length; i++) {
            final String fid = ClockCanvasView.FACES[i];
            final String flabel = ClockCanvasView.FACE_LABELS[i];
            final int swatchCol = FACE_SWATCH_COLORS[i % FACE_SWATCH_COLORS.length];

            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(UiTokens.dp(this, 10), UiTokens.dp(this, 8), UiTokens.dp(this, 12), UiTokens.dp(this, 8));
            UiTokens.enforceTouchTarget(this, chip, 48, 48);
            UiTokens.makeFocusable(chip);
            chip.setContentDescription(flabel + " clock face");
            chip.setTag(fid);

            View swatch = new View(this);
            GradientDrawable swGd = new GradientDrawable();
            swGd.setColor(swatchCol);
            swGd.setCornerRadius(UiTokens.dp(this, 6));
            swGd.setStroke(UiTokens.dp(this, 1), UiTokens.HAIRLINE_16);
            swatch.setBackground(swGd);
            UiTokens.setDecorative(swatch);
            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(UiTokens.dp(this, 18), UiTokens.dp(this, 18));
            swLp.rightMargin = UiTokens.dp(this, 8);
            chip.addView(swatch, swLp);

            TextView tv = new TextView(this);
            tv.setText(flabel);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setTypeface(UiTokens.typefaceMedium());
            tv.setSingleLine(true);
            chip.addView(tv);

            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ensureTabView(1);
                    if (clockView != null) clockView.setFace(fid);
                    refreshFacePickerSelection();
                    scheduleDockHide();
                }
            });

            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.rightMargin = UiTokens.dp(this, 8);
            fpRow.addView(chip, flp);
        }
        facePickerBar.addView(fpRow);
        FrameLayout.LayoutParams fpWrap = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        fpWrap.bottomMargin = UiTokens.dp(this, 72);
        fpWrap.leftMargin = UiTokens.dp(this, 12);
        fpWrap.rightMargin = UiTokens.dp(this, 12);
        facePickerBar.setVisibility(View.GONE);
        rootFrame.addView(facePickerBar, fpWrap);
    }

    private void buildDock() {
        boolean wasVisible = dockScroll == null || dockScroll.getVisibility() == View.VISIBLE;
        if (dockScroll != null) {
            rootFrame.removeView(dockScroll);
        }
        navBtns.clear();
        navBtnIds.clear();

        dockScroll = new HorizontalScrollView(this);
        dockScroll.setHorizontalScrollBarEnabled(false);
        dockScroll.setHorizontalFadingEdgeEnabled(true);
        dockScroll.setFadingEdgeLength(UiTokens.dp(this, 24));
        dockScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        dockScroll.setBackground(UiTokens.surface(UiTokens.DOCK_SURFACE, Color.parseColor("#F007090E"), UiTokens.HAIRLINE_16, UiTokens.dp(this, 24), UiTokens.dp(this, 1)));

        dockBar = new LinearLayout(this);
        dockBar.setOrientation(LinearLayout.HORIZONTAL);
        dockBar.setGravity(Gravity.CENTER_VERTICAL);
        dockBar.setPadding(UiTokens.dp(this, 8), UiTokens.dp(this, 4), UiTokens.dp(this, 8), UiTokens.dp(this, 4));

        boolean portrait = isPortrait();
        String[] ids = portrait ? PORTRAIT_PRIMARY_TABS : TAB_IDS;
        String[] labels = portrait ? PORTRAIT_PRIMARY_LABELS : TAB_LABELS;

        for (int i = 0; i < ids.length; i++) {
            final String tid = ids[i];
            Button b = makeDockBtn(labels[i], UiTokens.TEXT_SECONDARY, labels[i] + " screen");
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchTab(tid, false); }
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = UiTokens.dp(this, 8);
            dockBar.addView(b, blp);
            navBtns.add(b);
            navBtnIds.add(tid);
        }

        if (portrait) {
            Button moreBtn = makeDockBtn("More \u25B4", UiTokens.CYAN, "More screens and display dimmer");
            moreBtn.setBackground(UiTokens.controlDrawable(this, UiTokens.GRAPHITE, Color.parseColor("#2A3244"), UiTokens.HAIRLINE_14, 16));
            moreBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openMoreSheet(); }
            });
            dockBar.addView(moreBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            dimBtn = makeDockBtn(dimLevel == 0 ? "Night" : (dimLevel == 1 ? "Dim" : "Dark"), UiTokens.GOLD, "Cycle screen brightness dimmer");
            dimBtn.setBackground(UiTokens.controlDrawable(this, Color.TRANSPARENT, UiTokens.GRAPHITE, Color.TRANSPARENT, 16));
            dimBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { cycleDimmer(); }
            });
            dockBar.addView(dimBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        dockScroll.addView(dockBar);
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dockLp.bottomMargin = UiTokens.dp(this, 10);
        dockLp.leftMargin = UiTokens.dp(this, 12);
        dockLp.rightMargin = UiTokens.dp(this, 12);
        dockScroll.setVisibility(wasVisible ? View.VISIBLE : View.GONE);
        rootFrame.addView(dockScroll, dockLp);

        // Keep overlays on top of newly re-added dock
        if (moreOverlay != null) moreOverlay.bringToFront();
        if (petPickerOverlay != null) petPickerOverlay.bringToFront();
        if (pairingOverlay != null) pairingOverlay.bringToFront();

        refreshDockSelection();
    }

    private void cycleDimmer() {
        dimLevel = (dimLevel + 1) % 3;
        int alpha = dimLevel == 0 ? 0 : (dimLevel == 1 ? 110 : 185);
        dimOverlay.setBackgroundColor(Color.argb(alpha, 0, 0, 0));
        String txt = dimLevel == 0 ? "Night" : (dimLevel == 1 ? "Dim" : "Dark");
        if (dimBtn != null) dimBtn.setText(txt);
        UiTokens.announce(rootFrame, "Screen dimmer " + txt);
        scheduleDockHide();
    }

    private Button makeDockBtn(String text, int color, String contentDesc) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(color);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(UiTokens.typefaceMedium());
        b.setGravity(Gravity.CENTER);
        b.setPadding(UiTokens.dp(this, 14), UiTokens.dp(this, 10), UiTokens.dp(this, 14), UiTokens.dp(this, 10));
        UiTokens.enforceTouchTarget(this, b, 48, 48);
        UiTokens.makeFocusable(b);
        b.setContentDescription(contentDesc);
        return b;
    }

    private void refreshDockSelection() {
        for (int i = 0; i < navBtns.size(); i++) {
            boolean sel = navBtnIds.get(i).equals(currentTab);
            Button b = navBtns.get(i);
            b.setBackground(UiTokens.controlDrawable(
                this,
                sel ? UiTokens.TEXT_PRIMARY : Color.TRANSPARENT,
                sel ? UiTokens.TEXT_PRIMARY : UiTokens.GRAPHITE,
                sel ? UiTokens.HAIRLINE_16 : Color.TRANSPARENT,
                18
            ));
            b.setTextColor(sel ? UiTokens.BASE_INK : UiTokens.TEXT_SECONDARY);
        }
    }

    private void refreshFacePickerSelection() {
        if (facePickerBar == null || facePickerBar.getChildCount() == 0) return;
        LinearLayout row = (LinearLayout) facePickerBar.getChildAt(0);
        String cur = clockView != null ? clockView.getFace() : sync.getPrefs().getString("clock_face", "orange");
        for (int i = 0; i < row.getChildCount(); i++) {
            LinearLayout chip = (LinearLayout) row.getChildAt(i);
            String fid = ClockCanvasView.FACES[i];
            boolean sel = fid.equals(cur);
            chip.setBackground(UiTokens.controlDrawable(
                this,
                sel ? Color.parseColor("#38FFFFFF") : UiTokens.GRAPHITE,
                Color.parseColor("#4DFFFFFF"),
                sel ? UiTokens.CYAN : UiTokens.HAIRLINE_10,
                16
            ));
            TextView tv = (TextView) chip.getChildAt(1);
            tv.setTextColor(sel ? UiTokens.TEXT_PRIMARY : UiTokens.TEXT_SECONDARY);
            chip.setContentDescription(ClockCanvasView.FACE_LABELS[i] + " clock face" + (sel ? ", selected" : ""));
        }
    }

    private void openMoreSheet() {
        if (moreOverlay != null) rootFrame.removeView(moreOverlay);
        moreOverlay = new FrameLayout(this);
        moreOverlay.setBackgroundColor(Color.parseColor("#CC07090E"));
        moreOverlay.setClickable(true);
        moreOverlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeMoreSheet(); }
        });

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiTokens.dp(this, 18), UiTokens.dp(this, 18), UiTokens.dp(this, 18), UiTokens.dp(this, 18));
        card.setBackground(UiTokens.nocturneCard(this, 24));
        card.setClickable(true);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("All Screens");
        title.setTextColor(UiTokens.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(UiTokens.typefaceMedium());
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String dimTxt = "Dimmer: " + (dimLevel == 0 ? "Off" : (dimLevel == 1 ? "Dim" : "Dark"));
        final Button sheetDim = UiTokens.makeActionButton(this, dimTxt, UiTokens.GRAPHITE, UiTokens.GOLD, 14, "Toggle screen dimmer");
        sheetDim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                cycleDimmer();
                sheetDim.setText("Dimmer: " + (dimLevel == 0 ? "Off" : (dimLevel == 1 ? "Dim" : "Dark")));
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.rightMargin = UiTokens.dp(this, 8);
        hdr.addView(sheetDim, dlp);

        Button closeBtn = UiTokens.makeActionButton(this, "Close", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 14, "Close All Screens menu");
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeMoreSheet(); }
        });
        hdr.addView(closeBtn);
        card.addView(hdr);

        ScrollView sv = new ScrollView(this);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(0, UiTokens.dp(this, 12), 0, 0);

        for (int i = 0; i < TAB_IDS.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2 && (i + c) < TAB_IDS.length; c++) {
                final String tid = TAB_IDS[i + c];
                final String tlbl = TAB_LABELS[i + c];
                boolean active = tid.equals(currentTab);
                Button item = UiTokens.makeActionButton(
                    this,
                    active ? (tlbl + " · Active") : tlbl,
                    active ? UiTokens.TEXT_PRIMARY : UiTokens.GRAPHITE,
                    active ? UiTokens.BASE_INK : UiTokens.TEXT_PRIMARY,
                    16,
                    tlbl + " screen"
                );
                item.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        closeMoreSheet();
                        switchTab(tid, false);
                    }
                });
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c == 0) ilp.rightMargin = UiTokens.dp(this, 8);
                ilp.bottomMargin = UiTokens.dp(this, 8);
                row.addView(item, ilp);
            }
            grid.addView(row);
        }
        sv.addView(grid);
        card.addView(sv);

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        cLp.leftMargin = UiTokens.dp(this, 16);
        cLp.rightMargin = UiTokens.dp(this, 16);
        cLp.bottomMargin = UiTokens.dp(this, 16);
        moreOverlay.addView(card, cLp);
        rootFrame.addView(moreOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (pairingOverlay != null) pairingOverlay.bringToFront();
    }

    private void closeMoreSheet() {
        if (moreOverlay != null) {
            rootFrame.removeView(moreOverlay);
            moreOverlay = null;
        }
    }

    private void openPetSelectorModal() {
        if (petPickerOverlay != null) rootFrame.removeView(petPickerOverlay);
        petPickerOverlay = new FrameLayout(this);
        petPickerOverlay.setBackgroundColor(Color.parseColor("#CC07090E"));
        petPickerOverlay.setClickable(true);
        petPickerOverlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closePetSelectorModal(); }
        });

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiTokens.dp(this, 18), UiTokens.dp(this, 18), UiTokens.dp(this, 18), UiTokens.dp(this, 18));
        card.setBackground(UiTokens.nocturneCard(this, 24));
        card.setClickable(true);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Choose Companion Pet");
        title.setTextColor(UiTokens.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(UiTokens.typefaceMedium());
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button close = UiTokens.makeActionButton(this, "Done", UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 14, "Close pet selector");
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closePetSelectorModal(); }
        });
        hdr.addView(close);
        card.addView(hdr);

        ScrollView listSv = new ScrollView(this);
        LinearLayout listCol = new LinearLayout(this);
        listCol.setOrientation(LinearLayout.VERTICAL);
        String cur = robotView != null ? robotView.getBotStyle() : "emo";
        for (int i = 0; i < RobotCanvasView.PET_STYLES.length; i++) {
            final String sid = RobotCanvasView.PET_STYLES[i];
            final String sname = RobotCanvasView.PET_LABELS[i];
            boolean sel = sid.equals(cur);
            Button btn = UiTokens.makeActionButton(
                this,
                sel ? (sname + " · Active") : sname,
                sel ? UiTokens.GOLD : UiTokens.GRAPHITE,
                sel ? UiTokens.BASE_INK : UiTokens.TEXT_PRIMARY,
                16,
                sname + (sel ? ", selected" : "")
            );
            btn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (robotView != null) robotView.setBotStyle(sid);
                    if (robotPetBtn != null) robotPetBtn.setText("Pet · " + sname);
                    closePetSelectorModal();
                    scheduleDockHide();
                }
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = UiTokens.dp(this, 8);
            listCol.addView(btn, blp);
        }
        listSv.addView(listCol);
        card.addView(listSv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        cLp.leftMargin = UiTokens.dp(this, 24);
        cLp.rightMargin = UiTokens.dp(this, 24);
        petPickerOverlay.addView(card, cLp);
        rootFrame.addView(petPickerOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void closePetSelectorModal() {
        if (petPickerOverlay != null) {
            rootFrame.removeView(petPickerOverlay);
            petPickerOverlay = null;
        }
    }

    private boolean isAnyModalOpen() {
        if (pairingOverlay != null && pairingOverlay.getVisibility() == View.VISIBLE) return true;
        if (moreOverlay != null || petPickerOverlay != null) return true;
        if (photosPanel != null && photosPanel.isLibraryOpen()) return true;
        if (musicPanel != null && musicPanel.isToolsOpen()) return true;
        if (artistsPanel != null && artistsPanel.isDetailOpen()) return true;
        return false;
    }

    private boolean isInsideExcludedTouchTarget(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        if (rawX < loc[0] || rawX > loc[0] + v.getWidth() || rawY < loc[1] || rawY > loc[1] + v.getHeight()) {
            return false;
        }
        if (v instanceof HorizontalScrollView || v instanceof SeekBar || v instanceof EditText || v.getClass().getSimpleName().contains("Seek")) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                if (isInsideExcludedTouchTarget(vg.getChildAt(i), rawX, rawY)) return true;
            }
        }
        return false;
    }

    private boolean isTouchInsideView(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + v.getWidth()
            && rawY >= loc[1] && rawY <= loc[1] + v.getHeight();
    }

    private void cancelChildTouchChain(MotionEvent ev) {
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            activePointerId = ev.getPointerId(0);
            downX = ev.getX();
            downY = ev.getY();
            downRawX = ev.getRawX();
            downRawY = ev.getRawY();
            swipeTriggered = false;
            downInExcluded = isInsideExcludedTouchTarget(rootFrame, downRawX, downRawY)
                || (artistsPanel != null && "artists".equals(currentTab) && artistsPanel.isTouchInsideCarousel(downRawX, downRawY));
            downInAmbientBar = isTouchInsideView(dockScroll, downRawX, downRawY)
                || isTouchInsideView(facePickerBar, downRawX, downRawY)
                || isTouchInsideView(ambientMenuBtn, downRawX, downRawY)
                || (photosPanel != null && photosPanel.isTouchInsideControls(downRawX, downRawY))
                || (musicPanel != null && musicPanel.isTouchInsideControls(downRawX, downRawY))
                || isTouchInsideView(robotHudBox, downRawX, downRawY)
                || isTouchInsideView(robotPetBtn, downRawX, downRawY);
        }

        if (swipeDetector != null && swipeDetector.onTouchEvent(ev)) {
            if (swipeTriggered) {
                cancelChildTouchChain(ev);
                return true;
            }
        }

        if (act == MotionEvent.ACTION_UP) {
            int pIdx = activePointerId != MotionEvent.INVALID_POINTER_ID ? ev.findPointerIndex(activePointerId) : 0;
            if (pIdx < 0) pIdx = 0;
            float ex = ev.getX(pIdx);
            float ey = ev.getY(pIdx);
            float dx = ex - downX;
            float dy = ey - downY;
            float minSwipe = Math.max(touchSlop * 2.2f, UiTokens.dp(this, 48));
            int h = rootFrame.getHeight();
            activePointerId = MotionEvent.INVALID_POINTER_ID;

            if (!swipeTriggered && !downInExcluded && !isAnyModalOpen() && !UiTokens.isTouchExplorationEnabled(this)) {
                if (Math.abs(dx) > minSwipe && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                    int cur = tabIndex(currentTab);
                    int dir = dx < 0 ? 1 : -1;
                    int nextIdx = (cur + dir + TAB_IDS.length) % TAB_IDS.length;
                    swipeTriggered = true;
                    cancelChildTouchChain(ev);
                    switchTab(TAB_IDS[nextIdx], false, dir);
                    return true;
                }
                if (dy < -UiTokens.dp(this, 36) && Math.abs(dy) > Math.abs(dx) * 1.2f && downY > h * 0.62f) {
                    swipeTriggered = true;
                    cancelChildTouchChain(ev);
                    showAmbientControls();
                    return true;
                }
            }

            if (!swipeTriggered && Math.abs(dx) < touchSlop * 2f && Math.abs(dy) < touchSlop * 2f && !isAnyModalOpen()) {
                boolean isAmbientTab = "clock".equals(currentTab) || "photos".equals(currentTab) || "robot".equals(currentTab)
                    || "home".equals(currentTab) || "music".equals(currentTab) || "artists".equals(currentTab) || "horoscope".equals(currentTab);
                if (dockScroll.getVisibility() != View.VISIBLE) {
                    if (isAmbientTab) {
                        showAmbientControls();
                    }
                } else if (!downInAmbientBar && ("clock".equals(currentTab) || "photos".equals(currentTab) || "robot".equals(currentTab))) {
                    hideAmbientControls();
                } else {
                    scheduleDockHide();
                }
            }
        } else if (act == MotionEvent.ACTION_CANCEL) {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
        }
        return super.dispatchTouchEvent(ev);
    }

    private void scrollFacePickerToSelected() {
        if (facePickerBar == null || facePickerBar.getChildCount() == 0) return;
        final LinearLayout row = (LinearLayout) facePickerBar.getChildAt(0);
        final String cur = clockView != null ? clockView.getFace() : sync.getPrefs().getString("clock_face", "orange");
        facePickerBar.post(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < row.getChildCount(); i++) {
                    View chip = row.getChildAt(i);
                    if (cur.equals(chip.getTag())) {
                        int targetX = Math.max(0, chip.getLeft() - (facePickerBar.getWidth() - chip.getWidth()) / 2);
                        facePickerBar.smoothScrollTo(targetX, 0);
                        break;
                    }
                }
            }
        });
    }

    private void showAmbientControls() {
        boolean onClock = "clock".equals(currentTab);
        dockScroll.setVisibility(View.VISIBLE);
        facePickerBar.setVisibility(onClock ? View.VISIBLE : View.GONE);
        if (onClock) scrollFacePickerToSelected();
        if (photosPanel != null) photosPanel.setControlsVisible("photos".equals(currentTab));
        if (musicPanel != null) musicPanel.setControlsVisible("music".equals(currentTab));
        if (robotHudBox != null) robotHudBox.setVisibility("robot".equals(currentTab) ? View.VISIBLE : View.GONE);
        scheduleDockHide();
    }

    private void hideAmbientControls() {
        if (facePickerBar != null) facePickerBar.setVisibility(View.GONE);
        if ("home".equals(currentTab) || "clock".equals(currentTab) || "photos".equals(currentTab) || "music".equals(currentTab) || "artists".equals(currentTab) || "horoscope".equals(currentTab) || "robot".equals(currentTab)) {
            dockScroll.setVisibility(View.GONE);
            if (photosPanel != null) photosPanel.setControlsVisible(false);
            if (musicPanel != null) musicPanel.setControlsVisible(false);
            if ("robot".equals(currentTab) && robotHudBox != null) robotHudBox.setVisibility(View.GONE);
            applyLowProfile();
        }
    }

    private void scheduleDockHide() {
        uiHandler.removeCallbacks(autoHideDock);
        if ("home".equals(currentTab) || "clock".equals(currentTab) || "photos".equals(currentTab) || "music".equals(currentTab) || "artists".equals(currentTab) || "horoscope".equals(currentTab) || "robot".equals(currentTab)) {
            long delay = "clock".equals(currentTab) ? 3500L : 4600L;
            uiHandler.postDelayed(autoHideDock, delay);
        }
    }

    private int tabIndex(String tab) {
        for (int i = 0; i < TAB_IDS.length; i++) {
            if (TAB_IDS[i].equals(tab)) return i;
        }
        return 1;
    }

    private View ensureTabView(int idx) {
        if (tabViews[idx] != null) return tabViews[idx];
        View created;
        switch (idx) {
            case 0:
                homePanel = new DashboardViews.HomePanel(ui);
                created = homePanel.root;
                break;
            case 1:
                FrameLayout clockWrap = new FrameLayout(this);
                clockView = new ClockCanvasView(this, sync);
                if (pendingClockBmp != null) {
                    clockView.setWallpaperBitmap(pendingClockBmp);
                    pendingClockBmp = null;
                }
                clockWrap.addView(clockView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                // Semantic companion view exposing live time/date/face to TalkBack without making Canvas interactive
                clockSemanticTv = new TextView(this);
                clockSemanticTv.setTextColor(Color.TRANSPARENT);
                clockSemanticTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                clockSemanticTv.setFocusable(true);
                clockSemanticTv.setContentDescription(clockView.getAccessibilitySummary());
                clockView.setAccessibilityUpdateListener(new ClockCanvasView.AccessibilityUpdateListener() {
                    @Override public void onClockSemanticChanged(String summary) {
                        if (clockSemanticTv != null) {
                            clockSemanticTv.setText(summary);
                            clockSemanticTv.setContentDescription(summary);
                        }
                    }
                });
                clockWrap.addView(clockSemanticTv, new FrameLayout.LayoutParams(UiTokens.dp(this, 48), UiTokens.dp(this, 48), Gravity.TOP | Gravity.LEFT));
                created = clockWrap;
                break;
            case 2:
                photosPanel = new DashboardViews.PhotosPanel(ui);
                created = photosPanel.root;
                break;
            case 3:
                musicPanel = new DashboardViews.MusicPanel(ui);
                created = musicPanel.root;
                break;
            case 4:
                artistsPanel = new DashboardViews.ArtistsPanel(ui);
                created = artistsPanel.root;
                break;
            case 5:
                horoscopePanel = new DashboardViews.HoroscopePanel(ui);
                created = horoscopePanel.root;
                break;
            case 6:
                created = buildRobotTabView();
                break;
            case 7:
                appsPanel = new DashboardViews.AppsPanel(ui);
                created = appsPanel.root;
                break;
            case 8:
                focusPanel = new DashboardViews.FocusPanel(ui);
                created = focusPanel.root;
                break;
            case 9:
                notesPanel = new DashboardViews.NotesPanel(ui);
                created = notesPanel.root;
                break;
            default:
                settingsPanel = new DashboardViews.SettingsPanel(ui);
                created = settingsPanel.root;
                break;
        }
        tabViews[idx] = created;
        stageFrame.addView(created, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return created;
    }

    private View buildRobotTabView() {
        robotOverlayWrap = new FrameLayout(this);
        robotView = new RobotCanvasView(this, sync);
        robotOverlayWrap.addView(robotView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top speech pill (serves as semantic live summary for companion pet + mood)
        robotSpeechTv = new TextView(this);
        robotSpeechTv.setText("Hi! Tap me for cute gestures ♪");
        robotSpeechTv.setTextColor(UiTokens.TEXT_PRIMARY);
        robotSpeechTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        robotSpeechTv.setTypeface(UiTokens.typefaceMedium());
        robotSpeechTv.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 10), UiTokens.dp(this, 16), UiTokens.dp(this, 10));
        robotSpeechTv.setBackground(UiTokens.surface(UiTokens.RAISED_INK, UiTokens.BASE_INK, UiTokens.HAIRLINE_16, UiTokens.dp(this, 999), UiTokens.dp(this, 1)));
        robotSpeechTv.setSingleLine(true);
        robotSpeechTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        robotSpeechTv.setFocusable(true);
        UiTokens.enforceTouchTarget(this, robotSpeechTv, 48, 48);
        FrameLayout.LayoutParams spLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
        spLp.topMargin = UiTokens.dp(this, 12);
        spLp.leftMargin = UiTokens.dp(this, 14);
        spLp.rightMargin = UiTokens.dp(this, 236);
        robotOverlayWrap.addView(robotSpeechTv, spLp);

        // Top-left/center-right Pet switcher modal trigger (48dp target, never crammed)
        robotPetBtn = UiTokens.makeActionButton(this, "Pet · " + robotView.getBotLabel(), UiTokens.GRAPHITE, UiTokens.GOLD, 16, "Choose desk companion pet");
        robotPetBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPetSelectorModal(); }
        });
        FrameLayout.LayoutParams pBtnLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
        pBtnLp.topMargin = UiTokens.dp(this, 12);
        pBtnLp.rightMargin = UiTokens.dp(this, 108); // leaves space next to 48dp Menu button
        robotOverlayWrap.addView(robotPetBtn, pBtnLp);

        robotHudBox = new LinearLayout(this);
        robotHudBox.setOrientation(LinearLayout.VERTICAL);
        robotHudBox.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams rhLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        rhLp.bottomMargin = UiTokens.dp(this, 76);
        rhLp.leftMargin = UiTokens.dp(this, 12);
        rhLp.rightMargin = UiTokens.dp(this, 12);
        robotOverlayWrap.addView(robotHudBox, rhLp);
        rebuildRobotGestureTray();

        robotView.setSpeechListener(new RobotCanvasView.SpeechListener() {
            @Override public void onSpeech(String text) {
                if (robotSpeechTv != null) {
                    robotSpeechTv.setText(text);
                    robotSpeechTv.setContentDescription(robotView.getBotLabel() + " says: " + text);
                }
            }
        });
        return robotOverlayWrap;
    }

    private void rebuildRobotGestureTray() {
        if (robotHudBox == null || robotView == null) return;
        robotHudBox.removeAllViews();
        robotGestureBtns.clear();

        String[][] gestures = {{"Auto", "auto"}, {"Wave", "wave"}, {"Love ♥", "love"}, {"Dance ♪", "dance"}, {"Sparkle ★", "sparkle"}, {"Sleepy", "sleepy"}};
        boolean portrait = isPortrait();
        if (portrait) {
            // 3x2 grid of 48dp+ buttons spaced cleanly
            for (int r = 0; r < 2; r++) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_HORIZONTAL);
                for (int c = 0; c < 3; c++) {
                    final String[] g = gestures[r * 3 + c];
                    Button b = makeRobotGestureBtn(g[0], g[1]);
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (c > 0) blp.leftMargin = UiTokens.dp(this, 8);
                    row.addView(b, blp);
                }
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (r > 0) rlp.topMargin = UiTokens.dp(this, 8);
                robotHudBox.addView(row, rlp);
            }
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < gestures.length; i++) {
                final String[] g = gestures[i];
                Button b = makeRobotGestureBtn(g[0], g[1]);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) blp.leftMargin = UiTokens.dp(this, 8);
                row.addView(b, blp);
            }
            hsv.addView(row);
            robotHudBox.addView(hsv);
        }
        refreshRobotGestureSelection();
    }

    private Button makeRobotGestureBtn(String label, final String gid) {
        Button b = UiTokens.makeActionButton(this, label, UiTokens.GRAPHITE, UiTokens.TEXT_PRIMARY, 16, label + " gesture");
        b.setTag(gid);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                robotView.setGesture(gid);
                refreshRobotGestureSelection();
                scheduleDockHide();
            }
        });
        robotGestureBtns.add(b);
        return b;
    }

    private void refreshRobotGestureSelection() {
        if (robotView == null) return;
        String curMode = robotView.getMode();
        for (Button b : robotGestureBtns) {
            boolean sel = curMode.equals(b.getTag());
            b.setBackground(UiTokens.controlDrawable(
                this,
                sel ? UiTokens.CYAN : UiTokens.GRAPHITE,
                Color.parseColor("#354259"),
                sel ? UiTokens.TEXT_PRIMARY : UiTokens.HAIRLINE_14,
                16
            ));
            b.setTextColor(sel ? UiTokens.BASE_INK : UiTokens.TEXT_PRIMARY);
        }
    }

    private void switchTab(String tab, boolean quietStart) {
        int prevIdx = tabIndex(currentTab);
        int nextIdx = tabIndex(tab);
        int dir = (!quietStart && nextIdx != prevIdx) ? (nextIdx > prevIdx ? 1 : -1) : 0;
        switchTab(tab, quietStart, dir);
    }

    private void switchTab(String tab, boolean quietStart, int slideDir) {
        int prevIdx = tabIndex(currentTab);
        View outView = (prevIdx >= 0 && prevIdx < tabViews.length) ? tabViews[prevIdx] : null;
        int idx = tabIndex(tab);
        tab = TAB_IDS[idx];
        boolean tabChanged = !tab.equals(currentTab) && outView != null;
        if (tabChanged && "notes".equals(currentTab) && notesPanel != null) {
            notesPanel.flushPendingSave();
        }
        currentTab = tab;
        if (!"clock".equals(tab) && facePickerBar != null) {
            facePickerBar.setVisibility(View.GONE);
        }
        sync.getPrefs().edit().putString("active_tab", tab).apply();
        sync.setScreenAndPerf(tab, null);

        View inView;
        try {
            inView = ensureTabView(idx);
        } catch (Throwable t) {
            recordCrashSync(getApplicationContext(), "ui-tab:" + tab, t);
            int fallbackIdx = idx == 1 ? 0 : 1;
            Toast.makeText(this, "Recovered tab (" + tab + ") -> " + TAB_LABELS[fallbackIdx], Toast.LENGTH_SHORT).show();
            idx = fallbackIdx;
            tab = TAB_IDS[fallbackIdx];
            currentTab = tab;
            sync.getPrefs().edit().putString("active_tab", tab).apply();
            inView = ensureTabView(fallbackIdx);
        }
        long policyDur = MotionPolicy.transitionDurationMs(sync.getPerfMode(), sync.isReducedMotion());
        boolean animate = !quietStart && tabChanged && outView != inView && !sync.isReducedMotion();
        long slideDur = Math.max(300L, policyDur);
        float stageW = stageFrame.getWidth() > 0 ? stageFrame.getWidth() : 1024f;
        int dir = slideDir != 0 ? slideDir : (idx >= prevIdx ? 1 : -1);

        for (int i = 0; i < tabViews.length; i++) {
            View v = tabViews[i];
            if (v == null) continue;
            v.animate().cancel();
            if (i == idx) {
                v.setVisibility(View.VISIBLE);
                if (animate) {
                    // Deck card glide + zoom-to-focus transition (smooth API 17 hardware transform)
                    v.setTranslationX(dir * stageW * 0.56f);
                    v.setScaleX(0.88f);
                    v.setScaleY(0.88f);
                    v.setAlpha(0.18f);
                    v.bringToFront();
                    v.animate()
                        .translationX(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(slideDur)
                        .setInterpolator(new DecelerateInterpolator(1.8f))
                        .setListener(null)
                        .start();
                } else {
                    v.setTranslationX(0f);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    v.setAlpha(1f);
                }
            } else if (animate && v == outView) {
                final View closing = v;
                final String closingTab = TAB_IDS[i];
                closing.setVisibility(View.VISIBLE);
                closing.setTranslationX(0f);
                closing.setScaleX(1f);
                closing.setScaleY(1f);
                closing.setAlpha(1f);
                closing.animate()
                    .translationX(-dir * stageW * 0.36f)
                    .scaleX(0.90f)
                    .scaleY(0.90f)
                    .alpha(0f)
                    .setDuration(Math.max(240L, slideDur - 30L))
                    .setInterpolator(new DecelerateInterpolator(1.4f))
                    .setListener(new AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(Animator animation) {
                            closing.setTranslationX(0f);
                            closing.setScaleX(1f);
                            closing.setScaleY(1f);
                            closing.setAlpha(1f);
                            if (!closingTab.equals(currentTab)) closing.setVisibility(View.GONE);
                        }
                        @Override public void onAnimationCancel(Animator animation) {
                            closing.setTranslationX(0f);
                            closing.setScaleX(1f);
                            closing.setScaleY(1f);
                            closing.setAlpha(1f);
                            if (!closingTab.equals(currentTab)) closing.setVisibility(View.GONE);
                        }
                    })
                    .start();
            } else {
                v.setTranslationX(0f);
                v.setScaleX(1f);
                v.setScaleY(1f);
                v.setAlpha(1f);
                v.setVisibility(View.GONE);
            }
        }

        if (homePanel != null) homePanel.setActive("home".equals(tab));
        if (clockView != null) clockView.setActive("clock".equals(tab));
        if (robotView != null) robotView.setActive("robot".equals(tab));
        if (musicPanel != null) musicPanel.setActive("music".equals(tab));
        if (artistsPanel != null) artistsPanel.setActive("artists".equals(tab));
        if (horoscopePanel != null) horoscopePanel.setActive("horoscope".equals(tab));
        if (appsPanel != null) appsPanel.setActive("apps".equals(tab));
        if (focusPanel != null) focusPanel.setActive("focus".equals(tab));
        if (photosPanel != null && !"photos".equals(tab)) photosPanel.stopSlideshow();

        if ("home".equals(tab) && homePanel != null) homePanel.refresh();
        else if ("photos".equals(tab) && photosPanel != null) photosPanel.refreshList();
        else if ("artists".equals(tab) && artistsPanel != null) artistsPanel.refresh();
        else if ("horoscope".equals(tab) && horoscopePanel != null) horoscopePanel.refresh();
        else if ("apps".equals(tab) && appsPanel != null) appsPanel.refresh();
        else if ("notes".equals(tab) && notesPanel != null) notesPanel.refresh();
        else if ("settings".equals(tab) && settingsPanel != null) settingsPanel.refresh();

        boolean immersive = "clock".equals(tab) || "photos".equals(tab) || "music".equals(tab) || "artists".equals(tab) || "horoscope".equals(tab) || "robot".equals(tab);
        ambientMenuBtn.setVisibility(immersive ? View.VISIBLE : View.GONE);
        refreshDockSelection();

        if (quietStart && ("clock".equals(tab) || "photos".equals(tab) || "music".equals(tab) || "artists".equals(tab) || "horoscope".equals(tab) || "home".equals(tab))) {
            hideAmbientControls();
        } else {
            showAmbientControls();
        }
    }

    private void loadClockWallpaper(String url) {
        int[] target = ClockMetrics.viewportBitmapTarget(
            stageFrame != null ? stageFrame.getWidth() : 0,
            stageFrame != null ? stageFrame.getHeight() : 0,
            isPortrait()
        );
        boolean isForegroundPng = url != null && (url.startsWith("/photo/foreground") || url.startsWith("/wallpaper/foreground"));
        sync.loadBitmapAsync(url, target[0], target[1], !isForegroundPng, new SyncEngine.DataCallback<Bitmap>() {
            @Override public void onResult(Bitmap bmp) {
                if (bmp != null) {
                    if (clockView != null) {
                        clockView.setWallpaperBitmap(bmp);
                        pendingClockBmp = null;
                    } else {
                        pendingClockBmp = bmp;
                    }
                }
            }
        });
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        buildDock();
        rebuildRobotGestureTray();
        if (pairingOverlay != null && pairingOverlay.getVisibility() == View.VISIBLE) {
            pairingOverlay.refreshLayoutForOrientation();
        }
        if (homePanel != null) homePanel.onOrientationChanged();
        if (photosPanel != null) photosPanel.onOrientationChanged();
        if (musicPanel != null) musicPanel.onOrientationChanged();
        if (horoscopePanel != null) horoscopePanel.onOrientationChanged();
        if (appsPanel != null) appsPanel.onOrientationChanged();
        if (focusPanel != null) focusPanel.onOrientationChanged();
        if (notesPanel != null) notesPanel.onOrientationChanged();
        if (settingsPanel != null) settingsPanel.onOrientationChanged();
    }

    @Override public void onNavigate(String tab) { switchTab(tab, false); }
    @Override public void onWallpaperSelected(String url, String fgUrl) { loadClockWallpaper(url); }
    @Override public void onRevealDock() { showAmbientControls(); }
    @Override public void onThemeChanged() { recreate(); }

    @Override
    public void onConnectionChanged() {
        if (homePanel != null && "home".equals(currentTab)) homePanel.refresh();
        if (appsPanel != null && "apps".equals(currentTab)) appsPanel.refresh();
        if (settingsPanel != null && "settings".equals(currentTab)) settingsPanel.refresh();
        if (clockView != null && "clock".equals(currentTab)) clockView.invalidate();
        if (pairingOverlay != null && pairingOverlay.getVisibility() == View.VISIBLE) {
            if (sync.isConnected()) {
                pairingOverlay.setPairingState(PairingOverlayView.STATE_CONNECTED, "Connected via " + sync.getTransportMode());
                UiTokens.announce(rootFrame, "Connected to Windows companion");
            }
        }
    }

    @Override
    public void onStateUpdated(String what) {
        if ("home".equals(currentTab) && homePanel != null) homePanel.refresh();
        else if ("music".equals(currentTab) && musicPanel != null && ("media".equals(what) || "all".equals(what))) musicPanel.refresh();
        else if ("artists".equals(currentTab) && artistsPanel != null && ("media".equals(what) || "all".equals(what))) artistsPanel.refresh();
        else if ("horoscope".equals(currentTab) && horoscopePanel != null && ("horoscope".equals(what) || "all".equals(what))) horoscopePanel.refresh();
        else if ("focus".equals(currentTab) && focusPanel != null && ("focus".equals(what) || "all".equals(what))) focusPanel.updateTimerDisplay();
        else if ("notes".equals(currentTab) && notesPanel != null && ("note".equals(what) || "all".equals(what) || "conflict".equals(what))) notesPanel.refresh();
        else if ("settings".equals(currentTab) && settingsPanel != null) settingsPanel.refresh();

        if ("photo".equals(what)) {
            if (photosPanel != null) photosPanel.reloadIfShowingPersonal();
            if (homePanel != null) homePanel.invalidatePersonalPhoto();
            String selWp = sync.getPrefs().getString("selected_wp", "");
            if ("/photo/background".equals(selWp) || "/wallpaper/background".equals(selWp)) {
                loadClockWallpaper(selWp);
            }
        }

        if ("conflict".equals(what)) {
            UiTokens.announce(rootFrame, "Sync conflict detected on Notes or Checklist");
        }
    }

    @Override
    public void onPairingResult(final boolean ok, final String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        UiTokens.announce(rootFrame, message);
        if (pairingOverlay != null && pairingOverlay.getVisibility() == View.VISIBLE) {
            pairingOverlay.syncFromEngineError(ok, message);
            if (ok) {
                uiHandler.postDelayed(new Runnable() {
                    @Override public void run() {
                        dismissPairingOverlay();
                    }
                }, 900L);
            }
        }
        if (ok && settingsPanel != null && "settings".equals(currentTab)) settingsPanel.refresh();
    }

    @Override
    public void onToast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void dismissPairingOverlay() {
        if (pairingOverlay != null) {
            rootFrame.removeView(pairingOverlay);
            pairingOverlay = null;
        }
    }

    @Override
    public void onShowPairDialog() {
        if (isFinishing()) return;
        if (pairingOverlay != null) {
            pairingOverlay.setVisibility(View.VISIBLE);
            pairingOverlay.bringToFront();
            return;
        }
        pairingOverlay = new PairingOverlayView(this, sync, new PairingOverlayView.Callback() {
            @Override public void onDismissOffline() { dismissPairingOverlay(); }
            @Override public void onStartDiscovery() { runDiscoveryIntoOverlay(); }
            @Override public void onPairWifi(String ip, int httpPort, int streamPort, String pin) {
                sync.setConnConfig("wifi", ip, httpPort, streamPort);
                sync.pairWithCode(ip, httpPort, pin);
            }
            @Override public void onPairUsb(String pin) {
                sync.setConnConfig("usb", "127.0.0.1", 8780, 8783);
                if (pin != null && pin.length() == 6) {
                    sync.pairWithCode("127.0.0.1", 8780, pin);
                } else {
                    Toast.makeText(MainActivity.this, "USB mode armed. Run connect-usb.ps1 on PC!", Toast.LENGTH_LONG).show();
                }
            }
        });
        rootFrame.addView(pairingOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        runDiscoveryIntoOverlay();
    }

    private void runDiscoveryIntoOverlay() {
        sync.discoverHosts(new SyncEngine.DiscoverCallback() {
            @Override public void onFound(List<SyncEngine.DiscoveredHost> hosts) {
                if (pairingOverlay != null) pairingOverlay.setLastHosts(hosts);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyLowProfile();
        uiHandler.removeCallbacks(ambientClockMinuteTick);
        uiHandler.post(ambientClockMinuteTick);
        switchTab(currentTab, true);
        sync.setAppVisible(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (notesPanel != null) notesPanel.flushPendingSave();
        uiHandler.removeCallbacks(autoHideDock);
        uiHandler.removeCallbacks(ambientClockMinuteTick);
        if (homePanel != null) homePanel.setActive(false);
        if (clockView != null) clockView.setActive(false);
        if (robotView != null) robotView.setActive(false);
        if (musicPanel != null) musicPanel.setActive(false);
        if (artistsPanel != null) artistsPanel.setActive(false);
        if (horoscopePanel != null) horoscopePanel.setActive(false);
        if (appsPanel != null) appsPanel.setActive(false);
        if (focusPanel != null) focusPanel.setActive(false);
        if (photosPanel != null) photosPanel.stopSlideshow();
        sync.setAppVisible(false);
    }

    @Override
    public void onBackPressed() {
        if (moreOverlay != null) {
            closeMoreSheet();
            return;
        }
        if (petPickerOverlay != null) {
            closePetSelectorModal();
            return;
        }
        if (photosPanel != null && photosPanel.isLibraryOpen()) {
            photosPanel.closeLibrary();
            return;
        }
        if (musicPanel != null && musicPanel.isToolsOpen()) {
            musicPanel.closeTools();
            return;
        }
        if (artistsPanel != null && artistsPanel.isDetailOpen()) {
            artistsPanel.closeDetail();
            return;
        }
        if (pairingOverlay != null && pairingOverlay.getVisibility() == View.VISIBLE) {
            dismissPairingOverlay();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(batteryReceiver); } catch (Throwable ignored) {}
        uiHandler.removeCallbacksAndMessages(null);
        pendingClockBmp = null;
        if (ui != null) ui.dismissActiveDialog();
        if (crashDialog != null && crashDialog.isShowing()) {
            try { crashDialog.dismiss(); } catch (Throwable ignored) {}
        }
        sync.removeListener(this);
        sync.stop();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (cache != null) cache.trimMemory(level);
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (cache != null) cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
    }
}
