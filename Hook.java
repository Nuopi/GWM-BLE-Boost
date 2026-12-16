package com.nuopi.gwmhook;

import android.app.Activity;
import android.app.Application;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.bluetooth.le.BluetoothLeScanner;
import java.util.List;
import android.os.SystemClock;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 长城汽车 App（com.gwm.fusion）蓝牙连接加速模块
 *
 * 只 hook 框架类，不碰 App 自己的（被梆梆保护的）代码：
 *   1. BluetoothDevice.connectGatt(...) —— 把 autoConnect 强制改成 false
 *        原因：实测 autoConnect=true 走 acceptlist 路径，失败要等满 30 秒；
 *              直连模式约 7 秒返回，且车一广播就能立刻抢连。
 *   2. Activity.onResume/onPause —— 判断 App 是否在前台
 *   3. 前台看门狗 —— App 在前台且超过 5 秒没发起连接，就用同一套 device+callback
 *      再发一次直连，实现"前台持续尝试"。
 *
 * 所有动作写日志到：/sdcard/Android/data/com.gwm.fusion/files/t1_hook.log
 * 可以用 /sdcard/Android/data/com.gwm.fusion/files/t1_hook.cfg 关闭重试：
 *      retry=0
 */
public class Hook implements IXposedHookLoadPackage {

    static final String TARGET = "com.gwm.fusion";
    static final int TRANSPORT_LE = 2;

