package com.phonebox.lite;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Full-screen Nocturne Glass Pairing & First-Run flow (API 17+).
 * Landscape: 42% discovery/LAN info column + 58% manual IP/PIN form column.
 * Portrait: Vertical scroll with form first, discovery & USB ADB guide below.
 * Supports 9 explicit states, preserves entered IP on error/rotation, and 48dp targets.
 */
public final class PairingOverlayView extends FrameLayout {

    public interface Callback {
        void onDismissOffline();
        void onStartDiscovery();
        void onPairWifi(String ip, int httpPort, int streamPort, String pin);
        void onPairUsb(String pin);
    }

    public static final String STATE_SEARCHING = "searching";
    public static final String STATE_FOUND = "found";
    public static final String STATE_NO_HOST = "no_host";
    public static final String STATE_WRONG_PIN = "wrong_or_expired_pin";
    public static final String STATE_RATE_LIMITED = "rate_limited";
    public static final String STATE_FIREWALL = "firewall_hint";
    public static final String STATE_CONNECTED = "connected";
    public static final String STATE_RECONNECTING = "reconnecting";
    public static final String STATE_OFFLINE_ONLY = "offline_only";

    private final SyncEngine sync;
    private final Callback callback;

    private String currentState = STATE_SEARCHING;
    private String stateDetail = "Scanning private LAN for your Windows companion...";
    private String draftIp = "";
    private String draftPin = "";
    private List<SyncEngine.DiscoveredHost> lastHosts;
    private boolean usbHelpExpanded = false;

    private EditText ipEt;
    private EditText pinEt;
    private TextView step1Tv, step2Tv, step3Tv;
    private TextView statusBannerTv, statusHintTv;
    private UiTokens.StatusBadge stateBadge;
    private LinearLayout hostsContainer;
    private LinearLayout usbHelpBox;
    private Button offlineBtn;

    public PairingOverlayView(Context ctx, SyncEngine sync, Callback callback) {
        super(ctx);
        this.sync = sync;
        this.callback = callback;
        this.draftIp = sync.getServerIp();
        setBackgroundColor(Color.parseColor("#F507090E"));
        setClickable(true);
        setFocusable(true);
        rebuildContent();
    }

    public void setLastHosts(List<SyncEngine.DiscoveredHost> hosts) {
        this.lastHosts = hosts;
        if (hosts != null && !hosts.isEmpty()) {
            if (ipEt != null && ipEt.getText().toString().trim().length() == 0) {
                ipEt.setText(hosts.get(0).ip);
            }
            if (STATE_SEARCHING.equals(currentState) || STATE_NO_HOST.equals(currentState)) {
                setPairingState(STATE_FOUND, "Found " + hosts.size() + " Windows companion(s). Tap to select or confirm IP.");
            }
        } else if (STATE_SEARCHING.equals(currentState)) {
            setPairingState(STATE_NO_HOST, "No PC auto-discovered on broadcast. Enter PC IP manually or check Windows Firewall.");
        }
        renderDiscoveredHosts();
    }

    public void setPairingState(String state, String detail) {
        this.currentState = state != null ? state : STATE_SEARCHING;
        if (detail != null) this.stateDetail = SessionAuth.redactSecrets(detail);
        updateStateVisuals();
    }

    public void syncFromEngineError(boolean ok, String message) {
        if (ok) {
            setPairingState(STATE_CONNECTED, "Paired & ready: " + message);
            return;
        }
        String code = sync.getLastPairingErrorCode();
        if ("RATE_LIMITED".equals(code)) {
            setPairingState(STATE_RATE_LIMITED, message);
        } else if ("EXPIRED_PIN".equals(code) || "WRONG_PIN".equals(code)) {
            setPairingState(STATE_WRONG_PIN, message);
        } else if ("FIREWALL".equals(code)) {
            setPairingState(STATE_FIREWALL, message);
        } else if ("NO_HOST".equals(code)) {
            setPairingState(STATE_NO_HOST, message);
        } else if ("REVOKED".equals(code)) {
            setPairingState(STATE_WRONG_PIN, "Tablet key revoked or rotated on PC. Re-pair with a fresh PIN.");
        } else {
            setPairingState(STATE_FIREWALL, message);
        }
    }

