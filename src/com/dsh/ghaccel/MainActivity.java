package com.dsh.ghaccel;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 主界面：一个开关 + 状态 + 日志。 */
public class MainActivity extends Activity {
    private static final int REQ_VPN = 100;
    private static final int REQ_NOTIF = 101;

    private TextView statusView;
    private TextView logView;
    private Button toggleBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            handler.postDelayed(this, 1000);
        }
    };

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        IpPool.INSTANCE.reloadConfig(this);
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        }
    }

    private View buildUi() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(245, 247, 250));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(22), pad, pad);

        TextView title = new TextView(this);
        title.setText("GitHub 加速 v" + version);
        title.setTextSize(25);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.rgb(31, 111, 235));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("仅对 GitHub 域名做 DNS 优选（最快 IP），其他网站走原网络，不影响其他访问。");
        sub.setTextSize(13);
        sub.setTextColor(Color.rgb(100, 110, 125));
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        toggleBtn = new Button(this);
        toggleBtn.setAllCaps(false);
        toggleBtn.setTextSize(17);
        toggleBtn.setTextColor(Color.WHITE);
        toggleBtn.setBackground(round(Color.rgb(31, 111, 235), 28));
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleVpn(); }
        });
        root.addView(toggleBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);
        root.addView(row, rowLp);

        Button refresh = new Button(this);
        refresh.setAllCaps(false);
        refresh.setText("刷新 IP 池");
        refresh.setTextSize(14);
        refresh.setTextColor(Color.rgb(31, 79, 163));
        refresh.setBackground(round(Color.rgb(232, 238, 249), 14));
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (VpnDnsService.isRunning()) {
                    IpPool.INSTANCE.refreshAllAsync(MainActivity.this);
                } else {
                    IpPool.INSTANCE.reloadConfig(MainActivity.this);
                    LogBus.log("请先启动 VPN，再刷新 IP 池（仍会尝试更新订阅）");
                    IpPool.INSTANCE.refreshAllAsync(MainActivity.this);
                }
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lp1.rightMargin = dp(5);
        row.addView(refresh, lp1);

        Button settings = new Button(this);
        settings.setAllCaps(false);
        settings.setText("设置");
        settings.setTextSize(14);
        settings.setTextColor(Color.rgb(31, 79, 163));
        settings.setBackground(round(Color.rgb(232, 238, 249), 14));
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lp2.leftMargin = dp(5);
        row.addView(settings, lp2);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(Color.rgb(40, 50, 65));
        statusView.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(14);
        root.addView(statusView, stLp);

        TextView tip = new TextView(this);
        tip.setText("提示：请在系统「网络 → 私人 DNS / 安全 DNS」中设为自动或关闭；浏览器/系统若自带 DoH（安全 DNS），也要关闭，否则 DNS 不会经过这里。部分 App 缓存了旧 DNS，生效可能需要几秒。黑名单/封锁严重时点「刷新 IP 池」会重新解析并测速切换。");
        tip.setTextSize(12);
        tip.setTextColor(Color.rgb(122, 92, 0));
        tip.setBackground(round(Color.rgb(255, 248, 225), 10));
        tip.setPadding(dp(10), dp(8), dp(10), dp(8));
        tip.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(14);
        root.addView(tip, tipLp);

        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志");
        logTitle.setTextSize(13);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logTitle.setTextColor(Color.rgb(70, 80, 95));
        logTitle.setPadding(0, dp(14), 0, dp(4));
        root.addView(logTitle);

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(Color.rgb(60, 70, 85));
        logView.setBackgroundColor(Color.WHITE);
        logView.setPadding(dp(8), dp(6), dp(8), dp(6));
        logView.setLineSpacing(dp(1), 1f);
        logView.setTextIsSelectable(true);
        root.addView(logView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout aboutBox = new LinearLayout(this);
        aboutBox.setOrientation(LinearLayout.VERTICAL);
        aboutBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        aboutBox.setBackground(round(Color.WHITE, 14));
        TextView aboutTitle = new TextView(this);
        aboutTitle.setText("关于 GitHub 加速（Android）");
        aboutTitle.setTextSize(12.5f);
        aboutTitle.setTypeface(Typeface.DEFAULT_BOLD);
        aboutTitle.setTextColor(Color.rgb(31, 50, 80));
        aboutBox.addView(aboutTitle);
        TextView aboutInfo = new TextView(this);
        aboutInfo.setText("版本 v" + version + " · 包名 " + getPackageName());
        aboutInfo.setTextSize(11.5f);
        aboutInfo.setTextColor(Color.rgb(100, 110, 125));
        aboutInfo.setLineSpacing(dp(4), 1.0f);
        aboutInfo.setPadding(0, dp(5), 0, dp(2));
        aboutBox.addView(aboutInfo);
        LinearLayout devRow = new LinearLayout(this);
        devRow.setOrientation(LinearLayout.HORIZONTAL);
        devRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView devLabel = new TextView(this);
        devLabel.setText("开发者 GitHub：");
        devLabel.setTextSize(11.5f);
        devLabel.setTextColor(Color.rgb(100, 110, 125));
        devRow.addView(devLabel);
        TextView aboutLink = new TextView(this);
        aboutLink.setText("@llychao/gh-accel");
        aboutLink.setTextSize(11.5f);
        aboutLink.setTextColor(Color.rgb(31, 111, 235));
        aboutLink.setPaintFlags(aboutLink.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        aboutLink.setPadding(dp(1), dp(3), dp(3), dp(3));
        aboutLink.setClickable(true);
        aboutLink.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/llychao/gh-accel")));
                } catch (Exception e) {
                    LogBus.log("无法打开浏览器");
                }
            }
        });
        devRow.addView(aboutLink);
        aboutBox.addView(devRow);
        LinearLayout.LayoutParams aboutLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aboutLp.topMargin = dp(16);
        aboutLp.bottomMargin = dp(6);
        root.addView(aboutBox, aboutLp);

        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private void toggleVpn() {
        if (VpnDnsService.isRunning()) {
            LogBus.log("正在停止 VPN…");
            stopService(new Intent(this, VpnDnsService.class));
            return;
        }
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN);
        } else {
            startVpnService();
        }
    }

    private void startVpnService() {
        Intent i = new Intent(this, VpnDnsService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        LogBus.log("正在启动 VPN…");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                startVpnService();
            } else {
                LogBus.log("未授予 VPN 权限，无法启动");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IpPool.INSTANCE.reloadConfig(this);
        refreshUi();
        handler.postDelayed(ticker, 1000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }

    private void refreshUi() {
        boolean running = VpnDnsService.isRunning();
        toggleBtn.setText(running ? "停止加速" : "启动加速");
        toggleBtn.setBackground(round(running ? Color.rgb(180, 60, 50) : Color.rgb(31, 111, 235), 28));
        long total = VpnDnsService.dnsTotal.get();
        long accel = VpnDnsService.dnsAccel.get();
        long fwd = VpnDnsService.dnsForward.get();
        long fail = VpnDnsService.dnsFail.get();
        String status = "VPN 状态：" + (running ? "运行中" : "未启动")
                + "\nDNS 查询：" + total + "（加速 " + accel + " · 转发 " + fwd + " · 失败 " + fail + "）"
                + "\n" + IpPool.INSTANCE.stats();
        statusView.setText(status);
        String log = TextUtils.join("\n", LogBus.tail(30));
        if (!log.equals(logView.getText().toString())) {
            logView.setText(log);
        }
    }
}
