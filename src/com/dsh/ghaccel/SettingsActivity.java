package com.dsh.ghaccel;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(245, 247, 250));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(20), pad, dp(20));

        TextView title = new TextView(this);
        title.setText("加速设置");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.rgb(31, 111, 235));
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("内置已包含常用 GitHub 域名。以下修改后点「保存」立即写入，点主界面「刷新 IP 池」或重新启动 VPN 后生效。");
        desc.setTextSize(12);
        desc.setTextColor(Color.rgb(100, 110, 125));
        desc.setPadding(0, dp(6), 0, dp(10));
        root.addView(desc);

        subs = addField(root, "订阅 IP 源（每行一个 URL，支持 hosts 或 {\"域名\":[\"IP\"]} JSON）", Prefs.K_SUBS, Prefs.DEFAULT_SUBS, 3);
        extra = addField(root, "额外加速域名后缀（每行一个，如 example.com；* 会自动去掉）", Prefs.K_EXTRA, Prefs.DEFAULT_EXTRA, 2);
        manual = addField(root, "手动映射（每行：IP 域名 [域名…]，如 1.2.3.4 raw.githubusercontent.com）", Prefs.K_MANUAL, Prefs.DEFAULT_MANUAL, 3);
        doh = addField(root, "DoH 服务器（每行：域名 IP 路径，如 dns.alidns.com 223.5.5.5 /dns-query）", Prefs.K_DOH, Prefs.DEFAULT_DOH, 4);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(14);
        root.addView(row, rowLp);

        Button save = new Button(this);
        save.setAllCaps(false);
        save.setText("保存");
        save.setTextSize(15);
        save.setTextColor(Color.WHITE);
        save.setBackground(round(Color.rgb(31, 111, 235), 14));
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveSettings(); }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp1.rightMargin = dp(5);
        row.addView(save, lp1);

        Button reset = new Button(this);
        reset.setAllCaps(false);
        reset.setText("恢复默认");
        reset.setTextSize(15);
        reset.setTextColor(Color.rgb(31, 79, 163));
        reset.setBackground(round(Color.rgb(232, 238, 249), 14));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { resetSettings(); }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp2.leftMargin = dp(5);
        row.addView(reset, lp2);

        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private EditText addField(LinearLayout root, String label, final String key, String defVal, int minLines) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(Color.rgb(45, 55, 70));
        tv.setPadding(0, dp(10), 0, dp(4));
        root.addView(tv);

        EditText et = new EditText(this);
        et.setTextSize(12);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextColor(Color.rgb(35, 42, 52));
        et.setBackgroundColor(Color.WHITE);
        et.setPadding(dp(8), dp(6), dp(8), dp(6));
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