    public void refreshLayoutForOrientation() {
        if (ipEt != null) draftIp = ipEt.getText().toString();
        if (pinEt != null) draftPin = pinEt.getText().toString();
        rebuildContent();
    }

    private void rebuildContent() {
        removeAllViews();
        Context ctx = getContext();
        int wDp = ctx.getResources().getConfiguration().screenWidthDp;
        int hDp = ctx.getResources().getConfiguration().screenHeightDp;
        boolean portrait = hDp > wDp;

        ScrollView sv = new ScrollView(ctx);
        sv.setFillViewport(true);
        LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.VERTICAL);
        int pad = UiTokens.dp(ctx, portrait ? 18 : 16);
        outer.setPadding(pad, pad, pad, UiTokens.dp(ctx, 20));

        // Top Header + Progress Rail
        outer.addView(buildHeader(ctx, portrait));

        if (portrait) {
            // Portrait: Form FIRST, then Discovery / USB Info
            LinearLayout formCol = buildFormCard(ctx);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.topMargin = UiTokens.dp(ctx, 12);
            outer.addView(formCol, flp);

            LinearLayout infoCol = buildDiscoveryCard(ctx);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.topMargin = UiTokens.dp(ctx, 12);
            outer.addView(infoCol, ilp);
        } else {
            // Landscape: 42% Discovery/Info column left + 58% Form column right
            LinearLayout split = new LinearLayout(ctx);
            split.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = UiTokens.dp(ctx, 12);

            LinearLayout infoCol = buildDiscoveryCard(ctx);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.42f);
            ilp.rightMargin = UiTokens.dp(ctx, 12);
            split.addView(infoCol, ilp);

