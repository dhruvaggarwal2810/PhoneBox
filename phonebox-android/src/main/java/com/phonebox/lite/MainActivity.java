package com.phonebox.lite;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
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
 * Fullscreen ambient desk companion for HP 7 Plus (Android 4.2.2 API 17).
 * Mirrors the PhoneBox Lite / Apple HomeView UI:
 * - Hides floating navigation by default on ambient screens (slide up or tap to reveal)
 * - Swipe left or right anywhere on screen for smooth slide transitions across windows
 * - 10 destinations: Home, Clock, Photos, Music, Horoscope, Robot, Apps, Focus, Notes, Settings
 */
public final class MainActivity extends Activity implements SyncEngine.Listener, DashboardViews.NavCallback {

    private AssetCache cache;
    private SyncEngine sync;
    private DashboardViews ui;

    private FrameLayout rootFrame;
    private FrameLayout stageFrame;
    private View dimOverlay;
    private LinearLayout dockBar;
    private HorizontalScrollView dockScroll;
    private HorizontalScrollView facePickerBar;
    private LinearLayout robotHudBar;
    private HorizontalScrollView robotHudScroll;
    private TextView robotSpeechTv;
    private Button robotMenuBtn;

    private ClockCanvasView clockView;
    private RobotCanvasView robotView;
    private DashboardViews.HomePanel homePanel;
    private DashboardViews.PhotosPanel photosPanel;
    private DashboardViews.MusicPanel musicPanel;
    private DashboardViews.HoroscopePanel horoscopePanel;
    private DashboardViews.AppsPanel appsPanel;
    private DashboardViews.FocusPanel focusPanel;
    private DashboardViews.NotesPanel notesPanel;
    private DashboardViews.SettingsPanel settingsPanel;

    private final List<Button> navBtns = new ArrayList<Button>();
    private final String[] TAB_IDS = {"home", "clock", "photos", "music", "horoscope", "robot", "apps", "focus", "notes", "settings"};
    private final String[] TAB_LABELS = {"Home", "Clock", "Photos", "Music", "Horoscope", "Robot", "Apps", "Focus", "Notes", "Settings"};

    private String currentTab = "clock";
    private int dimLevel = 0; // 0 = off, 1 = 35%, 2 = 68%
    private final View[] tabViews = new View[TAB_IDS.length];
    private Bitmap pendingClockBmp = null;
    private AlertDialog pairDialog;
    private AlertDialog crashDialog;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private float touchStartY = 0f;
    private float touchStartX = 0f;
    private float touchStartRawX = 0f;
    private float touchStartRawY = 0f;
    private boolean touchStartedInHoriz = false;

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

        cache = new AssetCache(this);
        sync = new SyncEngine(this, cache);
        ui = new DashboardViews(this, sync, cache, this);

