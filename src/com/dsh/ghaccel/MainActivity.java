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

    private static final int BG = Color.rgb(244, 246, 250);
    private static final int INK = Color.rgb(17, 24, 39);
    private static final int MUTED = Color.rgb(107, 114, 128);
    private static final int BLUE = Color.rgb(31, 111, 235);
    private static final int BLUE_SOFT = Color.rgb(231, 240, 254);
    private static final int GREEN = Color.rgb(22, 163, 74);
    private static final int RED = Color.rgb(220, 38, 38);
    private static final int LINE = Color.rgb(229, 231, 235);

    private TextView statusText;
    private TextView statusSub;
    private View statusDot;
    private TextView logView;
    private TextView poolView;
    private TextView statTotal, statAccel, statFwd, statFail;
    private Button toggleBtn;
    private boolean lastRunning = false;
    private boolean firstUi = true;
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

    private GradientDrawable roundStroke(int color, float radiusDp, int strokeColor) {
        GradientDrawable d = round(color, radiusDp);
        d.setStroke(dp(1), strokeColor);
        return d;
    }

    private GradientDrawable gradient(int top, int bottom, float radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(size);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private LinearLayout card(int radiusDp) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundStroke(Color.WHITE, radiusDp, LINE));
        int p = dp(16);
        c.setPadding(p, dp(14), p, dp(14));
        return c;
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    private void edgeToEdge() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        View decor = getWindow().getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        edgeToEdge();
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
        scroll.setBackgroundColor(BG);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int side = dp(16);
        root.setPadding(side, statusBarHeight() + dp(6), side, dp(24));

        // 顶部标题：紧贴状态栏，无分隔线
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("GitHub 加速", 24, INK, true);
        headerRow.addView(title);
        TextView badge = text("v" + version, 11, BLUE, true);
        badge.setBackground(round(BLUE_SOFT, 8));
        badge.setPadding(dp(7), dp(2), dp(7), dp(2));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = dp(8);
        headerRow.addView(badge, badgeLp);
        root.addView(headerRow);

        TextView sub = text("仅对 GitHub 域名做 DNS 优选（最快 IP），其他网站走原网络，不影响其他访问。", 12, MUTED, false);
        sub.setLineSpacing(dp(2), 1f);
        sub.setPadding(0, dp(4), 0, dp(12));
        root.addView(sub);

        // 控制卡片
        LinearLayout control = card(20);
        LinearLayout.LayoutParams controlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(control, controlLp);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setBackground(round(Color.rgb(156, 163, 175), 5));
        statusRow.addView(statusDot, new LinearLayout.LayoutParams(dp(10), dp(10)));
        statusText = text("未启动", 17, INK, true);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = dp(8);
        statusRow.addView(statusText, stLp);
        control.addView(statusRow);

        statusSub = text("点击下方按钮开启加速", 12, MUTED, false);
        statusSub.setPadding(dp(18), dp(3), 0, 0);
        control.addView(statusSub);

        toggleBtn = new Button(this);
        toggleBtn.setAllCaps(false);
        toggleBtn.setTextSize(17);
        toggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        toggleBtn.setTextColor(Color.WHITE);
        toggleBtn.setStateListAnimator(null);
        toggleBtn.setBackground(gradient(Color.rgb(59, 130, 246), BLUE, 27));
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleVpn(); }
        });
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        tLp.topMargin = dp(14);
        control.addView(toggleBtn, tLp);

        // 统计卡片
        LinearLayout stats = card(20);
        LinearLayout.LayoutParams statsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statsLp.topMargin = dp(12);
        root.addView(stats, statsLp);
        stats.setPadding(dp(10), dp(14), dp(10), dp(14));
        LinearLayout statRow = new LinearLayout(this);
        statRow.setOrientation(LinearLayout.HORIZONTAL);
        stats.addView(statRow);
        statTotal = addStat(statRow, "DNS 查询", "0");
        statAccel = addStat(statRow, "加速", "0");
        statFwd = addStat(statRow, "转发", "0");
        statFail = addStat(statRow, "失败", "0");

        // 操作按钮
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(12);
        root.addView(row, rowLp);

        Button refresh = new Button(this);
        refresh.setAllCaps(false);
        refresh.setText("刷新 IP 池");
        refresh.setTextSize(14);
        refresh.setTextColor(BLUE);
        refresh.setTypeface(Typeface.DEFAULT_BOLD);
        refresh.setStateListAnimator(null);
        refresh.setBackground(roundStroke(Color.WHITE, 14, LINE));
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
        lp1.rightMargin = dp(6);
        row.addView(refresh, lp1);

        Button settings = new Button(this);
        settings.setAllCaps(false);
        settings.setText("设置");
        settings.setTextSize(14);
        settings.setTextColor(BLUE);
        settings.setTypeface(Typeface.DEFAULT_BOLD);
        settings.setStateListAnimator(null);
        settings.setBackground(roundStroke(Color.WHITE, 14, LINE));
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lp2.leftMargin = dp(6);
        row.addView(settings, lp2);

        // IP 池信息卡片
        LinearLayout poolCard = card(16);
        LinearLayout.LayoutParams poolLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        poolLp.topMargin = dp(12);
        root.addView(poolCard, poolLp);
        poolCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        poolView = text("", 12, Color.rgb(55, 65, 81), false);
        poolView.setLineSpacing(dp(3), 1f);
        poolCard.addView(poolView);

        // 提示卡片
        TextView tip = text("提示：请在系统「网络 → 私人 DNS / 安全 DNS」中设为自动或关闭；浏览器/系统若自带 DoH（安全 DNS），也要关闭，否则 DNS 不会经过这里。部分 App 缓存了旧 DNS，生效可能需要几秒。黑名单/封锁严重时点「刷新 IP 池」会重新解析并测速切换。", 12, Color.rgb(138, 109, 0), false);
        tip.setBackground(round(Color.rgb(255, 249, 231), 14));
        tip.setPadding(dp(12), dp(10), dp(12), dp(10));
        tip.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(12);
        root.addView(tip, tipLp);

        // 运行日志卡片
        LinearLayout logCard = card(16);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        logLp.topMargin = dp(12);
        root.addView(logCard, logLp);
        TextView logTitle = text("运行日志", 13, INK, true);
        logCard.addView(logTitle);

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(Color.rgb(75, 85, 99));
        logView.setBackground(round(Color.rgb(248, 250, 252), 10));
        logView.setPadding(dp(10), dp(8), dp(10), dp(8));
        logView.setLineSpacing(dp(2), 1f);
        logView.setTextIsSelectable(true);
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lvLp.topMargin = dp(8);
        logCard.addView(logView, lvLp);

        // 关于卡片
        LinearLayout aboutBox = card(16);
        LinearLayout.LayoutParams aboutLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aboutLp.topMargin = dp(12);
        aboutLp.bottomMargin = dp(6);
        root.addView(aboutBox, aboutLp);
        TextView aboutTitle = text("关于 GitHub 加速（Android）", 12.5f, Color.rgb(31, 50, 80), true);
        aboutBox.addView(aboutTitle);
        TextView aboutInfo = text("版本 v" + version + " · 包名 " + getPackageName(), 11.5f, MUTED, false);
        aboutInfo.setPadding(0, dp(5), 0, dp(2));
        aboutBox.addView(aboutInfo);
        LinearLayout devRow = new LinearLayout(this);
        devRow.setOrientation(LinearLayout.HORIZONTAL);
        devRow.setGravity(Gravity.CENTER_VERTICAL);
        devRow.addView(text("开发者 GitHub：", 11.5f, MUTED, false));
        TextView aboutLink = text("@llychao/gh-accel", 11.5f, BLUE, false);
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

        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private TextView addStat(LinearLayout row, String label, String value) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        TextView v = text(value, 18, INK, true);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.addView(v);
        TextView l = text(label, 11, MUTED, false);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(0, dp(2), 0, 0);
        cell.addView(l);
        row.addView(cell, cellLp);
        return v;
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
        if (firstUi || running != lastRunning) {
            firstUi = false;
            lastRunning = running;
            toggleBtn.setText(running ? "停止加速" : "启动加速");
            toggleBtn.setBackground(running
                    ? gradient(Color.rgb(248, 113, 113), RED, 27)
                    : gradient(Color.rgb(59, 130, 246), BLUE, 27));
            statusDot.setBackground(round(running ? GREEN : Color.rgb(156, 163, 175), 5));
            statusText.setText(running ? "运行中" : "未启动");
            statusSub.setText(running ? "正在加速 GitHub 访问" : "点击下方按钮开启加速");
        }
        long total = VpnDnsService.dnsTotal.get();
        long accel = VpnDnsService.dnsAccel.get();
        long fwd = VpnDnsService.dnsForward.get();
        long fail = VpnDnsService.dnsFail.get();
        statTotal.setText(String.valueOf(total));
        statAccel.setText(String.valueOf(accel));
        statFwd.setText(String.valueOf(fwd));
        statFail.setText(String.valueOf(fail));
        poolView.setText(IpPool.INSTANCE.stats());
        String log = TextUtils.join("\n", LogBus.tail(30));
        if (!log.equals(logView.getText().toString())) {
            logView.setText(log);
        }
    }
}