            LinearLayout formCol = buildFormCard(ctx);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.58f);
            split.addView(formCol, flp);

            outer.addView(split, slp);
        }

        sv.addView(outer);
        addView(sv, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (ipEt != null) ipEt.setText(draftIp != null ? draftIp : "");
        if (pinEt != null) pinEt.setText(draftPin != null ? draftPin : "");
        renderDiscoveredHosts();
        updateStateVisuals();
    }

    private LinearLayout buildHeader(Context ctx, boolean portrait) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(UiTokens.dp(ctx, 16), UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 16), UiTokens.dp(ctx, 14));
        bar.setBackground(UiTokens.nocturneCard(ctx, 20));

        LinearLayout brand = new LinearLayout(ctx);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);

        TextView mark = new TextView(ctx);
        mark.setText("PB");
        mark.setTextColor(Color.WHITE);
        mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        mark.setTypeface(UiTokens.typefaceMedium());
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(UiTokens.surface(Color.parseColor("#B91C1C"), Color.parseColor("#991B1B"), UiTokens.HAIRLINE_16, UiTokens.dp(ctx, 12), UiTokens.dp(ctx, 1)));
        int mSize = UiTokens.dp(ctx, 40);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(mSize, mSize);
        mlp.rightMargin = UiTokens.dp(ctx, 12);
        brand.addView(mark, mlp);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(ctx);
        titleTv.setText("Connect to your Windows companion");
        titleTv.setTextColor(UiTokens.TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, portrait ? 18 : 20);
        titleTv.setTypeface(UiTokens.typefaceMedium());
        titleCol.addView(titleTv);

        TextView subTv = new TextView(ctx);
        subTv.setText("Private LAN / USB sync · No cloud account required");
        subTv.setTextColor(UiTokens.TEXT_SECONDARY);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        titleCol.addView(subTv);
        brand.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!portrait) {
            bar.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            bar.addView(brand, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // 3-step progress rail: Discover -> Verify -> Ready
        LinearLayout rail = new LinearLayout(ctx);
        rail.setOrientation(LinearLayout.HORIZONTAL);
        rail.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (portrait) rlp.topMargin = UiTokens.dp(ctx, 10);

        step1Tv = makeStepChip(ctx, "1 · Discover");
        step2Tv = makeStepChip(ctx, "2 · Verify");
        step3Tv = makeStepChip(ctx, "3 · Ready");
        rail.addView(step1Tv);
        rail.addView(makeArrowTv(ctx));
        rail.addView(step2Tv);
        rail.addView(makeArrowTv(ctx));
        rail.addView(step3Tv);
        bar.addView(rail, rlp);

        return bar;
    }

    private TextView makeStepChip(Context ctx, String txt) {
        TextView tv = new TextView(ctx);
        tv.setText(txt);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(UiTokens.typefaceMedium());
        tv.setPadding(UiTokens.dp(ctx, 10), UiTokens.dp(ctx, 5), UiTokens.dp(ctx, 10), UiTokens.dp(ctx, 5));
        return tv;
    }

    private TextView makeArrowTv(Context ctx) {
        TextView tv = new TextView(ctx);
        tv.setText(" \u2192 ");
        tv.setTextColor(UiTokens.TEXT_TERTIARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        return tv;
    }

    private LinearLayout buildDiscoveryCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiTokens.dp(ctx, 16), UiTokens.dp(ctx, 16), UiTokens.dp(ctx, 16), UiTokens.dp(ctx, 16));
        card.setBackground(UiTokens.nocturneCard(ctx, 22));

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView lbl = new TextView(ctx);
        lbl.setText("Discovered PCs");
        lbl.setTextColor(UiTokens.TEXT_PRIMARY);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        lbl.setTypeface(UiTokens.typefaceMedium());
        topRow.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button scanBtn = UiTokens.makeActionButton(ctx, "Scan Wi-Fi", UiTokens.GRAPHITE, UiTokens.CYAN, 14, "Scan Wi-Fi for companion PCs");
        scanBtn.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                setPairingState(STATE_SEARCHING, "Scanning Wi-Fi subnet and Mobile Hotspot for PhoneBox...");
                if (callback != null) callback.onStartDiscovery();
            }
        });
        topRow.addView(scanBtn);
        card.addView(topRow);

        hostsContainer = new LinearLayout(ctx);
        hostsContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = UiTokens.dp(ctx, 10);
        card.addView(hostsContainer, hlp);

        // USB ADB Help Box
        Button usbToggle = UiTokens.makeActionButton(ctx, "USB ADB Setup Guide", UiTokens.GRAPHITE, UiTokens.TEXT_SECONDARY, 12, "Toggle USB ADB connection instructions");
        LinearLayout.LayoutParams utLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        utLp.topMargin = UiTokens.dp(ctx, 12);
        usbToggle.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                usbHelpExpanded = !usbHelpExpanded;
                if (usbHelpBox != null) usbHelpBox.setVisibility(usbHelpExpanded ? VISIBLE : GONE);
            }
        });
        card.addView(usbToggle, utLp);

        usbHelpBox = new LinearLayout(ctx);
        usbHelpBox.setOrientation(LinearLayout.VERTICAL);
        usbHelpBox.setPadding(UiTokens.dp(ctx, 12), UiTokens.dp(ctx, 10), UiTokens.dp(ctx, 12), UiTokens.dp(ctx, 10));
        usbHelpBox.setBackground(UiTokens.surface(UiTokens.GRAPHITE, UiTokens.BASE_INK, UiTokens.HAIRLINE_10, UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 1)));
        usbHelpBox.setVisibility(usbHelpExpanded ? VISIBLE : GONE);
        TextView usbDesc = new TextView(ctx);
        usbDesc.setText("1. Enable USB Debugging on tablet & connect cable.\n2. Run connect-usb.ps1 on PC (forwards tcp:8783).\n3. Enter 6-digit PIN and tap Connect USB.");
        usbDesc.setTextColor(UiTokens.TEXT_SECONDARY);
        usbDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        usbHelpBox.addView(usbDesc);
        LinearLayout.LayoutParams uhLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uhLp.topMargin = UiTokens.dp(ctx, 8);
        card.addView(usbHelpBox, uhLp);

        TextView privacyTv = new TextView(ctx);
        privacyTv.setText("Security: Ports 8780–8783 stay strictly on your private LAN or USB link. Pairing keys are stored locally and excluded from cloud backups.");
        privacyTv.setTextColor(UiTokens.TEXT_SECONDARY);
        privacyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        privacyTv.setPadding(0, UiTokens.dp(ctx, 12), 0, 0);
        card.addView(privacyTv);

        return card;
    }

    private LinearLayout buildFormCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiTokens.dp(ctx, 18), UiTokens.dp(ctx, 16), UiTokens.dp(ctx, 18), UiTokens.dp(ctx, 16));
        card.setBackground(UiTokens.nocturneCard(ctx, 22));

        stateBadge = new UiTokens.StatusBadge(ctx);
        card.addView(stateBadge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusBannerTv = new TextView(ctx);
        statusBannerTv.setTextColor(UiTokens.TEXT_PRIMARY);
        statusBannerTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        statusBannerTv.setTypeface(UiTokens.typefaceMedium());
        statusBannerTv.setPadding(0, UiTokens.dp(ctx, 8), 0, UiTokens.dp(ctx, 2));
        card.addView(statusBannerTv);

        statusHintTv = new TextView(ctx);
        statusHintTv.setTextColor(UiTokens.TEXT_SECONDARY);
        statusHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusHintTv.setPadding(0, 0, 0, UiTokens.dp(ctx, 10));
        card.addView(statusHintTv);

        TextView ipLbl = new TextView(ctx);
        ipLbl.setText("PC IP Address (Wi-Fi / Hotspot)");
        ipLbl.setTextColor(UiTokens.TEXT_SECONDARY);
        ipLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        card.addView(ipLbl);

        ipEt = new EditText(ctx);
        ipEt.setHint("e.g. 192.168.0.185");
        ipEt.setHintTextColor(UiTokens.TEXT_TERTIARY);
        ipEt.setTextColor(UiTokens.TEXT_PRIMARY);
        ipEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        ipEt.setSingleLine(true);
        ipEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ipEt.setPadding(UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 12), UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 12));
        ipEt.setBackground(UiTokens.surface(UiTokens.GRAPHITE, UiTokens.BASE_INK, UiTokens.HAIRLINE_16, UiTokens.dp(ctx, 12), UiTokens.dp(ctx, 1)));
        ipEt.setContentDescription("Manual Windows PC IP address");
        UiTokens.enforceTouchTarget(ctx, ipEt, 48, 48);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iLp.topMargin = UiTokens.dp(ctx, 4);
        iLp.bottomMargin = UiTokens.dp(ctx, 10);
        card.addView(ipEt, iLp);

        TextView pinLbl = new TextView(ctx);
        pinLbl.setText("6-Digit Pairing PIN from PC");
        pinLbl.setTextColor(UiTokens.TEXT_SECONDARY);
        pinLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        card.addView(pinLbl);

        pinEt = new EditText(ctx);
        pinEt.setHint("123456");
        pinEt.setHintTextColor(UiTokens.TEXT_TERTIARY);
        pinEt.setTextColor(UiTokens.TEXT_PRIMARY);
        pinEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        pinEt.setTypeface(UiTokens.typefaceMedium());
        UiTokens.applyTabular(pinEt);
        pinEt.setSingleLine(true);
        pinEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinEt.setPadding(UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 12), UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 12));
        pinEt.setBackground(UiTokens.surface(UiTokens.GRAPHITE, UiTokens.BASE_INK, UiTokens.HAIRLINE_16, UiTokens.dp(ctx, 12), UiTokens.dp(ctx, 1)));
        pinEt.setContentDescription("Six digit pairing PIN shown on PC");
        UiTokens.enforceTouchTarget(ctx, pinEt, 48, 48);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = UiTokens.dp(ctx, 4);
        pLp.bottomMargin = UiTokens.dp(ctx, 14);
        card.addView(pinEt, pLp);

        // Action row
        LinearLayout actRow = new LinearLayout(ctx);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        Button connectBtn = UiTokens.makeActionButton(ctx, "Connect Wi-Fi", UiTokens.CYAN, UiTokens.BASE_INK, 14, "Pair and connect over Wi-Fi");
        connectBtn.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                submitWifiPair();
            }
        });
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cbLp.rightMargin = UiTokens.dp(ctx, 8);
        actRow.addView(connectBtn, cbLp);

        Button usbBtn = UiTokens.makeActionButton(ctx, "Use USB ADB", UiTokens.GRAPHITE, UiTokens.CYAN, 14, "Pair and connect via USB ADB");
        usbBtn.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                String pin = pinEt != null ? pinEt.getText().toString().trim() : "";
                draftPin = pin;
                if (pin.length() == 6) {
                    setPairingState(STATE_RECONNECTING, "Connecting on USB ADB port 8783...");
                } else {
                    setPairingState(STATE_FOUND, "USB ADB armed on port 8783. Run connect-usb.ps1 on PC.");
                }
                if (callback != null) callback.onPairUsb(pin);
            }
        });
        actRow.addView(usbBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(actRow);

        offlineBtn = UiTokens.makeActionButton(ctx, "Use offline features", UiTokens.BASE_INK, UiTokens.TEXT_SECONDARY, 14, "Dismiss pairing and use offline clocks, photos, pets, focus and notes");
        LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        obLp.topMargin = UiTokens.dp(ctx, 10);
        offlineBtn.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                setPairingState(STATE_OFFLINE_ONLY, "Offline features active. Connect anytime in Settings.");
                if (callback != null) callback.onDismissOffline();
            }
        });
        card.addView(offlineBtn, obLp);

        return card;
    }

    private void submitWifiPair() {
        String rawIp = ipEt != null ? ipEt.getText().toString() : "";
        String ip = SyncEngine.sanitizeHost(rawIp);
        String pin = pinEt != null ? pinEt.getText().toString().trim() : "";
        draftIp = ip.length() > 0 ? ip : rawIp; // Always preserve entered host!
        draftPin = pin;

        if (ip.length() == 0) {
            setPairingState(STATE_NO_HOST, "Enter your Windows PC's LAN IP address (for example 192.168.0.185).");
            UiTokens.announce(this, "Enter PC IP address first");
            return;
        }
        if (pin.length() != 6) {
            setPairingState(STATE_WRONG_PIN, "Enter the 6-digit Pairing PIN displayed on your Windows PC.");
            UiTokens.announce(this, "Enter 6-digit pairing PIN");
            return;
        }
        setPairingState(STATE_RECONNECTING, "Verifying PIN with " + ip + "...");
        if (callback != null) callback.onPairWifi(ip, 8780, 8781, pin);
    }

    private void renderDiscoveredHosts() {
        if (hostsContainer == null) return;
        hostsContainer.removeAllViews();
        Context ctx = getContext();
        if (lastHosts == null || lastHosts.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText(STATE_SEARCHING.equals(currentState)
                ? "Listening for UDP discovery packets on port 8781..."
                : "No PC found automatically. Check both devices share Wi-Fi or hotspot, or type the IP directly.");
            empty.setTextColor(UiTokens.TEXT_SECONDARY);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            empty.setPadding(UiTokens.dp(ctx, 4), UiTokens.dp(ctx, 4), UiTokens.dp(ctx, 4), UiTokens.dp(ctx, 4));
            hostsContainer.addView(empty);
            return;
        }
        for (final SyncEngine.DiscoveredHost h : lastHosts) {
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 10), UiTokens.dp(ctx, 14), UiTokens.dp(ctx, 10));
            item.setBackground(UiTokens.controlDrawable(ctx, UiTokens.GRAPHITE, Color.parseColor("#252D3D"), UiTokens.HAIRLINE_16, 14));
            UiTokens.enforceTouchTarget(ctx, item, 48, 48);
            UiTokens.makeFocusable(item);
            item.setContentDescription("Select Windows PC " + h.host + " at " + h.ip);

            TextView nameTv = new TextView(ctx);
            nameTv.setText(h.host);
            nameTv.setTextColor(UiTokens.TEXT_PRIMARY);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            nameTv.setTypeface(UiTokens.typefaceMedium());
            item.addView(nameTv);

            TextView ipSub = new TextView(ctx);
            ipSub.setText(h.ip + " · HTTP " + h.httpPort + " · Stream " + h.streamPort + " · Tap to fill");
            ipSub.setTextColor(UiTokens.CYAN);
            ipSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            item.addView(ipSub);

            item.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    draftIp = h.ip;
                    if (ipEt != null) ipEt.setText(h.ip);
                    setPairingState(STATE_FOUND, "Selected " + h.host + " (" + h.ip + "). Enter 6-digit PIN and Connect.");
                }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = UiTokens.dp(ctx, 8);
            hostsContainer.addView(item, lp);
        }
    }

    private void updateStateVisuals() {
        Context ctx = getContext();
        if (stateBadge == null || statusBannerTv == null) return;
        int s1Bg = UiTokens.GRAPHITE, s2Bg = UiTokens.GRAPHITE, s3Bg = UiTokens.GRAPHITE;
        int s1Fg = UiTokens.TEXT_SECONDARY, s2Fg = UiTokens.TEXT_SECONDARY, s3Fg = UiTokens.TEXT_SECONDARY;

        if (STATE_SEARCHING.equals(currentState)) {
            stateBadge.setSyncState("Searching", UiTokens.CYAN, "\u25CC");
            s1Bg = UiTokens.CYAN; s1Fg = UiTokens.BASE_INK;
            statusHintTv.setText("Keep PhoneBox running on your Windows PC.");
        } else if (STATE_FOUND.equals(currentState)) {
            stateBadge.setSyncState("Host Ready", UiTokens.MINT, "\u2713");
            s1Bg = UiTokens.MINT; s1Fg = UiTokens.BASE_INK;
            s2Bg = UiTokens.CYAN; s2Fg = UiTokens.BASE_INK;
            statusHintTv.setText("Enter the 6-digit PIN displayed in PhoneBox on Windows.");
        } else if (STATE_WRONG_PIN.equals(currentState)) {
            stateBadge.setSyncState("Wrong / Expired PIN", UiTokens.CORAL, "!");
            s1Bg = UiTokens.MINT; s1Fg = UiTokens.BASE_INK;
            s2Bg = Color.parseColor("#B91C1C"); s2Fg = Color.WHITE;
            statusHintTv.setText("Your entered IP address was kept. Check PIN on PC and retry.");
        } else if (STATE_RATE_LIMITED.equals(currentState)) {
            stateBadge.setSyncState("Rate Limited", UiTokens.GOLD, "!");
            s2Bg = UiTokens.GOLD; s2Fg = UiTokens.BASE_INK;
            statusHintTv.setText("Wait 60 seconds before submitting another PIN attempt.");
        } else if (STATE_FIREWALL.equals(currentState)) {
            stateBadge.setSyncState("Firewall / Reachability", UiTokens.GOLD, "!");
            s1Bg = UiTokens.GOLD; s1Fg = UiTokens.BASE_INK;
            statusHintTv.setText("Allow PhoneBox ports 8780/8781 on Windows Private Firewall, or try USB ADB.");
        } else if (STATE_RECONNECTING.equals(currentState)) {
            stateBadge.setSyncState("Verifying", UiTokens.CYAN, "\u25CC");
            s1Bg = UiTokens.MINT; s1Fg = UiTokens.BASE_INK;
            s2Bg = UiTokens.CYAN; s2Fg = UiTokens.BASE_INK;
            statusHintTv.setText("Negotiating authenticated device session...");
        } else if (STATE_CONNECTED.equals(currentState)) {
            stateBadge.setSyncState("Connected", UiTokens.MINT, "\u25CF");
            s1Bg = UiTokens.MINT; s1Fg = UiTokens.BASE_INK;
            s2Bg = UiTokens.MINT; s2Fg = UiTokens.BASE_INK;
            s3Bg = UiTokens.MINT; s3Fg = UiTokens.BASE_INK;
            statusHintTv.setText("Connected! Ambient telemetry and sync are active.");
        } else if (STATE_OFFLINE_ONLY.equals(currentState)) {
            stateBadge.setOffline("");
            statusHintTv.setText("Clocks, photos, pets, focus and notes remain fully usable offline.");
        } else {
            stateBadge.setSyncState("No Host Found", UiTokens.GOLD, "\u25CB");
            s1Bg = UiTokens.GOLD; s1Fg = UiTokens.BASE_INK;
            statusHintTv.setText("Type your Windows PC IP above or use USB ADB.");
        }

        statusBannerTv.setText(stateDetail);
        applyStepChipStyle(ctx, step1Tv, s1Bg, s1Fg);
        applyStepChipStyle(ctx, step2Tv, s2Bg, s2Fg);
        applyStepChipStyle(ctx, step3Tv, s3Bg, s3Fg);
    }

    private void applyStepChipStyle(Context ctx, TextView tv, int bg, int fg) {
        if (tv == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(UiTokens.dp(ctx, 999));
        gd.setStroke(UiTokens.dp(ctx, 1), UiTokens.HAIRLINE_14);
        tv.setBackground(gd);
        tv.setTextColor(fg);
    }
}