        buildLayout();
        setContentView(rootFrame);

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
            }, 450L);
        }
    }

    private void installCrashRecorder() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable ex) {
                recordCrashSync(thread != null ? thread.getName() : "unknown", ex);
                if (prev != null) {
                    prev.uncaughtException(thread, ex);
                }
            }
        });
    }

    private void recordCrashSync(String threadName, Throwable ex) {
        try {
            String trace = "Thread: " + threadName + "\n" + Log.getStackTraceString(ex);
            getSharedPreferences("phonebox_native", MODE_PRIVATE)
                .edit()
                .putString("last_crash", trace)
                .putString("active_tab", "clock")
                .commit();
            File f = new File(getFilesDir(), "last_crash.txt");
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
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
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

    private void applyLowProfile() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LOW_PROFILE);
        } catch (Throwable ignored) {}
    }

    private void buildLayout() {
        int[] pal = ui.getThemeColors();
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(pal[0]);

        stageFrame = new FrameLayout(this);
        rootFrame.addView(stageFrame, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Software screen dimmer overlay (touch-transparent)
        dimOverlay = new View(this);
        dimOverlay.setBackgroundColor(Color.TRANSPARENT);
        dimOverlay.setClickable(false);
        rootFrame.addView(dimOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating Clock Face picker pill (#nt-face-picker style)
        facePickerBar = new HorizontalScrollView(this);
        facePickerBar.setHorizontalScrollBarEnabled(false);
        facePickerBar.setBackground(DashboardViews.roundRect(Color.parseColor("#EB18191E"), Color.parseColor("#24FFFFFF"), ui.dp(22), ui.dp(1)));
        LinearLayout fpRow = new LinearLayout(this);
        fpRow.setOrientation(LinearLayout.HORIZONTAL);
        fpRow.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
        for (int i = 0; i < ClockCanvasView.FACES.length; i++) {
            final String fid = ClockCanvasView.FACES[i];
            Button fb = makeBarBtn(ClockCanvasView.FACE_LABELS[i], Color.parseColor("#D0D5DF"), ui.dp(11), ui.dp(6));
            fb.setBackground(DashboardViews.roundRect(Color.TRANSPARENT, Color.TRANSPARENT, ui.dp(999), 0));
            fb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    ensureTabView(1);
                    if (clockView != null) clockView.setFace(fid);
                    refreshFacePickerSelection();
                    scheduleDockHide();
                }
            });
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.rightMargin = ui.dp(4);
            fpRow.addView(fb, flp);
        }
        facePickerBar.addView(fpRow);
        FrameLayout.LayoutParams fpWrap = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        fpWrap.bottomMargin = ui.dp(64);
        fpWrap.leftMargin = ui.dp(12);
        fpWrap.rightMargin = ui.dp(12);
        facePickerBar.setVisibility(View.GONE);
        rootFrame.addView(facePickerBar, fpWrap);

        // Floating Bottom Navigation Dock (#nt-nav style inside HorizontalScrollView so never clips on 600dp portrait!)
        dockScroll = new HorizontalScrollView(this);
        dockScroll.setHorizontalScrollBarEnabled(false);
        dockScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        dockScroll.setBackground(DashboardViews.roundRect(Color.parseColor("#F0121419"), Color.parseColor("#2AFFFFFF"), ui.dp(26), ui.dp(1)));

        dockBar = new LinearLayout(this);
        dockBar.setOrientation(LinearLayout.HORIZONTAL);
        dockBar.setGravity(Gravity.CENTER_VERTICAL);
        dockBar.setPadding(ui.dp(8), ui.dp(5), ui.dp(8), ui.dp(5));

        for (int i = 0; i < TAB_IDS.length; i++) {
            final String tid = TAB_IDS[i];
            Button b = makeBarBtn(TAB_LABELS[i], Color.parseColor("#B8BEC8"), ui.dp(11), ui.dp(7));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchTab(tid, false); }
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = ui.dp(3);
            dockBar.addView(b, blp);
            navBtns.add(b);
        }

        final Button dimBtn = makeBarBtn("Night", Color.parseColor("#FFD60A"), ui.dp(11), ui.dp(7));
        dimBtn.setBackground(DashboardViews.roundRect(Color.TRANSPARENT, Color.TRANSPARENT, ui.dp(999), 0));
        dimBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dimLevel = (dimLevel + 1) % 3;
                int alpha = dimLevel == 0 ? 0 : (dimLevel == 1 ? 110 : 185);
                dimOverlay.setBackgroundColor(Color.argb(alpha, 0, 0, 0));
                dimBtn.setText(dimLevel == 0 ? "Night" : (dimLevel == 1 ? "Dim" : "Dark"));
                scheduleDockHide();
            }
        });
        dockBar.addView(dimBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dockScroll.addView(dockBar);

        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dockLp.bottomMargin = ui.dp(10);
        dockLp.leftMargin = ui.dp(10);
        dockLp.rightMargin = ui.dp(10);
        rootFrame.addView(dockScroll, dockLp);
        refreshFacePickerSelection();
    }

    private Button makeBarBtn(String text, int color, int padH, int padV) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(color);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setGravity(Gravity.CENTER);
        b.setPadding(padH, padV, padH, padV);
        return b;
    }

    private void refreshFacePickerSelection() {
        LinearLayout row = (LinearLayout) facePickerBar.getChildAt(0);
        String cur = clockView != null ? clockView.getFace() : sync.getPrefs().getString("clock_face", "orange");
        for (int i = 0; i < row.getChildCount(); i++) {
            Button b = (Button) row.getChildAt(i);
            boolean sel = ClockCanvasView.FACES[i].equals(cur);
            b.setBackground(DashboardViews.roundRect(
                sel ? Color.parseColor("#3DFFFFFF") : Color.TRANSPARENT,
                Color.TRANSPARENT, ui.dp(999), 0
            ));
            b.setTextColor(sel ? Color.WHITE : Color.parseColor("#B8BEC8"));
        }
    }

    private boolean isInsideHorizontalControl(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        if (rawX < loc[0] || rawX > loc[0] + v.getWidth() || rawY < loc[1] || rawY > loc[1] + v.getHeight()) {
            return false;
        }
        if (v instanceof HorizontalScrollView || v instanceof SeekBar || v.getClass().getSimpleName().contains("Seek")) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                if (isInsideHorizontalControl(vg.getChildAt(i), rawX, rawY)) return true;
            }
        }
        return false;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN) {
            touchStartY = ev.getY();
            touchStartX = ev.getX();
            touchStartRawX = ev.getRawX();
            touchStartRawY = ev.getRawY();
            touchStartedInHoriz = isInsideHorizontalControl(rootFrame, touchStartRawX, touchStartRawY);
        } else if (ev.getAction() == MotionEvent.ACTION_UP) {
            float dy = ev.getY() - touchStartY;
            float dxSigned = ev.getX() - touchStartX;
            float dx = Math.abs(dxSigned);
            int h = rootFrame.getHeight();
            boolean swipeUpFromBottom = dy < -ui.dp(32) && Math.abs(dy) > dx && touchStartY > h * 0.55f;
            boolean swipeHoriz = !touchStartedInHoriz && dx > ui.dp(56) && dx > Math.abs(dy) * 1.35f;
            boolean tap = Math.abs(dy) < ui.dp(16) && dx < ui.dp(16);

            if (swipeHoriz) {
                int cur = tabIndex(currentTab);
                int dir = dxSigned < 0 ? 1 : -1;
                int nextIdx = (cur + dir + TAB_IDS.length) % TAB_IDS.length;
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                switchTab(TAB_IDS[nextIdx], false, dir);
                return true;
            }

            if (dockScroll.getVisibility() != View.VISIBLE) {
                if (swipeUpFromBottom || (tap && ("clock".equals(currentTab) || "photos".equals(currentTab) || "robot".equals(currentTab) || "home".equals(currentTab) || "music".equals(currentTab) || "horoscope".equals(currentTab)))) {
                    showAmbientControls();
                    if (swipeUpFromBottom) return true;
                }
            } else {
                scheduleDockHide();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void showAmbientControls() {
        dockScroll.setVisibility(View.VISIBLE);
        if ("clock".equals(currentTab)) facePickerBar.setVisibility(View.VISIBLE);
        if ("photos".equals(currentTab) && photosPanel != null) photosPanel.setControlsVisible(true);
        if ("music".equals(currentTab) && musicPanel != null) musicPanel.setControlsVisible(true);
        if ("robot".equals(currentTab) && robotHudScroll != null) robotHudScroll.setVisibility(View.VISIBLE);
        scheduleDockHide();
    }

    private void hideAmbientControls() {
        if ("home".equals(currentTab) || "clock".equals(currentTab) || "photos".equals(currentTab) || "music".equals(currentTab) || "robot".equals(currentTab)) {
            dockScroll.setVisibility(View.GONE);
            facePickerBar.setVisibility(View.GONE);
            if (photosPanel != null) photosPanel.setControlsVisible(false);
            if (musicPanel != null) musicPanel.setControlsVisible(false);
            if ("robot".equals(currentTab) && robotHudScroll != null) robotHudScroll.setVisibility(View.GONE);
            applyLowProfile();
        }
    }

    private void scheduleDockHide() {
        uiHandler.removeCallbacks(autoHideDock);
        if ("home".equals(currentTab) || "clock".equals(currentTab) || "photos".equals(currentTab) || "music".equals(currentTab) || "robot".equals(currentTab)) {
            uiHandler.postDelayed(autoHideDock, 5000L);
        }
    }

    private int tabIndex(String tab) {
        for (int i = 0; i < TAB_IDS.length; i++) {
            if (TAB_IDS[i].equals(tab)) return i;
        }
        return 1; // default clock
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
                clockView = new ClockCanvasView(this, sync);
                if (pendingClockBmp != null) clockView.setWallpaperBitmap(pendingClockBmp);
                created = clockView;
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
                horoscopePanel = new DashboardViews.HoroscopePanel(ui);
                created = horoscopePanel.root;
                break;
            case 5:
                robotView = new RobotCanvasView(this, sync);
                FrameLayout robotWrap = new FrameLayout(this);
                robotWrap.addView(robotView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                robotSpeechTv = new TextView(this);
                robotSpeechTv.setText("Hi! Tap me for cute gestures ♪");
                robotSpeechTv.setTextColor(Color.parseColor("#D7E7FF"));
                robotSpeechTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                robotSpeechTv.setTypeface(Typeface.DEFAULT_BOLD);
                robotSpeechTv.setPadding(ui.dp(16), ui.dp(7), ui.dp(16), ui.dp(7));
                robotSpeechTv.setBackground(DashboardViews.roundRect(Color.parseColor("#18FFFFFF"), Color.parseColor("#2AFFFFFF"), ui.dp(999), ui.dp(1)));
                FrameLayout.LayoutParams spLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                spLp.topMargin = ui.dp(14);
                robotWrap.addView(robotSpeechTv, spLp);

                robotHudBar = new LinearLayout(this);
                robotHudBar.setOrientation(LinearLayout.HORIZONTAL);
                String[][] pets = {{"EMO", "emo"}, {"Eilik", "eilik"}, {"Mochi Cat", "mochi"}, {"Biscuit Pup", "biscuit"}, {"Boba Panda", "boba"}};
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.rightMargin = ui.dp(6);
                for (final String[] pt : pets) {
                    Button pb = makeBarBtn(pt[0], Color.parseColor("#FFD60A"), ui.dp(12), ui.dp(7));
                    pb.setBackground(DashboardViews.roundRect(Color.parseColor("#2A1B273A"), Color.parseColor("#38FFD60A"), ui.dp(999), ui.dp(1)));
                    pb.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            robotView.setBotStyle(pt[1]);
                            scheduleDockHide();
                        }
                    });
                    robotHudBar.addView(pb, blp);
                }
                String[][] gestures = {{"Auto", "auto"}, {"Wave", "wave"}, {"Love ♥", "love"}, {"Dance ♪", "dance"}, {"Sparkle ★", "sparkle"}, {"Sleepy", "sleepy"}};
                for (final String[] g : gestures) {
                    Button b = makeBarBtn(g[0], Color.parseColor("#E5EEFB"), ui.dp(12), ui.dp(7));
                    b.setBackground(DashboardViews.roundRect(Color.parseColor("#22FFFFFF"), Color.parseColor("#26FFFFFF"), ui.dp(999), ui.dp(1)));
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            robotView.setGesture(g[1]);
                            scheduleDockHide();
                        }
                    });
                    robotHudBar.addView(b, blp);
                }
                robotHudScroll = new HorizontalScrollView(this);
                robotHudScroll.setHorizontalScrollBarEnabled(false);
                robotHudScroll.addView(robotHudBar);
                FrameLayout.LayoutParams rhLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                rhLp.bottomMargin = ui.dp(74);
                robotWrap.addView(robotHudScroll, rhLp);

                // Always-reachable top-right Menu pill so Robot navigation & pet switcher are never hidden/trapped
                robotMenuBtn = makeBarBtn("Menu · Pets", Color.WHITE, ui.dp(12), ui.dp(7));
                robotMenuBtn.setBackground(DashboardViews.roundRect(Color.parseColor("#44141822"), Color.parseColor("#38FFFFFF"), ui.dp(999), ui.dp(1)));
                robotMenuBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { showAmbientControls(); }
                });
                FrameLayout.LayoutParams rmLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
                rmLp.topMargin = ui.dp(14);
                rmLp.rightMargin = ui.dp(16);
                robotWrap.addView(robotMenuBtn, rmLp);

                robotView.setSpeechListener(new RobotCanvasView.SpeechListener() {
                    @Override public void onSpeech(String text) { robotSpeechTv.setText(text); }
                });
                created = robotWrap;
                break;
            case 6:
                appsPanel = new DashboardViews.AppsPanel(ui);
                created = appsPanel.root;
                break;
            case 7:
                focusPanel = new DashboardViews.FocusPanel(ui);
                created = focusPanel.root;
                break;
            case 8:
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
        boolean tabChanged = !tab.equals(currentTab) && outView != null && outView.getVisibility() == View.VISIBLE;
        currentTab = tab;
        final String targetTab = tab;
        sync.getPrefs().edit().putString("active_tab", tab).apply();
        sync.setScreenAndPerf(tab, null);

        View inView;
        try {
            inView = ensureTabView(idx);
        } catch (Throwable t) {
            recordCrashSync("ui-tab:" + tab, t);
            Toast.makeText(this, "Recovered tab (" + tab + ") -> Clock", Toast.LENGTH_SHORT).show();
            idx = 1;
            tab = "clock";
            currentTab = "clock";
            sync.getPrefs().edit().putString("active_tab", "clock").apply();
            inView = ensureTabView(1);
        }
        boolean animateSlide = !quietStart && tabChanged && outView != inView && !"eco".equals(sync.getPerfMode());
        float stageW = stageFrame.getWidth() > 0 ? stageFrame.getWidth() : 1024f;
        int dir = slideDir != 0 ? slideDir : (idx >= prevIdx ? 1 : -1);

        for (int i = 0; i < tabViews.length; i++) {
            View v = tabViews[i];
            if (v == null) continue;
            v.animate().cancel();
            if (i == idx) {
                v.setVisibility(View.VISIBLE);
                if (animateSlide) {
                    v.setTranslationX(dir * stageW * 0.24f);
                    v.setAlpha(0.15f);
                    v.bringToFront();
                    v.animate()
                        .translationX(0f)
                        .alpha(1f)
                        .setDuration(230L)
                        .setInterpolator(new DecelerateInterpolator())
                        .setListener(null)
                        .start();
                } else {
                    v.setTranslationX(0f);
                    v.setAlpha(1f);
                }
            } else if (animateSlide && v == outView) {
                final View closing = v;
                final String closingTab = TAB_IDS[i];
                closing.setVisibility(View.VISIBLE);
                closing.setTranslationX(0f);
                closing.setAlpha(1f);
                closing.animate()
                    .translationX(-dir * stageW * 0.18f)
                    .alpha(0f)
                    .setDuration(210L)
                    .setInterpolator(new DecelerateInterpolator())
                    .setListener(new AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(Animator animation) {
                            closing.setTranslationX(0f);
                            closing.setAlpha(1f);
                            if (!closingTab.equals(currentTab)) closing.setVisibility(View.GONE);
                        }
                    })
                    .start();
            } else {
                v.setTranslationX(0f);
                v.setAlpha(1f);
                v.setVisibility(View.GONE);
            }
        }

        if (homePanel != null) homePanel.setActive("home".equals(tab));
        if (clockView != null) clockView.setActive("clock".equals(tab));
        if (robotView != null) robotView.setActive("robot".equals(tab));
        if (musicPanel != null) musicPanel.setActive("music".equals(tab));
        if (horoscopePanel != null) horoscopePanel.setActive("horoscope".equals(tab));
        if (appsPanel != null) appsPanel.setActive("apps".equals(tab));
        if (focusPanel != null) focusPanel.setActive("focus".equals(tab));
        if (photosPanel != null && !"photos".equals(tab)) photosPanel.stopSlideshow();

        if ("home".equals(tab) && homePanel != null) homePanel.refresh();
        else if ("photos".equals(tab) && photosPanel != null) photosPanel.refreshList();
        else if ("horoscope".equals(tab) && horoscopePanel != null) horoscopePanel.refresh();
        else if ("apps".equals(tab) && appsPanel != null) appsPanel.refresh();
        else if ("notes".equals(tab) && notesPanel != null) notesPanel.refresh();
        else if ("settings".equals(tab) && settingsPanel != null) settingsPanel.refresh();

        for (int i = 0; i < navBtns.size(); i++) {
            boolean sel = TAB_IDS[i].equals(tab);
            navBtns.get(i).setBackground(DashboardViews.roundRect(
                sel ? Color.parseColor("#E9EDF2") : Color.TRANSPARENT,
                Color.TRANSPARENT, ui.dp(999), 0
            ));
            navBtns.get(i).setTextColor(Color.parseColor(sel ? "#181C24" : "#B8BEC8"));
        }

        if (quietStart && ("clock".equals(tab) || "photos".equals(tab) || "music".equals(tab) || "home".equals(tab))) {
            hideAmbientControls();
        } else {
            showAmbientControls();
        }
    }

    private void loadClockWallpaper(String url) {
        sync.loadBitmapAsync(url, 1024, 600, false, new SyncEngine.DataCallback<Bitmap>() {
            @Override public void onResult(Bitmap bmp) {
                if (bmp != null) {
                    pendingClockBmp = bmp;
                    if (clockView != null) clockView.setWallpaperBitmap(bmp);
                }
            }
        });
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
    }

    @Override
    public void onStateUpdated(String what) {
        if ("home".equals(currentTab) && homePanel != null) homePanel.refresh();
        else if ("music".equals(currentTab) && musicPanel != null && ("media".equals(what) || "all".equals(what))) musicPanel.refresh();
        else if ("horoscope".equals(currentTab) && horoscopePanel != null && ("horoscope".equals(what) || "all".equals(what))) horoscopePanel.refresh();
        else if ("focus".equals(currentTab) && focusPanel != null && ("focus".equals(what) || "all".equals(what))) focusPanel.updateTimerDisplay();
        else if ("notes".equals(currentTab) && notesPanel != null && ("note".equals(what) || "all".equals(what))) notesPanel.refresh();
        else if ("settings".equals(currentTab) && settingsPanel != null) settingsPanel.refresh();
    }

    @Override
    public void onPairingResult(final boolean ok, final String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        if (ok && settingsPanel != null && "settings".equals(currentTab)) settingsPanel.refresh();
    }

    @Override
    public void onToast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onShowPairDialog() {
        if (isFinishing()) return;
        if (pairDialog != null && pairDialog.isShowing()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(8));

        final TextView scanTv = new TextView(this);
        scanTv.setText("Enter your Windows PC IP & 6-digit PhoneBox PIN, or scan LAN/Hotspot:");
        scanTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        box.addView(scanTv);

        final EditText ipEt = new EditText(this);
        ipEt.setHint("PC IP (e.g. 192.168.0.185)");
        ipEt.setText(sync.getServerIp());
        box.addView(ipEt);

        final EditText pinEt = new EditText(this);
        pinEt.setHint("6-digit Pairing PIN from PC");
        pinEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(pinEt);

        Button scanBtn = new Button(this);
        scanBtn.setText("Scan Wi-Fi / Hotspot PCs");
        scanBtn.setAllCaps(false);
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                scanTv.setText("Scanning Wi-Fi subnet & Hotspot...");
                sync.discoverHosts(new SyncEngine.DiscoverCallback() {
                    @Override public void onFound(List<SyncEngine.DiscoveredHost> hosts) {
                        if (hosts.isEmpty()) {
                            scanTv.setText("No PC auto-discovered. Enter PC IP manually (e.g. 192.168.0.185) or click Allow Wi-Fi on PC.");
                        } else {
                            SyncEngine.DiscoveredHost h = hosts.get(0);
                            ipEt.setText(h.ip);
                            scanTv.setText("Found PC: " + h.host + " (" + h.ip + "). Enter 6-digit PIN from PC.");
                        }
                    }
                });
            }
        });
        box.addView(scanBtn);

        scanTv.setText("Scanning Wi-Fi for your PhoneBox PC...");
        sync.discoverHosts(new SyncEngine.DiscoverCallback() {
            @Override public void onFound(List<SyncEngine.DiscoveredHost> hosts) {
                if (hosts.isEmpty()) {
                    if (ipEt.getText().toString().trim().length() == 0) {
                        scanTv.setText("Enter your Windows PC IP & 6-digit PIN (or check PC Firewall).");
                    } else {
                        scanTv.setText("Enter 6-digit Pairing PIN shown on " + ipEt.getText().toString().trim() + ":");
                    }
                } else {
                    SyncEngine.DiscoveredHost h = hosts.get(0);
                    if (ipEt.getText().toString().trim().length() == 0) ipEt.setText(h.ip);
                    scanTv.setText("Found PC (" + h.ip + "). Enter 6-digit PIN shown on your PC.");
                }
            }
        });

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle("Connect PhoneBox Companion")
            .setView(box)
            .setPositiveButton("Connect Wi-Fi", null)
            .setNeutralButton("Use USB ADB", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    String pin = pinEt.getText().toString().trim();
                    sync.setConnConfig("usb", "127.0.0.1", 8780, 8783);
                    if (pin.length() == 6) sync.pairWithCode("127.0.0.1", 8780, pin);
                    Toast.makeText(MainActivity.this, "USB mode armed. Run connect-usb.ps1 on PC!", Toast.LENGTH_LONG).show();
                }
            })
            .setNegativeButton("Offline Mode", null)
            .create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface di) {
                Button pos = dlg.getButton(DialogInterface.BUTTON_POSITIVE);
                if (pos != null) {
                    pos.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            String ip = SyncEngine.sanitizeHost(ipEt.getText().toString());
                            String pin = pinEt.getText().toString().trim();
                            if (ip.length() == 0) {
                                scanTv.setText("Enter your Windows PC IP address first.");
                                Toast.makeText(MainActivity.this, "Enter PC IP address first", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            if (pin.length() != 6) {
                                scanTv.setText("Enter the 6-digit Pairing PIN shown on PhoneBox on your PC.");
                                Toast.makeText(MainActivity.this, "Enter 6-digit PIN from PC", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            ipEt.setText(ip);
                            sync.setConnConfig("wifi", ip, 8780, 8781);
                            sync.pairWithCode(ip, 8780, pin);
                            dlg.dismiss();
                        }
                    });
                }
            }
        });
        pairDialog = dlg;
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface dialog) {
                if (pairDialog == dlg) pairDialog = null;
            }
        });
        try {
            dlg.show();
        } catch (Throwable ignored) {
            pairDialog = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyLowProfile();
        uiHandler.removeCallbacks(ambientClockMinuteTick);
        uiHandler.post(ambientClockMinuteTick);
        switchTab(currentTab, true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(ambientClockMinuteTick);
        if (homePanel != null) homePanel.setActive(false);
        if (clockView != null) clockView.setActive(false);
        if (robotView != null) robotView.setActive(false);
        if (musicPanel != null) musicPanel.setActive(false);
        if (horoscopePanel != null) horoscopePanel.setActive(false);
        if (appsPanel != null) appsPanel.setActive(false);
        if (focusPanel != null) focusPanel.setActive(false);
        if (photosPanel != null) photosPanel.stopSlideshow();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        uiHandler.removeCallbacks(autoHideDock);
        uiHandler.removeCallbacks(ambientClockMinuteTick);
        if (pairDialog != null && pairDialog.isShowing()) {
            try { pairDialog.dismiss(); } catch (Throwable ignored) {}
        }
        if (crashDialog != null && crashDialog.isShowing()) {
            try { crashDialog.dismiss(); } catch (Throwable ignored) {}
        }
        sync.removeListener(this);
        sync.stop();
    }
}
