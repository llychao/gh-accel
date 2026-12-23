package com.dsh.ghaccel;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 设置页：订阅源、额外域名、手动映射、DoH 服务器。 */
public class SettingsActivity extends Activity {
    private EditText subs, extra, manual, doh;

    private static final int BG = Color.rgb(244, 246, 250);
    private static final int INK = Color.rgb(17, 24, 39);
    private static final int MUTED = Color.rgb(107, 114, 128);
    private static final int BLUE = Color.rgb(31, 111, 235);
    private static final int LINE = Color.rgb(229, 231, 235);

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

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    private void edgeToEdge() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        edgeToEdge();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, statusBarHeight() + dp(6), pad, dp(24));

        TextView title = text("加速设置", 24, INK, true);
        root.addView(title);

        TextView desc = text("内置已包含常用 GitHub 域名。以下修改后点「保存」立即写入，点主界面「刷新 IP 池」或重新启动 VPN 后生效。", 12, MUTED, false);
        desc.setLineSpacing(dp(2), 1f);
        desc.setPadding(0, dp(4), 0, dp(12));
        root.addView(desc);

        subs = addField(root, "订阅 IP 源（每行一个 URL，支持 hosts 或 {\"域名\":[\"IP\"]} JSON）", Prefs.K_SUBS, Prefs.DEFAULT_SUBS, 3);
        extra = addField(root, "额外加速域名后缀（每行一个，如 example.com；* 会自动去掉）", Prefs.K_EXTRA, Prefs.DEFAULT_EXTRA, 2);
        manual = addField(root, "手动映射（每行：IP 域名 [域名…]，如 1.2.3.4 raw.githubusercontent.com）", Prefs.K_MANUAL, Prefs.DEFAULT_MANUAL, 3);
        doh = addField(root, "DoH 服务器（每行：域名 IP 路径，如 dns.alidns.com 223.5.5.5 /dns-query）", Prefs.K_DOH, Prefs.DEFAULT_DOH, 4);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(16);
        root.addView(row, rowLp);

        Button save = new Button(this);
        save.setAllCaps(false);
        save.setText("保存");
        save.setTextSize(15);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        save.setTextColor(Color.WHITE);
        save.setStateListAnimator(null);
        save.setBackground(gradient(Color.rgb(59, 130, 246), BLUE, 14));
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveSettings(); }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp1.rightMargin = dp(6);
        row.addView(save, lp1);

        Button reset = new Button(this);
        reset.setAllCaps(false);
        reset.setText("恢复默认");
        reset.setTextSize(15);
        reset.setTypeface(Typeface.DEFAULT_BOLD);
        reset.setTextColor(BLUE);
        reset.setStateListAnimator(null);
        reset.setBackground(roundStroke(Color.WHITE, 14, LINE));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { resetSettings(); }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp2.leftMargin = dp(6);
        row.addView(reset, lp2);

        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private EditText addField(LinearLayout root, String label, final String key, String defVal, int minLines) {
        TextView tv = text(label, 12.5f, Color.rgb(55, 65, 81), true);
        tv.setLineSpacing(dp(2), 1f);
        tv.setPadding(dp(4), dp(12), dp(4), dp(6));
        root.addView(tv);

        EditText et = new EditText(this);
        et.setTextSize(12);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextColor(Color.rgb(35, 42, 52));
        et.setHintTextColor(Color.rgb(156, 163, 175));
        et.setBackground(roundStroke(Color.WHITE, 14, LINE));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setHorizontallyScrolling(false);
        et.setMinLines(minLines);
        et.setText(Prefs.get(this, key, defVal));
        root.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return et;
    }

    private void saveSettings() {
        Prefs.set(this, Prefs.K_SUBS, subs.getText().toString());
        Prefs.set(this, Prefs.K_EXTRA, extra.getText().toString());
        Prefs.set(this, Prefs.K_MANUAL, manual.getText().toString());
        Prefs.set(this, Prefs.K_DOH, doh.getText().toString());
        IpPool.INSTANCE.reloadConfig(this);
        LogBus.log("设置已保存，将在刷新 IP 池时生效");
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void resetSettings() {
        Prefs.reset(this);
        subs.setText(Prefs.DEFAULT_SUBS);
        extra.setText(Prefs.DEFAULT_EXTRA);
        manual.setText(Prefs.DEFAULT_MANUAL);
        doh.setText(Prefs.DEFAULT_DOH);
        IpPool.INSTANCE.reloadConfig(this);
        LogBus.log("已恢复默认设置");
        Toast.makeText(this, "已恢复默认，点保存确认", Toast.LENGTH_SHORT).show();
    }
}
