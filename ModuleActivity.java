package com.nuopi.gwmhook;

import android.Manifest;
import android.net.Uri;
import java.net.*;
import java.io.IOException;
import org.json.JSONObject;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class ModuleActivity extends Activity {

    static final String TARGET = "com.gwm.fusion";
    static final String ACT_REQ = "com.nuopi.gwmhook.REQ_LOG";
    static final String ACT_RESP = "com.nuopi.gwmhook.RESP_LOG";
    static final String ACT_SETCFG = "com.nuopi.gwmhook.SET_CFG";
    static final String LOG = "/sdcard/Android/data/" + TARGET + "/files/t1_hook.log";

    // 与 Hook 里的常量保持一致
    private static final String REPO = "Nuopi/GWM-BLE-Boost";
    private TextView status;
    private Button check, releases;
    private String current;

    // 视图
    TextView tvState, tvTitle1, tvTitle2, tvDiag, logView;
    ScrollView logScroll;
    Button btnEnable, btnDefault, btnRetry, btnScan, btnSkip, btnTabPill, btnTabRail;
    SeekBar barScan, barRetry, barIdle, barAbort, barTab;
    TextView lblScan, lblRetry, lblIdle, lblAbort, lblTab;

    // 配置
    SharedPreferences sp;
    int scanMs = 5000, retryMs = 5000, idleMs = 5000, abortMs = 0;
    boolean hookOn = true, retryOn = true, skipOn = false, tabPillOn = false, tabRailOn = false;
    int tabPillPct = 62;

    String logText = "";
    volatile boolean gotResp = false;
    BroadcastReceiver rx;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("m", MODE_PRIVATE);
        scanMs = sp.getInt("scanMs", 5000);
        retryMs = sp.getInt("retryMs", 5000);
        idleMs = sp.getInt("idleMs", 5000);
        abortMs = sp.getInt("abortMs", 0);
        tabPillPct = sp.getInt("tabPillPct", 62);
        tabPillOn = sp.getBoolean("navPill132", false);
        tabRailOn = sp.getBoolean("navRail132", false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF070A0C);
        try {
            current = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            current = "1.3.2";
        }
        root.addView(topBar());

        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 左（窄屏时在上）：控制区，整块可滚
        ScrollView ctlScroll = new ScrollView(this);
        ctlScroll.setFillViewport(true);
        ctlScroll.setSaveEnabled(false);
        ctlScroll.setId(View.generateViewId());
        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.VERTICAL);
        ctlScroll.addView(ctl);

        // 状态卡
        LinearLayout st = card();
        tvState = text("● 正在连接模块…", 12f, 0xFFB0BEC5);
        tvState.setTypeface(Typeface.MONOSPACE);
        st.addView(tvState);
        tvTitle1 = text("", 13f, 0xFFFFD54F);
        tvTitle1.setTypeface(Typeface.MONOSPACE);
        tvTitle2 = text("", 11.5f, 0xFF90A4AE);
        tvTitle2.setTypeface(Typeface.MONOSPACE);
        st.addView(tvTitle1);
        st.addView(tvTitle2);
        ctl.addView(st);

        // 诊断
        LinearLayout dg = card();
        tvDiag = text("诊断: —", 12f, 0xFF80CBC4);
        dg.addView(tvDiag);
        ctl.addView(dg);

        ctl.addView(header("扫描 · 附近的 GWM 广播"));
        permissionState = text("", 12f, 0xFF80CBC4);
        permissionState.setPadding(dp(14), dp(4), dp(14), dp(6));
        permissionState.setOnClickListener(v -> openSettings());
        ctl.addView(permissionState);
        btnScan = btn("扫一次", 0xFF33691E, () -> {});
        btnScan.setOnClickListener(v -> scanOrAsk());
        ctl.addView(row(btnScan));
        ctl.addView(sliderRow("扫描时长", barScan = new SeekBar(this), 1, 30, scanMs / 1000, 0));
        lblScan = lastLabel;
        ctl.addView(sliderRow("重试间隔", barRetry = new SeekBar(this), 2, 30, retryMs / 1000, 1));
        lblRetry = lastLabel;
        ctl.addView(sliderRow("接管延迟", barIdle = new SeekBar(this), 2, 30, idleMs / 1000, 2));
        lblIdle = lastLabel;
        ctl.addView(sliderRow("连接超时", barAbort = new SeekBar(this), 0, 30, abortMs / 1000, 3));
        lblAbort = lastLabel;
        ctl.addView(header("宽屏胶囊 Tab"));
        ctl.addView(sliderRow("胶囊宽度", barTab = new SeekBar(this), 40, 90, tabPillPct, 4));
        lblTab = lastLabel;

        // 开关
        ctl.addView(header("开关"));
        btnEnable = btn("启用加速", 0xFF2E7D32, new Runnable() { public void run() { sendCfg(true, true); } });
        btnDefault = btn("恢复默认", 0xFF6D4C41, new Runnable() { public void run() { sendCfg(false, false); } });
        btnRetry = btn("前台重试: 开", 0xFF1565C0, new Runnable() { public void run() { sendCfg(hookOn, !retryOn); } });
        btnSkip = btn("蓝牙判死: 关", 0xFF4E342E, new Runnable() {
            public void run() {
                skipOn = !skipOn;
                try {
                    Intent i = new Intent(ACT_SETCFG);
                    i.setPackage(TARGET);
                    i.putExtra("enabled", hookOn);
                    i.putExtra("retry", retryOn);
                    i.putExtra("retryInterval", retryMs);
                    i.putExtra("idle", idleMs);
                    i.putExtra("abort", abortMs);
                    i.putExtra("skip", skipOn);
                    i.putExtra("tabPill", tabPillOn);
                    i.putExtra("tabRail", tabRailOn);
                    i.putExtra("tabPillPct", tabPillPct);
                    sendBroadcast(i);
                    toast(skipOn ? "蓝牙判死已开：连上即断 3 次 → 60 秒直接走网络" : "蓝牙判死已关");
                } catch (Throwable e) { toast("失败: " + e); }
                sleep(500);
                requestLog();
            }
        });
        ctl.addView(row(btnEnable, btnDefault));
        btnTabPill = btn("胶囊Tab: 关", 0xFF1A237E, new Runnable() {
            public void run() {
                tabPillOn = !tabPillOn;
                if (tabPillOn) tabRailOn = false;
                sp.edit().putBoolean("navPill132", tabPillOn).putBoolean("navRail132", tabRailOn).apply();
                runOnUiThread(ModuleActivity.this::showNav);
                pushCfg();
                toast(tabPillOn ? "宽屏胶囊 Tab 已开（重新进主界面生效）" : "已恢复原样");
            }
        });
        ctl.addView(row(btnRetry, btnSkip, btnTabPill));
        btnTabRail = btn("竖栏: 关", 0xFF004D40, new Runnable() {
            public void run() {
                tabRailOn = !tabRailOn;
                if (tabRailOn) tabPillOn = false;      // 两种模式互斥
                sp.edit().putBoolean("navRail132", tabRailOn)
                        .putBoolean("navPill132", tabPillOn).apply();
                runOnUiThread(ModuleActivity.this::showNav);
                pushCfg();
                toast(tabRailOn ? "竖向导航栏已开（展开在左 / 折叠在右），重启长城App生效" : "已恢复原样");
            }
        });
        ctl.addView(row(btnTabRail));
        ctl.addView(row(
                btn("刷新", 0xFF00838F, new Runnable() { public void run() { requestLog(); } }),
                btn("重启长城App", 0xFFB71C1C, new Runnable() { public void run() { restartTarget(); } }),
                btn("只看结果", 0xFF4527A0, new Runnable() { public void run() { showFiltered(); } })));
        ctl.addView(row(
                btn("导出", 0xFF4527A0, new Runnable() { public void run() { exportLog(); } }),
                btn("清空日志", 0xFF4527A0, new Runnable() { public void run() { clearLog(); } }),
                managerButton = btn("打开管理器", 0xFF37474F, () -> runOnUiThread(this::openManager))));

        ctl.addView(header("版本更新 · v" + current));
        status = text("打开模块时每 24 小时自动检查一次", 12f, 0xFF80CBC4);
        ctl.addView(status);
        check = btn("检查更新", 0xFF00695C, () -> {});
        check.setOnClickListener(v -> refresh());
        releases = btn("GitHub 发布页", 0xFF37474F, () -> {});
        releases.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/" + REPO + "/releases/latest")));
            } catch (android.content.ActivityNotFoundException e) {
                Toast.makeText(this, "未找到浏览器", Toast.LENGTH_SHORT).show();
            }
        });
        ctl.addView(row(check, releases));
        long age = System.currentTimeMillis() - getPreferences(0).getLong("checked", 0);
        String tag = getPreferences(0).getString("tag", "");
        if (!tag.isEmpty()) display(tag);
        else status.setText("尚无版本信息，请点击检查更新");
        if (age < 0 || age >= 86400000L) refresh();

        // 右（窄屏时在下）：日志
        LinearLayout logPanel = new LinearLayout(this);
        logPanel.setOrientation(LinearLayout.VERTICAL);
        logPanel.addView(header("日志"));
        logScroll = new ScrollView(this);
        logScroll.setSaveEnabled(false);
        logPanel.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        logView = new TextView(this);
        logView.setTextColor(0xFF85929B);
        logView.setTextSize(wide ? 10.5f : 9.5f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(dp(12), dp(4), dp(12), dp(24));
        logView.setMovementMethod(new ScrollingMovementMethod());
        logScroll.addView(logView);

        if (wide) {
            body.addView(ctlScroll, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 0.46f));
            View sep = new View(this);
            sep.setBackgroundColor(0xFF16202A);
            body.addView(sep, new LinearLayout.LayoutParams(dp(1),
                    ViewGroup.LayoutParams.MATCH_PARENT));
            body.addView(logPanel, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 0.54f));
        } else {
            body.addView(ctlScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.62f));
            View sep = new View(this);
            sep.setBackgroundColor(0xFF16202A);
            body.addView(sep, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
            body.addView(logPanel, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.38f));
        }

        setContentView(root);
        final ScrollView cs = ctlScroll;
        cs.post(new Runnable() {
            public void run() { cs.scrollTo(0, 0); }
        });
        updateLabels();
        showNav();

        rx = new BroadcastReceiver() {
            public void onReceive(Context c, Intent it) {
                gotResp = true;
                active = Framework.identify(it.getStringExtra("framework"));
                updateManager();
                final String body = it.getStringExtra("log");
                final boolean en = it.getBooleanExtra("hookEnabled", true);
                final boolean rt = it.getBooleanExtra("retryEnabled", true);
                final int ok = it.getIntExtra("ok", -1);
                final int fail = it.getIntExtra("fail", 0);
                final int drop = it.getIntExtra("drop", 0);
                final int forced = it.getIntExtra("forced", 0);
                final int attempts = it.getIntExtra("attempts", -1);
                final int retries = it.getIntExtra("retries", 0);
                final int resumed = it.getIntExtra("resumed", 0);
                final int scans = it.getIntExtra("scans", -1);
                final int scanResults = it.getIntExtra("scanResults", -1);
                final int scanCar = it.getIntExtra("scanCar", -1);
                final String filters = it.getStringExtra("filters");
                final int aborts = it.getIntExtra("aborts", 0);
                final boolean sk = it.getBooleanExtra("skipEnabled", false);
                final int skipLeft = it.getIntExtra("skipLeft", 0);
                final boolean tr = it.getBooleanExtra("tabRail", false);
                final boolean tp = it.getBooleanExtra("tabPill", false);
                final int tpPct = it.getIntExtra("tabPillPct", 62);
                runOnUiThread(new Runnable() {
                    public void run() {
                        render(body == null ? "" : body, ok, fail, drop, forced, attempts, retries,
                                resumed, en, rt, scans, scanResults, scanCar, filters, "广播桥");
                        skipOn = sk; tabPillOn = tp; tabPillPct = tpPct; tabRailOn = tr;
                        if (aborts > 0) tvTitle2.setText(tvTitle2.getText() + "   中止 " + aborts);
                        if (sk && skipLeft > 0) tvTitle2.setText(tvTitle2.getText() + "   跳过蓝牙 " + skipLeft + "s");
                        applyBtnState(hookOn, retryOn);
                    }
                });
            }
        };
    }

    @Override protected void onResume() {
        super.onResume();
        updateManager();
        showPermissions();
        try {
            if (Build.VERSION.SDK_INT >= 33)
                registerReceiver(rx, new IntentFilter(ACT_RESP), Context.RECEIVER_EXPORTED);
            else registerReceiver(rx, new IntentFilter(ACT_RESP));
        } catch (Throwable ignored) { }

        requestLog();
    }

    @Override protected void onPause() {
        try { unregisterReceiver(rx); } catch (Throwable ignored) { }
        super.onPause();
    }

    // ---------- 视图构造 ----------

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    View topBar() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(14), dp(16), dp(6));
        TextView t = new TextView(this);
        t.setText("GWM 蓝牙加速  v" + current);
        t.setTextColor(0xFF8FD6FF);
        t.setTextSize(18f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout title = new LinearLayout(this);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView shortcut = text("检查更新", 13f, 0xFF80CBC4);
        shortcut.setPadding(dp(10), dp(8), dp(10), dp(8));
        shortcut.setOnClickListener(v -> {
            if (check.isEnabled()) refresh();
            check.post(() -> check.requestRectangleOnScreen(new android.graphics.Rect(0,0,check.getWidth(),check.getHeight()),true));
        });
        title.addView(shortcut);
        l.addView(title);
        TextView s2 = new TextView(this);
        frameworkLine = s2;
        s2.setTextColor(0xFF546E7A);
        s2.setTextSize(10.5f);
        l.addView(s2);
        return l;
    }

    LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF11171C);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), 0xFF1E2A33);
        l.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(12), dp(6), dp(12), dp(6));
        l.setLayoutParams(lp);
        l.setPadding(dp(14), dp(10), dp(14), dp(10));
        return l;
    }

    TextView header(String t) {
        TextView v = new TextView(this);
        v.setText(t.toUpperCase());
        v.setTextColor(0xFF455A64);
        v.setTextSize(9.5f);
        v.setLetterSpacing(0.1f);
        v.setPadding(dp(16), dp(10), dp(16), dp(2));
        return v;
    }

    TextView text(String t, float size, int color) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    TextView lastLabel;
    ViewGroup.LayoutParams lastParams;

    View sliderRow(String name, SeekBar bar, int min, int max, int value, int id) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(14), 0, dp(14), 0);

        TextView lab = text("", 11.5f, 0xFF80CBC4);
        lab.setWidth(dp(150));
        lastLabel = lab;
        l.addView(lab);

        bar.setFocusable(false);
        bar.setFocusableInTouchMode(false);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        bar.setTag(new int[]{min, max, id});
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int[] r = (int[]) sb.getTag();
                int v = r[0] + p;
                switch (r[2]) {
                    case 0: scanMs = v * 1000; break;
                    case 1: retryMs = v * 1000; break;
                    case 2: idleMs = v * 1000; break;
                    case 3: abortMs = v * 1000; break;
                    case 4: tabPillPct = v; break;
                    default: break;
                }
                updateLabels();
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) {
                sp.edit().putInt("scanMs", scanMs).putInt("retryMs", retryMs)
                        .putInt("idleMs", idleMs).putInt("abortMs", abortMs)
                        .putInt("tabPillPct", tabPillPct).putBoolean("navPill132", tabPillOn).apply();
                sendCfg(hookOn, retryOn);
            }
        });
        l.addView(bar, new LinearLayout.LayoutParams(0, dp(38), 1f));
        return l;
    }

    void updateLabels() {
        if (lblScan != null) lblScan.setText("扫描时长  " + (scanMs / 1000) + " 秒");
        if (lblRetry != null) lblRetry.setText("重试间隔  " + (retryMs / 1000) + " 秒");
        if (lblIdle != null) lblIdle.setText("接管延迟  " + (idleMs / 1000) + " 秒");
        if (lblTab != null) lblTab.setText("胶囊宽度  " + tabPillPct + " %");
        if (lblAbort != null) lblAbort.setText(abortMs == 0 ? "连接超时  关闭" : "连接超时  " + (abortMs / 1000) + " 秒");
        if (btnScan != null) btnScan.setText("扫一次（" + (scanMs / 1000) + " 秒）");
    }

    LinearLayout row(View... vs) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(dp(8), 0, dp(8), 0);
        for (View v : vs) r.addView(v);
        return r;
    }

    Button btn(String t, int color, final Runnable r) {
        Button b = new Button(this);
        b.setText(t);
        b.setTextSize(11.5f);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(false);
        b.setFocusableInTouchMode(false);
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(8));
        b.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { new Thread(r).start(); }
        });
        return b;
    }

    // ---------- 自己扫车（不依赖长城 App） ----------

    private TextView permissionState;
    private static final int ASK_SCAN = 2001;
    private ScanCallback runningScan;
    private BluetoothLeScanner scanner;
    private final Runnable endScan = () -> finishScan(null);
    private int seen;
    private long started, first;

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private String[] requiredPermissions() {
        return Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private void showPermissions() {
        String[] permissions = requiredPermissions();
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < permissions.length; i++) {
            line.append(permissions.length == 1 ? "定位" : i == 0 ? "扫描" : "连接")
                    .append(granted(permissions[i]) ? "已允许  " : "未允许  ");
        }
        permissionState.setText(line.append("· 点此设置"));
    }

    private void openSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (RuntimeException e) { toast("请打开系统设置中的应用权限"); }
    }

    private void scanOrAsk() {
        if (runningScan != null) return;
        showPermissions();
        List<String> missing = new ArrayList<>();
        for (String permission : requiredPermissions())
            if (!granted(permission)) missing.add(permission);
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), ASK_SCAN);
            return;
        }
        startScan();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != ASK_SCAN || isFinishing() || isDestroyed()) return;
        showPermissions();
        for (String permission : requiredPermissions()) {
            if (!granted(permission)) {
                scanError(Build.VERSION.SDK_INT >= 31 ? "请允许附近的设备" : "请允许定位");
                return;
            }
        }
        if (grants.length > 0 && runningScan == null) startScan();
    }

    private void scanError(String reason) {
        showPermissions();
        String message = reason + "，点权限状态可打开设置";
        if (runningScan != null) finishScan(message);
        else {
            tvDiag.setText(message);
            toast(message);
        }
    }

    private void startScan() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) { toast("蓝牙未开启"); return; }
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { toast("蓝牙扫描暂不可用"); return; }
            seen = 0;
            started = android.os.SystemClock.elapsedRealtime();
            runningScan = new ScanCallback() {
                @Override public void onScanResult(int type, ScanResult result) {
                    if (runningScan != this || result == null) return;
                    try {
                        String name = result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
                        if (name == null && result.getDevice() != null) name = result.getDevice().getName();
                        if (name != null && name.startsWith("GWM") && seen++ == 0)
                            first = android.os.SystemClock.elapsedRealtime() - started;
                    } catch (SecurityException e) { scanError("系统拒绝读取设备名称"); }
                }
                @Override public void onScanFailed(int code) {
                    if (runningScan == this) finishScan("扫描失败，错误码 " + code);
                }
            };
            btnScan.setEnabled(false);
            tvDiag.setText("正在扫描 " + scanMs / 1000 + " 秒…");
            scanner.startScan(null, new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), runningScan);
            if (runningScan != null) btnScan.postDelayed(endScan, scanMs);
        } catch (SecurityException e) {
            scanError("系统拒绝蓝牙扫描，请核对扫描与连接权限");
        } catch (RuntimeException e) {
            if (runningScan != null) finishScan("无法启动扫描：" + e.getClass().getSimpleName());
            else toast("蓝牙暂不可用");
        }
    }

    private void finishScan(String error) {
        ScanCallback callback = runningScan;
        if (callback == null) return;
        runningScan = null;
        btnScan.removeCallbacks(endScan);
        try { scanner.stopScan(callback); } catch (RuntimeException ignored) { }
        scanner = null;
        btnScan.setEnabled(true);
        if (isFinishing() || isDestroyed()) return;
        String message = error != null ? error : seen == 0 ? "未发现 GWM 广播，请检查距离和权限"
                : "发现 GWM 广播 " + seen + " 次，首次 " + first + " ms";
        tvDiag.setText("诊断: " + message);
        toast(message);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        finishScan("扫描已停止");
    }

    // ---------- 配置下发 ----------

    void pushCfg() {
        try {
            Intent i = new Intent(ACT_SETCFG);
            i.setPackage(TARGET);
            i.putExtra("enabled", hookOn);
            i.putExtra("retry", retryOn);
            i.putExtra("retryInterval", retryMs);
            i.putExtra("idle", idleMs);
            i.putExtra("abort", abortMs);
            i.putExtra("skip", skipOn);
            i.putExtra("tabPill", tabPillOn);
            i.putExtra("tabPillPct", tabPillPct);
            i.putExtra("tabRail", tabRailOn);
            sendBroadcast(i);
        } catch (Throwable ignored) { }
        sleep(400);
        requestLog();
    }

    void sendCfg(boolean enabled, boolean retry) {
        try {
            Intent i = new Intent(ACT_SETCFG);
            i.setPackage(TARGET);
            i.putExtra("enabled", enabled);
            i.putExtra("retry", retry);
            i.putExtra("retryInterval", retryMs);
            i.putExtra("idle", idleMs);
            i.putExtra("abort", abortMs);
            i.putExtra("skip", skipOn);
            i.putExtra("tabPill", tabPillOn);
            i.putExtra("tabPillPct", tabPillPct);
            i.putExtra("tabRail", tabRailOn);
            sendBroadcast(i);
            toast(enabled ? "已启用加速" : "已恢复长城默认");
        } catch (Throwable e) { toast("发送失败: " + e); }
        btnEnable.postDelayed(() -> requestLog(), 500);
    }

    void requestLog() {
        gotResp = false;
        try {
            Intent i = new Intent(ACT_REQ);
            i.setPackage(TARGET);
            sendBroadcast(i);
        } catch (Throwable ignored) { }
        new Thread(new Runnable() {
            public void run() {
                sleep(2500);
                if (gotResp) return;
                final String txt = su("cat " + LOG + " 2>/dev/null");
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (txt == null || txt.trim().isEmpty()) noData();
                        else {
                            int[] c = count(txt);
                            render(txt, c[0], c[1], c[2], c[3], c[4], c[5], c[6],
                                    true, true, c[7], c[8], c[9], null, "文件（root）");
                        }
                    }
                });
            }
        }).start();
    }

    void render(String text, int ok, int fail, int drop, int forced, int attempts, int retries,
                int resumed, boolean en, boolean rt, int scans, int scanResults, int scanCar,
                String filters, String source) {
        logText = text;
        hookOn = en;
        retryOn = rt;

        tvState.setText("● 已接管 · " + source + "\n"
                + "加速 " + (en ? "开" : "关")
                + " · 前台重试 " + (rt ? "开" : "关")
                + " · 前台 " + (resumed > 0 ? "是" : "否"));

        if (ok >= 0) {
            tvTitle1.setText(String.format(Locale.US, "成功 %d   失败 %d   掉线 %d   强制直连 %d", ok, fail, drop, forced));
            tvTitle2.setText(String.format(Locale.US, "尝试 %d   重试 %d   扫描 %d 次 / 结果 %d / 车 %d",
                    attempts, retries, scans, scanResults, scanCar));
        } else {
            tvTitle1.setText("");
            tvTitle2.setText("");
        }

        String d = diagnose(ok, fail, attempts, scans, scanResults, scanCar, en);
        tvDiag.setText("诊断: " + (d == null ? "—" : d));

        applyBtnState(en, rt);
        logView.setText(text.isEmpty() ? "(日志为空)" : tail(text, 300));
    }

    void applyBtnState(boolean en, boolean rt) {
        btnEnable.setText(en ? "✓ 加速中" : "启用加速");
        setBg(btnEnable, en ? 0xFF1B5E20 : 0xFF2E7D32);
        btnDefault.setText(!en ? "✓ 已是默认" : "恢复默认");
        setBg(btnDefault, !en ? 0xFF3E2723 : 0xFF6D4C41);
        showNav();
        btnSkip.setText("蓝牙判死 " + (skipOn ? "开" : "关"));
        setBg(btnSkip, skipOn ? 0xFF5D4037 : 0xFF37474F);
        btnRetry.setText("前台重试 " + (rt ? "开" : "关"));
        setBg(btnRetry, rt ? 0xFF1565C0 : 0xFF37474F);
    }

    void showNav() {
        if (btnTabRail != null) {
            btnTabRail.setText("竖栏 " + (tabRailOn ? "开" : "关"));
            setBg(btnTabRail, tabRailOn ? 0xFF00695C : 0xFF37474F);
        }
        if (btnTabPill != null) {
            btnTabPill.setText("胶囊Tab " + (tabPillOn ? "开" : "关"));
            setBg(btnTabPill, tabPillOn ? 0xFF283593 : 0xFF37474F);
        }
    }

    void setBg(Button b, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(8));
        b.setBackground(g);
    }

    String diagnose(int ok, int fail, int attempts, int scans, int scanResults, int scanCar, boolean en) {
        if (ok < 0) return null;
        int total = ok + fail;
        if (total == 0) {
            if (scans == 0) return "还没触发扫描（打开长城 App 的「爱车」页）";
            if (scanCar == 0) return "App 在扫描但没扫到车 → 车端没有广播";
            return "还没发起连接";
        }
        if (fail >= 3 && fail > ok * 3) {
            return "失败 " + fail + " / 成功 " + ok + " → 绝大多数尝试都 30 秒超时（车端不响应）";
        }
        if (ok > 0 && fail == 0) return "全部成功" + (en ? "（加速生效中）" : "（长城默认策略）");
        if (ok > 0) return "成功 " + ok + " / 失败 " + fail + " → 链路可用但会掉";
        return "有连接尝试但都失败";
    }

    void noData() {
        tvState.setText("● 无响应");
        tvTitle1.setText("模块未注入或长城 App 未运行");
        tvTitle2.setText("请检查模块与作用域，再重启长城 App");
        tvDiag.setText("日志: " + LOG);
        logView.setText("");
    }

    String tail(String t, int n) {
        String[] l = t.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, l.length - n); i < l.length; i++) sb.append(l[i]).append('\n');
        return sb.toString();
    }

    void showFiltered() {
        final String t = logText;
        runOnUiThread(new Runnable() {
            public void run() {
                if (t == null || t.isEmpty()) { toast("还没有日志"); return; }
                StringBuilder sb = new StringBuilder();
                for (String l : t.split("\n")) {
                    if (l.contains("RESULT,") || l.contains("SUMMARY") || l.contains("开始扫描")
                            || l.contains("扫描到车") || l.contains("→ 强制 false")
                            || l.contains("放行 autoConnect"))
                        sb.append(l).append('\n');
                }
                logView.setText(sb.length() == 0 ? "(无匹配)" : sb.toString());
            }
        });
    }

    void exportLog() {
        final String t = logText == null ? "" : logText;
        if (t.isEmpty()) { toast("先刷新"); return; }
        String name = "t1_hook_" + new SimpleDateFormat("MMdd_HHmmss", Locale.US).format(new Date()) + ".txt";
        try {
            File f = new File(getExternalFilesDir(null), name);
            java.io.FileWriter fw = new java.io.FileWriter(f, false);
            fw.write(t);
            fw.close();
            su("cp '" + f.getAbsolutePath() + "' /sdcard/Download/ 2>/dev/null; chmod 666 /sdcard/Download/" + name);
            toast("已导出 /sdcard/Download/" + name);
        } catch (Throwable e) { toast("导出失败: " + e); }
    }

    void clearLog() {
        su("rm -f " + LOG);
        toast("已清空");
        requestLog();
    }

    void restartTarget() {
        su("am force-stop " + TARGET);
        toast("已停止长城 App，请重新打开");
    }

    private TextView frameworkLine;
    private Button managerButton;
    private Framework active;
    private final java.util.Map<Framework, Intent> managers = new java.util.LinkedHashMap<>();

    private void updateManager() {
        managers.clear();
        android.content.pm.PackageManager pm = getPackageManager();
        for (Framework candidate : Framework.values()) {
            try {
                Intent launch = pm.getLaunchIntentForPackage(candidate.pkg);
                if (launch == null) continue;
                String label = pm.getApplicationLabel(pm.getApplicationInfo(candidate.pkg, 0)).toString();
                Framework named = Framework.identify(label);
                Framework key = named == null ? candidate : named;
                if (!managers.containsKey(key)) managers.put(key, launch);
            } catch (android.content.pm.PackageManager.NameNotFoundException | SecurityException ignored) { }
        }
        Framework single = managers.size() == 1 ? managers.keySet().iterator().next() : null;
        String state = active != null ? "已加载 " + active.label
                : single != null ? "管理器 " + single.label
                : managers.size() > 1 ? "已安装两个管理器" : "等待框架连接";
        frameworkLine.setText("作用域 " + TARGET + "  ·  " + state);
        Framework target = active != null ? active : single;
        managerButton.setText(target != null ? "打开 " + target.label
                : managers.size() > 1 ? "选择管理器" : "打开管理器");
    }

    private void openManager() {
        updateManager();
        if (active != null) { launchManager(active); return; }
        if (managers.size() == 1) { launchManager(managers.keySet().iterator().next()); return; }
        if (managers.isEmpty()) { launchManager(null); return; }
        new android.app.AlertDialog.Builder(this).setTitle("选择管理器")
                .setItems(new String[]{"Vector", "LSPosed"}, (dialog, which) ->
                        launchManager(which == 0 ? Framework.VECTOR : Framework.LSPOSED)).show();
    }

    private void launchManager(Framework target) {
        Intent launch = managers.get(target);
        if (launch != null) {
            try { startActivity(launch); return; }
            catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(target == null ? "未找到独立管理器" : target.label + " 管理器")
                .setMessage("请通过框架通知或桌面快捷方式打开管理器。启用模块后，作用域只选长城汽车，再重启长城汽车并返回此页刷新。")
                .setPositiveButton("知道了", null).show();
    }

    void toast(final String s) {
        runOnUiThread(new Runnable() {
            public void run() { Toast.makeText(ModuleActivity.this, s, Toast.LENGTH_SHORT).show(); }
        });
    }

    static void sleep(long ms) { try { Thread.sleep(ms); } catch (Throwable ignored) { } }

    static int[] count(String t) {
        int ok = 0, fail = 0, drop = 0, forced = 0, attempts = 0, retries = 0, resumed = 0;
        int scans = 0, scanRes = 0, scanCar = 0;
        for (String l : t.split("\n")) {
            if (l.contains("→ 强制 false")) forced++;
            if (l.contains("次连接发起")) attempts++;
            if (l.contains("看门狗重连")) retries++;
            if (l.contains("退到后台")) resumed--;
            else if (l.contains("进入前台")) resumed++;
            if (l.contains("开始扫描 #")) scans++;
            if (l.contains("扫描到车")) scanCar++;
            java.util.regex.Matcher mr = java.util.regex.Pattern
                    .compile("累计结果\\s*(\\d+)").matcher(l);
            if (mr.find()) {
                try { scanRes = Math.max(scanRes, Integer.parseInt(mr.group(1))); } catch (Throwable ignored) { }
            }
            if (l.contains("RESULT,")) {
                String[] f = l.split(",");
                if (f.length >= 4) {
                    if ("CONNECTED".equals(f[3])) ok++;
                    else if ("CONNECT_FAILED".equals(f[3])) fail++;
                    else if ("DISCONNECTED".equals(f[3])) drop++;
                }
            }
        }
        return new int[]{ok, fail, drop, forced, attempts, retries, resumed, scans, scanRes, scanCar};
    }

    static String su(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            InputStream es = p.getErrorStream();
            while ((n = es.read(buf)) > 0) { }
            p.waitFor();
            return bo.toString("UTF-8");
        } catch (Throwable e) { return ""; }
    }
    private void display(String tag) {
        boolean update = Versions.newer(tag, current);
        status.setText(update ? "发现新版本 " + tag : "当前已是最新版本（发布版 " + tag + "）");
        if (update) toast("发现新版 " + tag + "，请在版本更新中查看");
        releases.setText(update ? "前往 GitHub 下载新版" : "查看 GitHub 发布页");
    }

    private void refresh() {
        check.setEnabled(false);
        status.setText("正在检查更新…");
        getPreferences(0).edit().putLong("checked", System.currentTimeMillis()).apply();
        new Thread(() -> {
            String result = "";
            try {
                String tag = fetch();
                Versions.newer(tag, current);
                result = tag;
            } catch (Exception ignored) { }
            final String tag = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                check.setEnabled(true);
                if (tag.isEmpty()) {
                    status.setText("检查失败，请稍后重试或直接查看发布页");
                } else {
                    getPreferences(0).edit().putString("tag", tag).apply();
                    display(tag);
                }
            });
        }, "release-check").start();
    }

    private static String fetch() throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(
                "https://api.github.com/repos/" + REPO + "/releases/latest").openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", "GWM-BLE-Boost");
        try {
            if (conn.getResponseCode() != 200) throw new IOException();
            try (InputStream input = conn.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = input.read(buf)) != -1;) {
                    if (data.size() + n > 524288) throw new IOException();
                    data.write(buf, 0, n);
                }
                return new JSONObject(data.toString("UTF-8")).getString("tag_name");
            }
        } finally {
            conn.disconnect();
        }
    }
}
