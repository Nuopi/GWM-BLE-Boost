package com.nuopi.gwmhook;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.*;
import java.io.*;
import java.net.*;
import org.json.JSONObject;

public final class ModuleActivity extends Activity {
    private static final String REPO = "Nuopi/GWM-BLE-Boost";
    private TextView status;
    private Button check, releases;
    private String current;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            current = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            finish();
            return;
        }
        setTitle("GWM 蓝牙加速 · v" + current);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(22 * getResources().getDisplayMetrics().density);
        body.setPadding(pad, pad, pad, pad);
        scroll.addView(body);
        TextView info = new TextView(this);
        info.setTextSize(17);
        info.setText("蓝牙直连  ·  v" + current + "\n\n在 Vector 或 LSPosed 中启用模块，作用域只选长城汽车。强行停止长城汽车后重新打开。无需给模块授予超级用户权限。\n\n若出现闪退，请停用模块，再强行停止并重新打开长城汽车。\n\n打开本页时每天最多自动查询一次 GitHub Releases。\n");
        body.addView(info);
        status = new TextView(this);
        status.setPadding(0, 0, 0, pad);
        body.addView(status);
        check = new Button(this);
        check.setText("检查更新");
        check.setOnClickListener(v -> refresh());
        body.addView(check);
        releases = new Button(this);
        releases.setText("查看 GitHub 发布页");
        releases.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/" + REPO + "/releases/latest")));
            } catch (android.content.ActivityNotFoundException e) {
                Toast.makeText(this, "未找到浏览器", Toast.LENGTH_SHORT).show();
            }
        });
        body.addView(releases);
        setContentView(scroll);
        long age = System.currentTimeMillis() - getPreferences(0).getLong("checked", 0);
        String tag = getPreferences(0).getString("tag", "");
        if (!tag.isEmpty()) display(tag);
        else status.setText("尚无版本信息，请点击检查更新");
        if (age < 0 || age >= 86400000L) refresh();
    }

    private void display(String tag) {
        boolean update = Versions.newer(tag, current);
        status.setText(update ? "发现新版本 " + tag : "当前已是最新版本（发布版 " + tag + "）");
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