    static volatile boolean dumpTab = false;
    static volatile boolean tabRail = false;     // 竖向导航栏（展开左 / 折叠右）
    static volatile boolean tabPill = false;       // 宽屏胶囊 Tab
    static volatile int tabPillPct = 62;           // 胶囊宽度占屏宽百分比
    static volatile boolean skipEnabled = false;   // 蓝牙判死：连上即断时短期直接跳过蓝牙
    static volatile long skipUntil = 0;
    static volatile int shortDrops = 0;
    static volatile boolean connected = false;   // 当前是否已连上
    static volatile int writes = 0, notifies = 0, reads = 0, mtuNow = -1;
    static volatile boolean hookEnabled = true;    // false = 完全放行，等于没装模块
    static volatile boolean retryEnabled = true;
    static volatile int resumed = 0;
    static volatile long lastConnectAt = 0L;
    static volatile long lastRetryAt = 0L;
    static volatile int attempts = 0;
    static volatile int scanStarts = 0, scanResults = 0, scanCarSeen = 0;
    static volatile String lastFilters = "-";
    static volatile int retries = 0;
    static volatile int abortMs = 0;              // >0 = 超时中止连接（0=不干预）
    static volatile int aborts = 0;
    static final java.util.List<long[]> dummyList = null;
    static final java.util.Map<Object, Long> pendingGatts =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Long>());
    static volatile int retryIntervalMs = 5000;   // 看门狗两次重试的最小间隔
    static volatile int idleMs = 5000;            // App 多久没动作后由看门狗接管
    static volatile int forced = 0;
    static volatile BluetoothDevice lastDevice = null;
    static volatile BluetoothGattCallback lastCallback = null;
    static volatile int lastTransport = TRANSPORT_LE;
    static volatile long startedAt = SystemClock.elapsedRealtime();

    // 连接结果统计
    static volatile int okCount = 0, failCount = 0, dropCount = 0;
    static volatile long attemptStartAt = 0L;
    static volatile long connectedAt = 0L;
    static volatile String curAddr = "?";
    static volatile long lastSummaryAt = 0L;
    static volatile boolean bridgeReady = false;
    static volatile Context appCtx = null;
    static final StringBuilder early = new StringBuilder();

    static final String ACT_REQ = "com.nuopi.gwmhook.REQ_LOG";
    static final String ACT_RESP = "com.nuopi.gwmhook.RESP_LOG";
    static final String ACT_SETCFG = "com.nuopi.gwmhook.SET_CFG";
    static final String MOD_PKG = "com.nuopi.gwmhook";

    private static final java.util.concurrent.atomic.AtomicBoolean installed = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean watchdogStarted = new java.util.concurrent.atomic.AtomicBoolean();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || !TARGET.equals(lpparam.packageName)
                || !TARGET.equals(lpparam.processName) || !installed.compareAndSet(false, true)) return;

        log("==== 模块注入 process=" + lpparam.processName + " ====");
        hookConnectGatt(lpparam.classLoader);
        hookScan(lpparam.classLoader);
        hookTabBar(lpparam.classLoader);
        hookActivity(lpparam.classLoader);
        log("注入完成：connectGatt 已接管，前台重试=" + retryEnabled);
    }

    // ---------- 1. connectGatt：强制直连 ----------

    void hookConnectGatt(ClassLoader cl) {
        hookOne(cl, new Class<?>[]{Context.class, boolean.class, BluetoothGattCallback.class});
        hookOne(cl, new Class<?>[]{Context.class, boolean.class, BluetoothGattCallback.class, int.class});
        hookOne(cl, new Class<?>[]{Context.class, boolean.class, BluetoothGattCallback.class, int.class, int.class});
    }

    void hookOne(ClassLoader cl, final Class<?>[] sig) {
        Object[] params = new Object[sig.length + 1];
        for (int i = 0; i < sig.length; i++) params[i] = sig[i];
        params[sig.length] = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    BluetoothDevice dev = (BluetoothDevice) param.thisObject;
                    if (skipEnabled && SystemClock.elapsedRealtime() < skipUntil) {
                        log("跳过蓝牙（近期连上即断，直接让 App 走网络）：" + dev.getAddress());
                        param.setResult(null);
                        return;
                    }
                    boolean auto = Boolean.TRUE.equals(param.args[1]);
                    if (!hookEnabled) {
                        log("connectGatt(" + dev.getAddress() + ")  已恢复默认，放行 autoConnect=" + auto);
                    } else if (auto) {
                        param.args[1] = Boolean.FALSE;
                        forced++;
                        log("connectGatt(" + dev.getAddress() + ")  autoConnect=true → 强制 false"
                                + "   （累计强制 " + forced + " 次）");
                    } else {
                        log("connectGatt(" + dev.getAddress() + ")  本来就是直连");
                    }
                    lastDevice = dev;
                    curAddr = dev.getAddress();
                    // 用代理包住 App 自己的回调：能记录结果，且不 hook App 的类
                    BluetoothGattCallback orig = (BluetoothGattCallback) param.args[2];
                    if (orig != null && !(orig instanceof CbProxy)) {
                        param.args[2] = new CbProxy(orig);
                    }
                    lastCallback = (BluetoothGattCallback) param.args[2];
                    if (param.args.length > 3 && param.args[3] instanceof Integer) {
                        lastTransport = ((Integer) param.args[3]).intValue();
                    }
                    lastConnectAt = SystemClock.elapsedRealtime();
                    attemptStartAt = lastConnectAt;
                    attempts++;
                    log("  第 " + attempts + " 次连接发起  传输=" + lastTransport
                            + "  前台=" + (resumed > 0));
                } catch (Throwable t) {
                    log("beforeHook 异常: " + t);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object g = param.getResult();
                    if (g == null) { log("  !! connectGatt 返回 null（GATT 不可用）"); return; }
                    if (abortMs > 0) {
                        pendingGatts.put(g, SystemClock.elapsedRealtime() + abortMs);
                    }
                } catch (Throwable ignored) { }
            }
        };
        try {
            XposedHelpers.findAndHookMethod("android.bluetooth.BluetoothDevice", cl, "connectGatt", params);
            log("已 hook connectGatt/" + sig.length + "参数");
        } catch (Throwable t) {
            log("hook connectGatt/" + sig.length + "参数 失败（可能该版本无此重载）");
        }
    }

    // ---------- 1.5 扫描侧：看 App 在找什么、有没有找到车 ----------

    static final String CAR_NAME_PREFIX = "GWM";


    static class ScanCbProxy extends ScanCallback {
        final ScanCallback o;
        ScanCbProxy(ScanCallback orig) { this.o = orig; }

        void note(ScanResult r) {
            // Diagnostics must never prevent delivery to the original callback.
            try { record(r); }
            catch (RuntimeException e) {
                if (scanResults <= 5) log("跳过扫描诊断 " + e.getClass().getSimpleName());
            }
        }

        void record(ScanResult r) {
            if (r == null) return;
            scanResults++;
            String addr = r.getDevice() == null ? "?" : r.getDevice().getAddress();
            String name = r.getDevice() == null ? null : r.getDevice().getName();
            boolean isCar = (name != null && name.startsWith(CAR_NAME_PREFIX));
            if (isCar) {
                scanCarSeen++;
                if (scanCarSeen <= 5)
                    log("★ 扫描到车: " + addr + "  name=" + name + "  rssi=" + r.getRssi()
                            + "   （第 " + scanCarSeen + " 次）");
            } else if (scanResults <= 5) {
                log("  扫描结果样例: " + addr + "  name=" + name + "  rssi=" + r.getRssi());
            }
        }

        @Override public void onScanResult(int type, ScanResult r) {
            note(r);
            if (o != null) o.onScanResult(type, r);
        }
        @Override public void onBatchScanResults(List<ScanResult> rs) {
            if (rs != null) for (ScanResult r : rs) note(r);
            if (o != null) o.onBatchScanResults(rs);
        }
        @Override public void onScanFailed(int e) {
            log("!! 扫描失败 code=" + e);
            if (o != null) o.onScanFailed(e);
        }
    }

    void hookScan(ClassLoader cl) {
        // startScan(List, ScanSettings, ScanCallback)
        try {
            XposedHelpers.findAndHookMethod("android.bluetooth.le.BluetoothLeScanner", cl, "startScan",
                    List.class, ScanSettings.class, ScanCallback.class,
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                scanStarts++;
                                List f = (List) p.args[0];
                                ScanSettings st = (ScanSettings) p.args[1];
                                StringBuilder sb = new StringBuilder();
                                if (f != null) {
                                    for (Object o : f) {
                                        ScanFilter sf = (ScanFilter) o;
                                        sb.append("[addr=").append(sf.getDeviceAddress())
                                          .append(" name=").append(sf.getDeviceName())
                                          .append(" uuid=").append(sf.getServiceUuid());
                                        if (sf.getManufacturerId() >= 0) sb.append(" mfr=0x")
                                                .append(Integer.toHexString(sf.getManufacturerId()));
                                        sb.append("] ");
                                    }
                                }
                                lastFilters = sb.length() == 0 ? "(无过滤)" : sb.toString();
                                String stx;
                                if (st == null) stx = "?";
                                else {
                                    stx = "mode=" + st.getScanMode() + " delay=" + st.getReportDelayMillis();
                                    try { stx += " legacy=" + st.getLegacy(); } catch (Throwable ignored) { }
                                }
                                log("开始扫描 #" + scanStarts + "  过滤: " + lastFilters + "  设置: " + stx);
                                ScanCallback cb = (ScanCallback) p.args[2];
                                if (cb != null && !(cb instanceof ScanCbProxy)) {
                                    p.args[2] = new ScanCbProxy(cb);
                                }
                            } catch (Throwable t) { log("扫描 hook 异常: " + t); }
                        }
                    });
        } catch (Throwable t) { log("hook startScan(3) 失败（可能不存在该重载）"); }

        try {
            XposedHelpers.findAndHookMethod("android.bluetooth.le.BluetoothLeScanner", cl, "stopScan",
                    ScanCallback.class,
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            log("停止扫描（累计结果 " + scanResults + "，其中车 " + scanCarSeen + "）");
                        }
                    });
        } catch (Throwable t) { }
    }

    // ---------- 1.6 宽屏胶囊 TabBar ----------

    static volatile java.lang.ref.WeakReference<View> tabRef =
            new java.lang.ref.WeakReference<View>(null);
    static volatile String tabCls = "?";

    void hookTabBar(ClassLoader cl) {
        // Material 的 BottomNavigationView 没重写 onLayout，精确 hook 会失败；
        // 改为在 Activity 挂在窗口后遍历视图树找到它，再按布局参数改造。
        log("胶囊 Tab：采用视图树查找方式（不 hook 热方法）");
    }

    /** 在 decorView 里找 tabbar */
    static View findTabBar(View v) {
        if (v == null) return null;
        String cn = v.getClass().getName();
        if (cn.contains("BottomNavigationView")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findTabBar(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    void dumpTabTree(Activity act) {
        try {
            View root = act.getWindow().getDecorView();
            View nav = findTabBar(root);
            log("==== TabBar 结构 dump 开始 ====");
            if (nav == null) { log("未找到 BottomNavigationView"); return; }
            log("nav=" + nav.getClass().getName()
                    + "  w=" + nav.getWidth() + " h=" + nav.getHeight()
                    + " left=" + nav.getLeft() + " top=" + nav.getTop()
                    + " ix=" + nav.getTranslationX() + " iy=" + nav.getTranslationY()
                    + " lp=" + lpDesc(nav.getLayoutParams()));
            for (int i = 0; i < ((ViewGroup) nav).getChildCount(); i++) {
                View c = ((ViewGroup) nav).getChildAt(i);
                log("  child[" + i + "]=" + c.getClass().getName()
                        + " w=" + c.getWidth() + " h=" + c.getHeight()
                        + " left=" + c.getLeft() + " lp=" + lpDesc(c.getLayoutParams()));
            }
            // 递归看 tabbar 内部每个 tab 项的结构
            if (nav instanceof ViewGroup) {
                log("---- tabbar 内部结构 ----");
                dumpTree(nav, 1, 5);
            }
            // 列出父容器的所有子 View（找出底部那条白底是谁）
            View pv = (View) nav.getParent();
            if (pv instanceof ViewGroup) {
                ViewGroup pg = (ViewGroup) pv;
                log("---- 父容器子 View（共 " + pg.getChildCount() + " 个）----");
                for (int i = 0; i < pg.getChildCount(); i++) {
                    View c = pg.getChildAt(i);
                    log("  sib[" + i + "] " + c.getClass().getSimpleName()
                            + " id=" + idName(c)
                            + " w=" + c.getWidth() + " h=" + c.getHeight()
                            + " top=" + c.getTop() + " bottom=" + c.getBottom()
                            + " bg=" + (c.getBackground() == null ? "null"
                                    : c.getBackground().getClass().getSimpleName())
                            + " alpha=" + c.getAlpha()
                            + (c == nav ? "   <== tabbar" : ""));
                }
            }
            log("---- 祖先链 ----");
            View p = (View) nav.getParent();
            int lv = 1;
            while (p != null && lv <= 6) {
                log("  ^" + lv + " " + p.getClass().getName()
                        + " w=" + p.getWidth() + " h=" + p.getHeight()
                        + " id=" + idName(p) + " lp=" + lpDesc(p.getLayoutParams()));
                if (!(p.getParent() instanceof View)) break;
                p = (View) p.getParent();
                lv++;
            }
            View decor = act.getWindow().getDecorView();
            log("decor w=" + decor.getWidth() + " h=" + decor.getHeight()
                    + "  density=" + act.getResources().getDisplayMetrics().density
                    + "  screenWidthDp=" + act.getResources().getConfiguration().screenWidthDp);
            log("==== dump 结束 ====");
        } catch (Throwable t) {
            log("dump 失败: " + t);
        }
    }

    static void dumpTree(View v, int depth, int maxDepth) {
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < depth; i++) pad.append("    ");
        String extra = "";
        if (v instanceof android.widget.TextView) {
            CharSequence cs = ((android.widget.TextView) v).getText();
            if (cs != null && cs.length() > 0) extra = " text=\"" + cs + "\"";
        }
        if (v instanceof android.widget.ImageView) {
            extra = " drawable=" + (((android.widget.ImageView) v).getDrawable() != null);
        }
        log(pad + v.getClass().getSimpleName()
                + " id=" + idName(v)
                + " w=" + v.getWidth() + " h=" + v.getHeight()
                + " l=" + v.getLeft() + " t=" + v.getTop()
                + " clickable=" + v.isClickable()
                + " sel=" + v.isSelected()
                + extra);
        if (v instanceof ViewGroup && depth < maxDepth) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount() && i < 12; i++) {
                dumpTree(g.getChildAt(i), depth + 1, maxDepth);
            }
        }
    }

    /** 液态玻璃：低透明基底 + 顶部镜面高光 + 双侧边缘高光 + 暗色外圈 */
    static android.graphics.drawable.Drawable glassBg(android.content.Context c, boolean strong) {
        int r = dp(26, c);

        // 基底：很淡的冷白，能透出内容
        GradientDrawable base = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                strong ? new int[]{0x59FFFFFF, 0x2EFFFFFF, 0x3DD6E4F0}
                       : new int[]{0x3DFFFFFF, 0x1FFFFFFF});
        base.setCornerRadius(r);

        // 顶部镜面高光（前 35% 亮，之后散掉）
        GradientDrawable spec = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x99FFFFFF, 0x33FFFFFF, 0x00FFFFFF});
        spec.setCornerRadius(r);

        // 底部微亮（折射感）
        GradientDrawable bottom = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0x40FFFFFF, 0x00FFFFFF});
        bottom.setCornerRadius(r);

        // 暗色外圈，把玻璃从背景里"切"出来
        GradientDrawable rim = new GradientDrawable();
        rim.setColor(0x00000000);
        rim.setCornerRadius(r);
        rim.setStroke(dp(1, c), 0x1F001018);

        LayerDrawable ld = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                base, spec, bottom, rim});
        ld.setLayerInset(1, dp(1, c), dp(1, c), dp(1, c), dp(1, c));
        ld.setLayerInset(2, dp(1, c), dp(1, c), dp(1, c), dp(1, c));
        return ld;
    }

    static android.widget.ImageView findIconView(View v) {
        if (v == null) return null;
        if (v.getId() != View.NO_ID) {
            try {
                if ("navigation_bar_item_icon_view"
                        .equals(v.getResources().getResourceEntryName(v.getId())))
                    return (android.widget.ImageView) v;
            } catch (Throwable ignored) { }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.ImageView r = findIconView(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 选中态图标会被 App 换成 ColorDrawable，这里补回正确图标 */
    static void keepIcons() {
        for (View it : railItems) {
            try {
                android.widget.ImageView iv = findIconView(it);
                if (iv == null) continue;
                android.graphics.drawable.Drawable cur = iv.getDrawable();
                boolean blank = cur == null
                        || cur instanceof android.graphics.drawable.ColorDrawable;
                if (blank) {
                    android.graphics.drawable.Drawable good = iconCache.get(it.getId());
                    if (good != null) iv.setImageDrawable(good);
                } else {
                    // 好的图标顺手存起来（同一 tab 的两种状态都在这里）
                    if (!iconCache.containsKey(it.getId())) iconCache.put(it.getId(), cur);
                }
            } catch (Throwable ignored) { }
        }
    }

    static String idName(View v) {
        try {
            if (v.getId() == View.NO_ID) return "-";
            return v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable t) { return "0x" + Integer.toHexString(v.getId()); }
    }

    static String lpDesc(ViewGroup.LayoutParams lp) {
        if (lp == null) return "null";
        return lp.getClass().getSimpleName() + "(w=" + lp.width + ",h=" + lp.height + ")";
    }

    void styleTabBar(final Activity act) {
        if (act == null) return;
        // 折叠/展开会重建 Activity：旧 rail 属于旧页面，必须丢弃重建
        if (railView != null && railView.getContext() != act) {
            railView = null;
            railMenuHost = null;
            railContainer = null;
            railContent = null;
            railItems.clear();
            pillOrigLp = null;
            pillForW = -1;
        }
        if (tabRail) { applyRail(act); return; }
        if (tabPill) { applyPillByTraversal(act); return; }
        restoreRail(act);
    }

    void applyPillByTraversal(final Activity act) {
        try {
            View root = act.getWindow().getDecorView();
            View v = findTabBar(root);
            if (v == null) return;
            if (!tabCls.equals(v.getClass().getName())) {
                tabCls = v.getClass().getName();
                log("找到 tabbar: " + tabCls);
            }
            tabRef = new java.lang.ref.WeakReference<View>(v);
            applyPill(v);
        } catch (Throwable t) {
            log("tabbar 改造异常: " + t);
        }
    }

    static int dpCache = -1;

    static int dp(float v, View anchor) {
        return (int) (v * anchor.getResources().getDisplayMetrics().density);
    }

    static int dp(float v, android.content.Context c) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    // ================= 竖向导航栏 =================
    static ViewGroup railView = null;
    static ViewGroup railMenuHost = null;       // 原 BottomNavigationMenuView
    static ViewGroup railContainer = null;      // 原 bnv_container
    static java.util.List<View> railItems = new java.util.ArrayList<View>();
    static final java.util.Map<Integer, android.graphics.drawable.Drawable> iconCache =
            new java.util.HashMap<Integer, android.graphics.drawable.Drawable>();
    static View railContent = null;
    static int railOrigLeft = -1, railOrigRight = -1;
    static volatile boolean railLeftSide = true;
    static volatile boolean railExpanded = true;
    static View railHandle = null;
    static android.graphics.Bitmap frostBmp = null;
    static long frostAt = 0;
    static volatile boolean frostBusy = false;
    static Runnable railCollapse = null;
    static int railWidthFull = 0, railWidthNarrow = 0;

    static View findByName(View v, String name) {
        if (v == null) return null;
        try {
            if (v.getId() != View.NO_ID
                    && name.equals(v.getResources().getResourceEntryName(v.getId()))) return v;
        } catch (Throwable ignored) { }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findByName(g.getChildAt(i), name);
                if (r != null) return r;
            }
        }
        return null;
    }

    void applyRail(final Activity act) {
        if (railView != null) {         // 已建好，只需校正左右侧
            int dpw = (int) (act.getWindow().getDecorView().getWidth()
                    / android.content.res.Resources.getSystem().getDisplayMetrics().density);
            boolean wantLeft = dpw >= 600;
            if (wantLeft != railLeftSide) { railLeftSide = wantLeft; repositionRail(act, wantLeft); }
            return;
        }
        View container = findTabBar(act.getWindow().getDecorView());
        if (container == null || !(container instanceof ViewGroup)) return;
        final View navView = findByName(container, "nav_view");
        if (!(navView instanceof ViewGroup)) return;
        ViewGroup bnv = (ViewGroup) navView;
        if (bnv.getChildCount() == 0) return;
        View menuV = bnv.getChildAt(0);
        if (!(menuV instanceof ViewGroup)) return;
        ViewGroup menu = (ViewGroup) menuV;
        if (menu.getChildCount() < 3) return;      // 还没 inflate 完

        // 先用 menu 里的 icon 播种缓存（即便当前选中项已被置空，其它 4 个是好的）
        try {
            Object menuObj = XposedHelpers.callMethod(bnv, "getMenu");
            for (int i = 0; i < menu.getChildCount(); i++) {
                View it = menu.getChildAt(i);
                Object mi = XposedHelpers.callMethod(menuObj, "findItem", it.getId());
                if (mi != null) {
                    android.graphics.drawable.Drawable d =
                            (android.graphics.drawable.Drawable)
                                    XposedHelpers.callMethod(mi, "getIcon");
                    if (d != null && !(d instanceof android.graphics.drawable.ColorDrawable))
                        iconCache.put(it.getId(), d);
                }
            }
            log("图标缓存播种 " + iconCache.size() + "/" + menu.getChildCount());
        } catch (Throwable t) { log("图标播种失败: " + t); }

        railContainer = (ViewGroup) container;
        railMenuHost = menu;
        railItems.clear();
        int itemH = 0;
        for (int i = 0; i < menu.getChildCount(); i++) {
            View it = menu.getChildAt(i);
            railItems.add(it);
            if (itemH == 0) itemH = it.getHeight();      // 原横条里每个 tab 的自然高度
        }
        if (itemH <= 0) itemH = dp(44, act);

        View parentV = (View) container.getParent();
        if (!(parentV instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) parentV;

        // 内容区（tabbar 的兄弟 View）
        railContent = null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            if (parent.getChildAt(i) != container) { railContent = parent.getChildAt(i); break; }
        }

        int dpw = (int) (act.getWindow().getDecorView().getWidth()
                / android.content.res.Resources.getSystem().getDisplayMetrics().density);
        // 展开态（>=600dp）一律用系统默认，不做改造
        if (dpw >= 600) { restoreRail(act); return; }
        railLeftSide = false;      // 折叠态固定在右侧

        int railW = dp(58, act);
        LinearLayout rail = new LinearLayout(act);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(0, dp(10, act), 0, dp(10, act));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xE0FFFFFF);            // 半透明白：让页面底色透出来，不再是死白
        g.setCornerRadius(dp(20, act));
        g.setStroke(dp(1, act), 0x0F000000);
        rail.setBackground(g);
        rail.setElevation(dp(3, act));

        // 迁移真实 item（点击/选中/红点全部原生保留）
        menu.removeAllViews();
        for (int i = 0; i < railItems.size(); i++) {
            View it = railItems.get(i);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, itemH);
            if (i > 0) ilp.topMargin = dp(2, act);
            it.setLayoutParams(ilp);
            rail.addView(it);
        }

        // 把 App 自己的「选中态图标层」(fl_xxx_select) 搬进对应 tab，
        // 选中时由 App 自己绘制，避免图标被置空后没人画。
        try {
            View lottieHost = findByName(container, "ll_lottie_container");
            if (lottieHost instanceof ViewGroup) {
                ViewGroup lh = (ViewGroup) lottieHost;
                int moved = 0;
                for (View it : railItems) {
                    String n = idName(it);                  // navigation_lovecar
                    if (n == null || !n.startsWith("navigation_")) continue;
                    String key = n.substring("navigation_".length());   // lovecar
                    View sel = findByName(lh, "fl_" + key + "_select");
                    if (sel == null) continue;
                    ViewGroup sp = (ViewGroup) sel.getParent();
                    if (sp != null) sp.removeView(sel);
                    sel.setLayoutParams(new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    ((ViewGroup) it).addView(sel);
                    moved++;
                }
                log("选中态图层已搬入竖栏: " + moved + "/" + railItems.size());
            }
        } catch (Throwable t) { log("搬移选中态图层失败: " + t); }

        container.setVisibility(View.GONE);        // 隐藏原横条（含 lottie 层）

        // 选中态图标变空白的根因：item 搬出原容器后 itemIconTint 解析成透明。
        // 显式给一份「选中深色 / 未选中灰」的 ColorStateList。
        try {
            android.content.res.ColorStateList csl = new android.content.res.ColorStateList(
                    new int[][]{ new int[]{android.R.attr.state_checked}, new int[]{} },
                    new int[]{ 0xFF11181D, 0xFF9AA5AD });
            XposedHelpers.callMethod(navView, "setItemIconTintList", csl);
            XposedHelpers.callMethod(navView, "setItemTextColor", csl);
            log("已设置 tab 图标/文字配色（选中深色，未选中灰）");
        } catch (Throwable t) {
            log("设置 tint 失败: " + t);
        }

        // 显式算高度：否则 BitmapDrawable 背景的固有尺寸会让 wrap_content 越撑越高
        int railTotalH = railItems.size() * itemH
                + Math.max(0, railItems.size() - 1) * dp(2, act) + dp(26, act);
        RelativeLayout.LayoutParams rlp = new RelativeLayout.LayoutParams(
                railW, railTotalH);
        rlp.addRule(RelativeLayout.ALIGN_PARENT_RIGHT, 1);
        rlp.addRule(RelativeLayout.CENTER_VERTICAL, 1);
        rlp.rightMargin = dp(8, act);
        // 拖动 + 松手吸边（不再自动隐藏）
        installDragSnap(rail, act);

        parent.addView(rail, rlp);
        railView = rail;
        applyLiquidGlass(rail);

        // 不动内容尺寸：App 的页面不会因宽度变化重排，压窄只会把卡片裁掉。
        // 竖栏改为悬浮在其上方（半透明，能透出底色）。
        log("竖向导航栏已建立：右侧 宽=" + railW + "px itemH=" + itemH
                + " tab数=" + railItems.size() + "（屏 " + dpw + "dp）");
        keepIcons();
        // 常驻展开，不做自动隐藏
        rail.postDelayed(new Runnable() {
            public void run() {
                keepIcons();
                log("rail 实测: w=" + railView.getWidth() + " h=" + railView.getHeight()
                        + " 子数=" + railView.getChildCount()
                        + " 朝向=" + ((LinearLayout) railView).getOrientation()
                        + " parentW=" + ((View) railView.getParent()).getWidth()
                        + " parentH=" + ((View) railView.getParent()).getHeight());
                for (int i = 0; i < railView.getChildCount(); i++) {
                    View c = railView.getChildAt(i);
                    log("   item[" + i + "] " + idName(c) + " w=" + c.getWidth()
                            + " h=" + c.getHeight() + " l=" + c.getLeft() + " t=" + c.getTop()
                            + " sel=" + c.isSelected() + " checked="
                            + (c instanceof android.widget.Checkable
                                ? ((android.widget.Checkable) c).isChecked() : "?"));
                    if (c instanceof ViewGroup) {
                        ViewGroup ig = (ViewGroup) c;
                        for (int j = 0; j < ig.getChildCount(); j++) {
                            View ch = ig.getChildAt(j);
                            String extra2 = "";
                            if (ch instanceof android.widget.ImageView) {
                                android.graphics.drawable.Drawable dd =
                                        ((android.widget.ImageView) ch).getDrawable();
                                extra2 = " drawable=" + (dd == null ? "null" : dd.getClass().getSimpleName())
                                        + " tint=" + ((android.widget.ImageView) ch).getImageTintList();
                            }
                            if (ch instanceof android.widget.TextView) {
                                extra2 = " text=" + ((android.widget.TextView) ch).getText();
                            }
                            log("      ch" + j + " " + ch.getClass().getSimpleName()
                                    + " id=" + idName(ch)
                                    + " vis=" + ch.getVisibility() + " alpha=" + ch.getAlpha()
                                    + " w=" + ch.getWidth() + " h=" + ch.getHeight()
                                    + extra2);
                            if (ch instanceof ViewGroup) {
                                ViewGroup g2 = (ViewGroup) ch;
                                for (int k = 0; k < g2.getChildCount(); k++) {
                                    View gv = g2.getChildAt(k);
                                    String e3 = "";
                                    if (gv instanceof android.widget.ImageView) {
                                        android.graphics.drawable.Drawable dd2 =
                                                ((android.widget.ImageView) gv).getDrawable();
                                        e3 = " drawable=" + (dd2 == null ? "null" : dd2.getClass().getSimpleName())
                                                + " tint=" + ((android.widget.ImageView) gv).getImageTintList()
                                                + " cf=" + (((android.widget.ImageView) gv).getColorFilter() != null);
                                    }
                                    if (gv instanceof android.widget.TextView) {
                                        e3 = " text=" + ((android.widget.TextView) gv).getText();
                                    }
                                    log("         g" + k + " " + gv.getClass().getSimpleName()
                                            + " id=" + idName(gv)
                                            + " vis=" + gv.getVisibility() + " alpha=" + gv.getAlpha()
                                            + " w=" + gv.getWidth() + " h=" + gv.getHeight() + e3);
                                }
                            }
                        }
                    }
                }
            }
        }, 600);
    }

    /** 液态玻璃：噪点 + 双向流光 + 边缘折射，纯 GPU 逐帧绘制 */
    static class LiquidGlass extends android.graphics.drawable.Drawable {
        final android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final android.graphics.RectF rr = new android.graphics.RectF();
        final android.graphics.RectF band = new android.graphics.RectF();
        final android.graphics.RectF band2 = new android.graphics.RectF();
        android.graphics.Path clip = new android.graphics.Path();
        android.graphics.Bitmap noise = null;
        android.graphics.Shader noiseShader = null;
        android.graphics.RectF lastBounds = new android.graphics.RectF();

        float radius, density, phase = 0f, breath = 0.5f;

        LiquidGlass(float radiusPx, float density) { this.radius = radiusPx; this.density = density; }

        void setPhase(float p) { phase = p; }
        void setBreath(float b) { breath = b; }

        void ensureNoise() {
            if (noise != null) return;
            final int n = 96;
            android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(
                    n, n, android.graphics.Bitmap.Config.ARGB_8888);
            int[] px = new int[n * n];
            java.util.Random rnd = new java.util.Random(20261125L);
            for (int i = 0; i < px.length; i++) {
                int v = rnd.nextInt(256);
                int a = 8 + rnd.nextInt(16);                 // 很淡的颗粒
                px[i] = (a << 24) | (v << 16) | (v << 8) | v;
            }
            bm.setPixels(px, 0, n, 0, 0, n, n);
            noise = bm;
            noiseShader = new android.graphics.BitmapShader(
                    bm, android.graphics.Shader.TileMode.REPEAT,
                    android.graphics.Shader.TileMode.REPEAT);
        }

        @Override public void draw(android.graphics.Canvas c) {
            ensureNoise();
            final android.graphics.Rect b = getBounds();
            float w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;

            final float d = density;
            final float sw = d * 0.9f;                    // 主边框宽
            final float rOuter = Math.min(radius, Math.min(w, h) / 2f);

            // 边框中心线：整体内缩半个描边，保证描边完全落在视图内
            rr.set(b);
            rr.inset(sw / 2f, sw / 2f);
            // 填充内沿：再内缩半个描边 → 背景不会超出边框
            band.set(rr);
            band.inset(sw / 2f, sw / 2f);
            final float rFill = Math.max(0f, rOuter - sw);
            final float rRim = Math.max(0f, rOuter - sw / 2f);

            if (!band.equals(lastBounds)) {
                clip.reset();
                clip.addRoundRect(band, rFill, rFill, android.graphics.Path.Direction.CW);
                lastBounds.set(band);
            }

            // ① 玻璃本体（呼吸）——只画到边框内沿
            pt.setShader(null);
            pt.setStyle(android.graphics.Paint.Style.FILL);
            pt.setColor(0x5CFFFFFF + ((int) (0x0E * breath) << 24));
            c.drawRoundRect(band, rFill, rFill, pt);

            c.save();
            c.clipPath(clip);

            // ② 双向流光（限制在填充区域内）
            float iw = band.width(), ih = band.height();
            float x1 = band.left - iw * 0.7f + phase * (iw * 2.4f);
            pt.setShader(new android.graphics.LinearGradient(
                    x1, band.top, x1 + iw * 0.7f, band.bottom,
                    new int[]{0x00FFFFFF, 0x66FFFFFF, 0x22FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.40f, 0.56f, 1f},
                    android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(band, pt);

            float p2 = (phase + 0.5f) % 1f;
            float x2 = band.right + iw * 0.7f - p2 * (iw * 2.4f);
            pt.setShader(new android.graphics.LinearGradient(
                    x2, band.bottom, x2 - iw * 0.6f, band.top,
                    new int[]{0x00FFFFFF, 0x3DFFFFFF, 0x14FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.42f, 0.58f, 1f},
                    android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(band, pt);

            // ③ 噪点
            pt.setShader(noiseShader);
            pt.setAlpha(0x2C);
            c.drawRect(band, pt);
            pt.setAlpha(255);

            // ④ 边缘折射（以填充区域为准）
            float bw = Math.max(d * 3.2f, ih * 0.06f);
            pt.setShader(new android.graphics.LinearGradient(
                    0, band.top, 0, band.top + bw,
                    new int[]{0x4DFFFFFF, 0x14FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            band2.set(band.left, band.top, band.right, band.top + bw);
            c.drawRect(band2, pt);

            pt.setShader(new android.graphics.LinearGradient(
                    0, band.bottom, 0, band.bottom - bw,
                    new int[]{0x33FFFFFF, 0x0DFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            band2.set(band.left, band.bottom - bw, band.right, band.bottom);
            c.drawRect(band2, pt);

            float bwv = Math.max(d * 2.4f, iw * 0.14f);
            pt.setShader(new android.graphics.LinearGradient(
                    band.left, 0, band.left + bwv, 0,
                    new int[]{0x40FFFFFF, 0x0DFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            band2.set(band.left, band.top, band.left + bwv, band.bottom);
            c.drawRect(band2, pt);

            pt.setShader(new android.graphics.LinearGradient(
                    band.right, 0, band.right - bwv, 0,
                    new int[]{0x40FFFFFF, 0x0DFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            band2.set(band.right - bwv, band.top, band.right, band.bottom);
            c.drawRect(band2, pt);

            c.restore();

            // ⑤ 顶部镜面 + 底部反光（贴着边框内沿）
            pt.setShader(null);
            pt.setColor(0x50FFFFFF);
            c.drawRoundRect(new android.graphics.RectF(
                    band.left + rFill * 0.45f, band.top + d * 0.6f,
                    band.right - rFill * 0.45f, band.top + d * 1.3f), d, d, pt);
            pt.setColor(0x1FFFFFFF);
            c.drawRoundRect(new android.graphics.RectF(
                    band.left + rFill * 0.55f, band.bottom - d * 1.4f,
                    band.right - rFill * 0.55f, band.bottom - d * 0.9f), d, d, pt);

            // ⑥ 边框：一条完整落在视图内的描边 + 一条内侧暗边
            pt.setStyle(android.graphics.Paint.Style.STROKE);
            pt.setStrokeWidth(sw);
            pt.setColor(0x8CFFFFFF);
            c.drawRoundRect(rr, rRim, rRim, pt);

            pt.setStrokeWidth(d);
            pt.setColor(0x2A00121C);
            android.graphics.RectF in = new android.graphics.RectF(rr);
            in.inset(sw, sw);
            c.drawRoundRect(in, Math.max(0f, rRim - sw), Math.max(0f, rRim - sw), pt);
            pt.setStyle(android.graphics.Paint.Style.FILL);
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static void applyLiquidGlass(final View rail) {
        float density = rail.getResources().getDisplayMetrics().density;
        final LiquidGlass glass = new LiquidGlass(dp(26, rail), density);
        rail.setBackground(glass);
        rail.setElevation(dp(8, rail));
        final boolean[] running = {true};
        rail.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) { running[0] = true; }
            public void onViewDetachedFromWindow(View v) { running[0] = false; }
        });
        final Runnable tick = new Runnable() {
            public void run() {
                if (!running[0] || !rail.isAttachedToWindow()) return;
                long t = SystemClock.uptimeMillis();
                glass.setPhase((t % 5200) / 5200f);                       // 5.2 秒一个循环
                glass.setBreath((float) (0.5 + 0.5 * Math.sin(t / 1400.0))); // 呼吸感
                glass.invalidateSelf();
                rail.postOnAnimation(this);                                // 跟着刷新率走
            }
        };
        rail.postOnAnimation(tick);
        log("液态玻璃已启用（逐帧流光，无截图）");
    }

    /**
     * 真磨砂：把竖栏背后那块画面截成小图 → 模糊 → 当作竖栏背景。
     * 视图级没有"背景模糊"API，只能这么做。
     */
    void refreshFrost(final ViewGroup rail, final View content) {
        if (rail == null || content == null) return;
        long now = SystemClock.elapsedRealtime();
        if (frostBusy || now - frostAt < 100) return;      // 限频 10fps
        final int rw = rail.getWidth(), rh = rail.getHeight();
        if (rw <= 0 || rh <= 0) return;
        frostBusy = true; frostAt = now;
        try {
            final int scale = 3;                          // 1/3 分辨率，够用且快
            int bw = Math.max(1, rw / scale), bh = Math.max(1, rh / scale);
            int[] rl = new int[2], cl = new int[2];
            rail.getLocationInWindow(rl);
            content.getLocationInWindow(cl);
            final int offX = rl[0] - cl[0], offY = rl[1] - cl[1];

            android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(
                    bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(small);
            cv.scale(1f / scale, 1f / scale);
            cv.translate(-offX, -offY);
            content.draw(cv);

            // 两遍盒式模糊
            int[] px = new int[bw * bh];
            small.getPixels(px, 0, bw, 0, 0, bw, bh);
            boxBlur(px, bw, bh, 3);
            boxBlur(px, bw, bh, 3);
            small.setPixels(px, 0, bw, 0, 0, bw, bh);

            // 放大回竖栏尺寸
            android.graphics.Bitmap big = android.graphics.Bitmap.createScaledBitmap(
                    small, rw, rh, true);
            small.recycle();
            if (frostBmp != null && !frostBmp.isRecycled()) frostBmp.recycle();
            frostBmp = big;

            // 玻璃 = 磨砂底 + 白色薄雾 + 顶部高光 + 暗色外圈
            android.graphics.drawable.BitmapDrawable bd =
                    new android.graphics.drawable.BitmapDrawable(rail.getResources(), big);
            GradientDrawable veil = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x59FFFFFF, 0x33FFFFFF, 0x40DCE8F2});
            int r = dp(26, rail.getContext());
            veil.setCornerRadius(r);
            GradientDrawable spec = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x88FFFFFF, 0x22FFFFFF, 0x00FFFFFF});
            spec.setCornerRadius(r);
            GradientDrawable rim = new GradientDrawable();
            rim.setColor(0x00000000);
            rim.setCornerRadius(r);
            rim.setStroke(dp(1, rail.getContext()), 0x24000A14);

            LayerDrawable ld = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                    bd, veil, spec, rim});
            ld.setLayerInset(1, dp(1, rail.getContext()), dp(1, rail.getContext()),
                    dp(1, rail.getContext()), dp(1, rail.getContext()));
            ld.setLayerInset(2, dp(1, rail.getContext()), dp(1, rail.getContext()),
                    dp(1, rail.getContext()), dp(1, rail.getContext()));
            ld.setLayerInset(3, 0, 0, 0, 0);
            rail.setBackground(ld);
        } catch (Throwable t) {
            log("磨砂失败: " + t);
        } finally {
            frostBusy = false;
        }
    }

    /** 快速盒式模糊 */
    static void boxBlur(int[] pix, int w, int h, int r) {
        int[] tmp = new int[Math.max(w, h)];
        for (int y = 0; y < h; y++) {
            int idx = y * w;
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                for (int k = -r; k <= r; k++) {
                    int xx = x + k;
                    if (xx < 0 || xx >= w) continue;
                    int c = pix[idx + xx];
                    a += (c >>> 24); rr += (c >> 16) & 0xFF; gg += (c >> 8) & 0xFF; bb += c & 0xFF; n++;
                }
                tmp[x] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
            System.arraycopy(tmp, 0, pix, idx, w);
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                for (int k = -r; k <= r; k++) {
                    int yy = y + k;
                    if (yy < 0 || yy >= h) continue;
                    int c = pix[yy * w + x];
                    a += (c >>> 24); rr += (c >> 16) & 0xFF; gg += (c >> 8) & 0xFF; bb += c & 0xFF; n++;
                }
                tmp[y] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
            for (int y = 0; y < h; y++) pix[y * w + x] = tmp[y];
        }
    }

    /** 拖动竖栏，松手吸附到最近的一侧 */
    void installDragSnap(final ViewGroup rail, final Activity act) {
        final int slop = dp(8, act);
        rail.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY, startTx, startTy;
            boolean dragging = false;
            public boolean onTouch(View v, android.view.MotionEvent e) {
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX(); downRawY = e.getRawY();
                        startTx = rail.getTranslationX(); startTy = rail.getTranslationY();
                        dragging = false;
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - downRawX, dy = e.getRawY() - downRawY;
                        if (!dragging && (Math.abs(dx) > slop || Math.abs(dy) > slop)) dragging = true;
                        if (dragging) {
                            rail.setTranslationX(startTx + dx);
                            rail.setTranslationY(startTy + dy);
                        }
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        if (dragging) { snapRail(rail, act); }
                        else { forwardTap(rail, e.getX(), e.getY()); }
                        dragging = false;
                        return true;
                }
                return false;
            }
        });
    }

    /** 松手后吸到最近的一边，并夹在屏幕内 */
    void snapRail(final View rail, final Activity act) {
        try {
            View parent = (View) rail.getParent();
            int pw = parent.getWidth(), ph = parent.getHeight();
            float cx = rail.getX() + rail.getTranslationX() + rail.getWidth() / 2f;
            boolean toLeft = cx < pw / 2f;

            // 竖直方向夹紧
            float ty = rail.getTranslationY();
            float top = rail.getTop() + ty;
            float maxTop = ph - rail.getHeight() - dp(8, act);
            if (top < dp(8, act)) ty += dp(8, act) - top;
            if (top > maxTop) ty -= top - maxTop;

            RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) rail.getLayoutParams();
            lp.removeRule(RelativeLayout.ALIGN_PARENT_RIGHT);
            lp.removeRule(RelativeLayout.ALIGN_PARENT_LEFT);
            lp.addRule(toLeft ? RelativeLayout.ALIGN_PARENT_LEFT
                    : RelativeLayout.ALIGN_PARENT_RIGHT, 1);
            lp.leftMargin = toLeft ? dp(8, act) : 0;
            lp.rightMargin = toLeft ? 0 : dp(8, act);
            rail.setLayoutParams(lp);
            rail.setTranslationX(0);
            rail.setTranslationY(ty);
            railLeftSide = toLeft;
            log("竖栏吸附到" + (toLeft ? "左" : "右") + "侧");

        } catch (Throwable t) { log("吸边失败: " + t); }
    }

    /** 拖动监听吞掉了事件，这里手动把点击转发给对应的 tab */
    void forwardTap(ViewGroup rail, float x, float y) {
        for (int i = 0; i < rail.getChildCount(); i++) {
            View c = rail.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (y >= c.getTop() && y <= c.getBottom()
                    && x >= c.getLeft() && x <= c.getRight()) {
                c.performClick();
                return;
            }
        }
    }

    void setRailExpanded(final View rail, final boolean exp) {
        railExpanded = exp;
        try {
            if (railCollapse != null) rail.removeCallbacks(railCollapse);
            for (View it : railItems) it.setVisibility(exp ? View.VISIBLE : View.GONE);
            if (railHandle != null) railHandle.setVisibility(exp ? View.GONE : View.VISIBLE);
            ViewGroup.LayoutParams lp = rail.getLayoutParams();
            lp.width = exp ? railWidthFull : railWidthNarrow;
            rail.setLayoutParams(lp);
            rail.setBackground(glassBg(rail.getContext(), exp));
            rail.setElevation(dp(exp ? 6 : 2, rail));
            rail.postDelayed(new Runnable() {
                public void run() {
                    log("rail " + (exp ? "展开" : "收起") + " 实测 w=" + rail.getWidth()
                            + " h=" + rail.getHeight());
                }
            }, 400);
            if (exp) {
                railCollapse = new Runnable() {
                    public void run() { setRailExpanded(rail, false); }
                };
                rail.postDelayed(railCollapse, 4000);
            }
        } catch (Throwable t) { log("展开/收起失败: " + t); }
    }

    void repositionRail(Activity act, boolean left) {
        try {
            ViewGroup parent = (ViewGroup) railView.getParent();
            int railW = railView.getWidth();
            RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) railView.getLayoutParams();
            rlp.removeRule(left ? RelativeLayout.ALIGN_PARENT_RIGHT : RelativeLayout.ALIGN_PARENT_LEFT);
            rlp.addRule(left ? RelativeLayout.ALIGN_PARENT_LEFT : RelativeLayout.ALIGN_PARENT_RIGHT, 1);
            rlp.leftMargin = left ? dp(8, act) : 0;
            rlp.rightMargin = left ? 0 : dp(8, act);
            railView.setLayoutParams(rlp);
            log("竖向导航栏换边：" + (left ? "左" : "右"));
        } catch (Throwable t) { log("换边失败: " + t); }
    }

    void restoreRail(Activity act) {
        if (railView == null) return;
        try {
            ViewGroup parent = (ViewGroup) railView.getParent();
            railView.removeAllViews();
            if (parent != null) parent.removeView(railView);
            if (railMenuHost != null) {
                for (View it : railItems) {
                    if (it.getParent() != null) ((ViewGroup) it.getParent()).removeView(it);
                    railMenuHost.addView(it);
                }
            }
            if (railContainer != null) railContainer.setVisibility(View.VISIBLE);
            if (railContent != null && railContent.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams clp = (RelativeLayout.LayoutParams) railContent.getLayoutParams();
                clp.leftMargin = Math.max(0, railOrigLeft);
                clp.rightMargin = Math.max(0, railOrigRight);
                railContent.setLayoutParams(clp);
            }
            log("竖向导航栏已还原");
        } catch (Throwable t) { log("还原失败: " + t); }
        railView = null;
        railItems.clear();
    }

    static int pillForW = -1;
    static ViewGroup.LayoutParams pillOrigLp = null;
    static int pillOrigBgColor = -1;

    /** 把 tabbar 变成宽屏悬浮胶囊：改它在 RelativeLayout 里的 LayoutParams + 圆角背景 */
    void applyPill(View nav) {
        if (!(nav instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) nav;
        View parent = (View) vg.getParent();
        if (parent == null) return;
        int pw = parent.getWidth();
        // 注意：App 可能被系统做「显示缩放」，它的 density 不是物理密度；
        // 判断宽窄必须用系统物理密度，否则 1672px 会被算成 375dp。
        float sysDensity = android.content.res.Resources.getSystem()
                .getDisplayMetrics().density;
        int dpw = (int) (pw / sysDensity);

        // 关闭或窄屏：恢复原样
        if (!tabPill || dpw < 460) {
            if (pillOrigLp != null) {
                try {
                    vg.setLayoutParams(pillOrigLp);
                    vg.setBackground(null);
                    vg.setElevation(0f);
                    vg.setClipToOutline(false);
                    log("胶囊 Tab 已还原（宽 " + dpw + "dp）");
                } catch (Throwable ignored) { }
                pillOrigLp = null;
                pillForW = -1;
            }
            return;
        }

        int target = Math.min((int) (pw * Math.min(100, Math.max(30, tabPillPct)) / 100.0), dp(620, vg));
        if (pillForW == target && vg.getWidth() == target) return;   // 已经处理过

        ViewGroup.LayoutParams lp = vg.getLayoutParams();
        if (lp == null) return;
        if (pillOrigLp == null) pillOrigLp = lp;

        if (lp instanceof android.widget.RelativeLayout.LayoutParams) {
            android.widget.RelativeLayout.LayoutParams rl =
                    new android.widget.RelativeLayout.LayoutParams(target, lp.height);
            rl.addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL, 1);
            rl.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM, 1);
            rl.bottomMargin = dp(24, vg);
            vg.setLayoutParams(rl);
        } else {
            lp.width = target;
            vg.setLayoutParams(lp);
        }

        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFFFFFFFF);
        g.setCornerRadius(dp(31, vg));     // ≈ 高的一半
        g.setStroke(dp(1, vg), 0x14000000);
        vg.setBackground(g);
        vg.setElevation(dp(8, vg));
        vg.setClipToOutline(true);

        pillForW = target;
        log("胶囊 Tab 已应用：宽 " + target + "px（" + dpw + "dp 屏，占 " + tabPillPct + "%）");
    }

    // ---------- 2. 前后台判定 ----------

    void hookActivity(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof Activity) {
                            appCtx = ((Activity) param.thisObject).getApplicationContext();
                        }
                    } catch (Throwable ignored) { }
                    if (watchdogStarted.compareAndSet(false, true)) {
                        try { startWatchdog(); }
                        catch (RuntimeException e) {
                            watchdogStarted.set(false);
                            log("启动重试线程失败 " + e);
                        }
                    }
                    resumed++;
                    log("App 进入前台（resumed=" + resumed + "）");
                    ensureBridge();
                    final Activity act = (Activity) param.thisObject;
                    act.getWindow().getDecorView().postDelayed(new Runnable() {
                        public void run() {
                            if (act.isFinishing() || act.isDestroyed()) return;
                            try {
                                if (dumpTab) dumpTabTree(act);
                                if (tabPill || tabRail) styleTabBar(act);
                            } catch (RuntimeException e) { log("导航栏初始化失败 " + e); }
                        }
                    }, 700);
                }
            });
        } catch (Throwable t) { log("hook onResume 失败"); }

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onPause", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (resumed > 0) resumed--;
                    log("App 退到后台（resumed=" + resumed + "）");
                }
            });
        } catch (Throwable t) { log("hook onPause 失败"); }
    }

    // ---------- 2.5 日志桥：把日志主动投递给模块 App（无需 root） ----------

    private static String frameworkName() {
        try {
            // Read the runtime value, not a constant inlined from a compile-time stub.
            Framework framework = Framework.identify((String) XposedBridge.class.getField("TAG").get(null));
            if (framework != null) return framework.label;
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        return "";
    }

    private static void addStatus(Intent intent) {
        intent.putExtra("framework", frameworkName());
        intent.putExtra("skipEnabled", skipEnabled);
        intent.putExtra("tabRail", tabRail);
        intent.putExtra("tabPill", tabPill);
        intent.putExtra("tabPillPct", tabPillPct);
    }

    void ensureBridge() {
        if (bridgeReady) return;
        try {
            final Context app = appCtx;
            if (app == null) { log("暂无 Context，等下一个 onResume 再注册日志桥"); return; }
            BroadcastReceiver br = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent it) {
                    try {
                        String name = it.getAction();
                        if (ACT_SETCFG.equals(name)) {
                            boolean en = it.getBooleanExtra("enabled", true);
                            boolean rt = it.getBooleanExtra("retry", true);
                            int ri = it.getIntExtra("retryInterval", 5000);
                            int idle = it.getIntExtra("idle", 5000);
                            abortMs = it.getIntExtra("abort", 0);
                            skipEnabled = it.getBooleanExtra("skip", false);
                            tabRail = it.getBooleanExtra("tabRail", false);
                            tabPill = !tabRail && it.getBooleanExtra("tabPill", false);
                            tabPillPct = it.getIntExtra("tabPillPct", 62);
                            hookEnabled = en;
                            retryEnabled = rt;
                            retryIntervalMs = ri;
                            idleMs = idle;
                            writeCfg(appCtx, en, rt, ri, idle);
                            log("收到配置变更: 加速=" + en + " 前台重试=" + rt
                                    + (en ? "" : "（已恢复长城默认）"));
                            // 回一个响应，让界面立刻刷新
                            Intent ack = new Intent(ACT_RESP);
                            ack.setPackage(MOD_PKG);
                            addStatus(ack);
                            ack.putExtra("log", readLogFile(appCtx));
                            ack.putExtra("hookEnabled", hookEnabled);
                            ack.putExtra("retryEnabled", retryEnabled);
                            ack.putExtra("ts", System.currentTimeMillis());
                            appCtx.sendBroadcast(ack);
                            return;
                        }
                        if (!ACT_REQ.equals(name)) return;
                        String body = readLogFile(app);
                        Intent resp = new Intent(ACT_RESP);
                        resp.setPackage(MOD_PKG);
                        resp.putExtra("log", body == null ? "" : body);
                        String all = readLogFile(appCtx);
                        int[] st = statsOf(all);
                        resp.putExtra("ok", st[0]);
                        resp.putExtra("fail", st[1]);
                        resp.putExtra("drop", st[2]);
                        resp.putExtra("forced", st[3]);
                        resp.putExtra("attempts", st[4]);
                        resp.putExtra("retries", st[5]);
                        resp.putExtra("scans", st[7]);
                        resp.putExtra("scanResults", st[8]);
                        resp.putExtra("scanCar", st[9]);
                        resp.putExtra("filters", lastFilters);
                        resp.putExtra("resumed", resumed);
                        resp.putExtra("retryEnabled", retryEnabled);
                        resp.putExtra("hookEnabled", hookEnabled);
                        resp.putExtra("retryInterval", retryIntervalMs);
                        resp.putExtra("idle", idleMs);
                        resp.putExtra("abort", abortMs);
                        resp.putExtra("aborts", aborts);
                        resp.putExtra("writes", writes);
                        resp.putExtra("notifies", notifies);
                        resp.putExtra("mtu", mtuNow);
                        resp.putExtra("connected", connected);
                        addStatus(resp);
                        resp.putExtra("skipLeft", Math.max(0, (skipUntil - SystemClock.elapsedRealtime()) / 1000));
                        resp.putExtra("ts", System.currentTimeMillis());
                        app.sendBroadcast(resp);
                        log("已响应日志请求（" + (body == null ? 0 : body.length()) + " 字符）");
                    } catch (Throwable t) { log("响应日志请求失败: " + t); }
                }
            };
            IntentFilter f = new IntentFilter(ACT_REQ);
            f.addAction(ACT_SETCFG);
            if (android.os.Build.VERSION.SDK_INT >= 33)
                app.registerReceiver(br, f, Context.RECEIVER_EXPORTED);
            else app.registerReceiver(br, f);
            bridgeReady = true;
            log("日志桥已就绪（模块 App 可直接拉取，无需 root）");
        } catch (Throwable t) {
            log("注册日志桥失败: " + t);
        }
    }

    static void writeCfg(Context app, boolean enabled, boolean retry, int ri, int idle) {
        try {
            File dir = app.getExternalFilesDir(null);
            if (dir == null) return;
            FileWriter fw = new FileWriter(new File(dir, "t1_hook.cfg"), false);
            fw.write("enabled=" + (enabled ? 1 : 0) + "\n");
            fw.write("retry=" + (retry ? 1 : 0) + "\n");
            fw.write("retryInterval=" + ri + "\n");
            fw.write("idle=" + idle + "\n");
            fw.write("abort=" + abortMs + "\n");
            fw.write("skip=" + (skipEnabled ? 1 : 0) + "\n");
            fw.write("navigationOptIn=1\n");
            fw.write("tabRail=" + (tabRail ? 1 : 0) + "\n");
            fw.write("tabPill=" + (tabPill ? 1 : 0) + "\n");
            fw.write("tabPillPct=" + tabPillPct + "\n");
            fw.close();
        } catch (Throwable ignored) { }
    }

    /** 对整份日志做统计（保证界面看到的是全量，而不是尾部片段） */
    static int[] statsOf(String t) {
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
            int i2 = l.indexOf("累计结果 ");
            if (i2 >= 0) {
                int j = i2 + 5;
                StringBuilder num = new StringBuilder();
                while (j < l.length() && Character.isDigit(l.charAt(j))) num.append(l.charAt(j++));
                try { if (num.length() > 0) scanRes = Math.max(scanRes, Integer.parseInt(num.toString())); }
                catch (Throwable ignored) { }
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

    static String readLogFile(Context app) {
        try {
            File f = new File(app.getExternalFilesDir(null), "t1_hook.log");
            if (!f.exists()) return "";
            long len = f.length();
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long from = Math.max(0, len - 4000000);  // 最多读 4MB（统计用）
            raf.seek(from);
            byte[] buf = new byte[(int) (len - from)];
            raf.readFully(buf);
            raf.close();
            return new String(buf, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    // ---------- 3. 前台看门狗：持续重连 ----------

    void startWatchdog() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                readConfig();
                while (true) {
                    try {
                        Thread.sleep(1000);
                        tick();
                    } catch (Throwable ignored) { }
                }
            }
        }, "gwm-ble-watchdog");
        t.setDaemon(true);
        t.start();
        log("看门狗已启动（1s 周期）");
    }

    void tick() {
        readConfig();
        abortStalled();
        if (tabRail && !railItems.isEmpty()) {
            keepIcons();

        }
        final View tv = tabRef.get();
        if (tabPill && tv != null) {
            tv.post(new Runnable() {
                public void run() {
                    try { applyPill(tv); } catch (Throwable ignored) { }
                }
            });
        }
        long nowMs = SystemClock.elapsedRealtime();
        if (nowMs - lastSummaryAt > 60000) {
            lastSummaryAt = nowMs;
            long up = (nowMs - startedAt) / 1000;
            log("SUMMARY 运行 " + up + "s  尝试 " + attempts + "  强制直连 " + forced
                    + "  成功 " + okCount + "  失败 " + failCount + "  掉线 " + dropCount
                    + "  扫描 " + scanStarts + " 次/结果 " + scanResults + "/车 " + scanCarSeen
                    + "  写 " + writes + "/通知 " + notifies + "/MTU " + mtuNow
                    + "  中止 " + aborts + "  前台=" + (resumed > 0) + "  重试=" + retries);
        }
        if (connected) return;                        // 已连上就别再发起
        if (!hookEnabled || !retryEnabled) return;
        if (resumed <= 0) return;                 // 只在 App 前台重试
        BluetoothDevice dev = lastDevice;
        BluetoothGattCallback cb = lastCallback;
        if (dev == null || cb == null) return;

        long now = SystemClock.elapsedRealtime();
        if (now - lastConnectAt < idleMs) return;        // App 自己在动，别抢
        if (now - lastRetryAt < retryIntervalMs) return; // 两次重试的间隔
        if (retries >= 300) return;

        lastRetryAt = now;
        retries++;
        boolean ok = doConnect(dev, cb);
        log("看门狗重连 #" + retries + "  → " + (ok ? "已发起" : "失败"));
    }

    /** 超过 abortMs 仍未连上的连接，主动断开，让 App 尽快重试 */
    void abortStalled() {
        if (abortMs <= 0 || !hookEnabled) return;
        long now = SystemClock.elapsedRealtime();
        java.util.List<Object> kill = new java.util.ArrayList<Object>();
        synchronized (pendingGatts) {
            for (java.util.Map.Entry<Object, Long> e : pendingGatts.entrySet()) {
                if (e.getValue() != null && now > e.getValue().longValue()) kill.add(e.getKey());
            }
        }
        for (Object g : kill) {
            pendingGatts.remove(g);
            aborts++;
            try {
                ((BluetoothGatt) g).disconnect();
                log("超时中止 #" + aborts + "（超过 " + (abortMs / 1000) + "s 未连上，主动断开让 App 重试）");
            } catch (Throwable t) {
                log("中止失败: " + t);
            }
        }
    }

    boolean doConnect(BluetoothDevice dev, BluetoothGattCallback cb) {
        Context app = appCtx;
        if (app == null) return false;
        try {
            Method m = BluetoothDevice.class.getMethod("connectGatt",
                    Context.class, boolean.class, BluetoothGattCallback.class, int.class);
            Object g = m.invoke(dev, app, Boolean.FALSE, cb, Integer.valueOf(TRANSPORT_LE));
            lastConnectAt = SystemClock.elapsedRealtime();
            log("  看门狗 connectGatt 返回 " + (g == null ? "null" : "BluetoothGatt"));
            return g != null;
        } catch (Throwable t) {
            log("  看门狗 connectGatt 异常: " + t);
            return false;
        }
    }

    // ---------- 4. 回调代理：记录每次连接的结局 ----------

    static String shortU(Object uuid) {
        String u = String.valueOf(uuid);
        if (u.length() > 8 && u.startsWith("0000") && u.endsWith("-0000-1000-8000-00805f9b34fb")) return u.substring(4, 8);
        return u.length() > 12 ? u.substring(0, 12) : u;
    }

    static String statusName(int status) {
        switch (status) {
            case 0: return "GATT_SUCCESS";
            case 8: return "CONN_TIMEOUT";
            case 19: return "PEER_USER_TERM";
            case 22: return "LOCAL_HOST_TERM";
            case 133: return "GATT_ERROR(133)";
            case 147: return "GATT_ERROR(147)";
            case 257: return "GATT_FAILURE(257)";
            default: return "status=" + status;
        }
    }

    /** 包住 App 原始回调，全量转发 + 记录结局。不 hook App 的任何类。 */
    static class CbProxy extends BluetoothGattCallback {
        final BluetoothGattCallback o;
        CbProxy(BluetoothGattCallback orig) { this.o = orig; }

        void result(String tag, int status, long dur, boolean ok) {
            String line = "RESULT," + new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new Date())
                    + "," + curAddr + "," + tag + "," + dur + "ms";
            log(line);
            log("  → " + tag + "  状态=" + statusName(status) + "  耗时=" + dur + "ms"
                    + "  (成功 " + okCount + " / 失败 " + failCount + " / 掉线 " + dropCount + ")");
            if (!ok) { /* 计数已在调用处处理 */ }
        }

        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            long now = SystemClock.elapsedRealtime();
            if (newState == 2) {          // CONNECTED
                try { pendingGatts.remove(g); } catch (Throwable ignored) { }
                connected = true;
                writes = 0; notifies = 0; reads = 0; mtuNow = -1;
                okCount++;
                connectedAt = now;
                result("CONNECTED", status, now - attemptStartAt, true);
            } else if (newState == 0) {   // DISCONNECTED
                if (connectedAt > 0 && now - connectedAt > 500) {
                    dropCount++;
                    long life = now - connectedAt;
                    result("DISCONNECTED", status, life, false);
                    if (skipEnabled) {
                        if (life < 3000) {
                            shortDrops++;
                            log("  短命连接 " + life + "ms（连续 " + shortDrops + " 次）");
                            if (shortDrops >= 3) {
                                skipUntil = now + 60000;
                                shortDrops = 0;
                                log("★连续 3 次连上即断 → 接下来 60 秒跳过蓝牙，直接走网络");
                            }
                        } else {
                            shortDrops = 0;
                        }
                    }
                    connectedAt = 0;
                } else {
                    failCount++;
                    result("CONNECT_FAILED", status, now - attemptStartAt, false);
                }
                connected = false;
                try { pendingGatts.remove(g); } catch (Throwable ignored) { }
                // 记录失败点，供看门狗判断
                lastConnectAt = now;
            }
            try { if (o != null) o.onConnectionStateChange(g, status, newState); } catch (Throwable t) { log("转发异常 " + t); }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            log("  服务发现 status=" + statusName(status) + " 服务数=" + (g == null ? -1 : g.getServices().size()));
            try {
                if (g != null) {
                    for (BluetoothGattService sv : g.getServices()) {
                        StringBuilder sb = new StringBuilder("    SVC " + sv.getUuid());
                        int n = 0;
                        for (BluetoothGattCharacteristic c : sv.getCharacteristics()) {
                            if (n++ < 6) sb.append("\n       CHR ").append(c.getUuid())
                                    .append(" p=0x").append(Integer.toHexString(c.getProperties()));
                        }
                        log(sb.toString());
                    }
                }
            } catch (Throwable ignored) { }
            if (o != null) o.onServicesDiscovered(g, status);
        }
        @Override public void onPhyUpdate(BluetoothGatt g, int tx, int rx, int st) { if (o != null) o.onPhyUpdate(g, tx, rx, st); }
        @Override public void onPhyRead(BluetoothGatt g, int tx, int rx, int st) { if (o != null) o.onPhyRead(g, tx, rx, st); }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
            reads++;
            if (reads <= 20) log("  读#" + reads + " " + shortU(c.getUuid()) + " status=" + statusName(st));
            if (o != null) o.onCharacteristicRead(g, c, st);
        }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v, int st) {
            reads++;
            if (reads <= 20) log("  读#" + reads + " " + shortU(c.getUuid()) + " status=" + statusName(st) + " len=" + (v == null ? 0 : v.length));
            if (o != null) o.onCharacteristicRead(g, c, v, st);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
            writes++;
            if (writes <= 40) log("  写#" + writes + " " + shortU(c.getUuid()) + " status=" + statusName(st));
            if (o != null) o.onCharacteristicWrite(g, c, st);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            notifies++;
            if (notifies <= 40) {
                byte[] v = c.getValue();
                log("  通知#" + notifies + " " + shortU(c.getUuid()) + " len=" + (v == null ? 0 : v.length));
            }
            if (o != null) o.onCharacteristicChanged(g, c);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v) {
            notifies++;
            if (notifies <= 40) log("  通知#" + notifies + " " + shortU(c.getUuid()) + " len=" + (v == null ? 0 : v.length));
            if (o != null) o.onCharacteristicChanged(g, c, v);
        }
        @Override public void onDescriptorRead(BluetoothGatt g, BluetoothGattDescriptor d, int st) { if (o != null) o.onDescriptorRead(g, d, st); }
        @Override public void onDescriptorRead(BluetoothGatt g, BluetoothGattDescriptor d, int st, byte[] v) { if (o != null) o.onDescriptorRead(g, d, st, v); }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int st) {
            log("  描述符写 " + shortU(d.getUuid()) + " status=" + statusName(st) + "  ← 开通知通常会走到这里");
            if (o != null) o.onDescriptorWrite(g, d, st);
        }
        @Override public void onReliableWriteCompleted(BluetoothGatt g, int st) { if (o != null) o.onReliableWriteCompleted(g, st); }
        @Override public void onReadRemoteRssi(BluetoothGatt g, int rssi, int st) { if (o != null) o.onReadRemoteRssi(g, rssi, st); }
        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int st) {
            mtuNow = mtu;
            log("  MTU=" + mtu + " status=" + statusName(st));
            if (o != null) o.onMtuChanged(g, mtu, st);
        }
        @Override public void onServiceChanged(BluetoothGatt g) { if (o != null) o.onServiceChanged(g); }
    }

    // ---------- 配置 & 日志 ----------

    long lastCfgRead = 0;

    void readConfig() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastCfgRead < 10000) return;
        lastCfgRead = now;
        try {
            Context app = appCtx;
            if (app == null) return;
            File f = new File(app.getExternalFilesDir(null), "t1_hook.cfg");
            if (!f.exists()) return;
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f));
            boolean optIn = false, rail = false, pill = false;
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("retry=")) {
                    retryEnabled = !"0".equals(line.substring(6).trim());
                } else if (line.startsWith("enabled=")) {
                    hookEnabled = !"0".equals(line.substring(8).trim());
                } else if (line.startsWith("retryInterval=")) {
                    try { retryIntervalMs = Integer.parseInt(line.substring(14).trim()); } catch (Throwable ignored) { }
                } else if (line.startsWith("dumpTab=")) {
                    dumpTab = !"0".equals(line.substring(8).trim());
                } else if (line.equals("navigationOptIn=1")) {
                    optIn = true;
                } else if (line.startsWith("tabRail=")) {
                    rail = "1".equals(line.substring(8).trim());
                } else if (line.startsWith("tabPill=")) {
                    pill = "1".equals(line.substring(8).trim());
                } else if (line.startsWith("tabPillPct=")) {
                    try { tabPillPct = Integer.parseInt(line.substring(11).trim()); } catch (Throwable ignored) { }
                } else if (line.startsWith("skip=")) {
                    skipEnabled = !"0".equals(line.substring(5).trim());
                } else if (line.startsWith("abort=")) {
                    try { abortMs = Integer.parseInt(line.substring(6).trim()); } catch (Throwable ignored) { }
                } else if (line.startsWith("idle=")) {
                    try { idleMs = Integer.parseInt(line.substring(5).trim()); } catch (Throwable ignored) { }
                }
            }
            br.close();
            tabRail = optIn && rail;
            tabPill = optIn && !rail && pill;
        } catch (Throwable ignored) { }
    }

    static void log(String s) {
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date())
                + " [" + (SystemClock.elapsedRealtime() - startedAt) / 1000 + "s] " + s;
        try { XposedBridge.log("GWMHook: " + s); } catch (Throwable ignored) { }
        Context c = appCtx;
        if (c == null) {
            synchronized (early) { if (early.length() < 20000) early.append(line).append('\n'); }
            return;
        }
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) return;
            FileWriter fw = new FileWriter(new File(dir, "t1_hook.log"), true);
            synchronized (early) {
                if (early.length() > 0) { fw.write(early.toString()); early.setLength(0); }
            }
            fw.write(line + "\n");
            fw.close();
        } catch (Throwable ignored) { }
    }
}
