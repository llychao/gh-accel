package com.dsh.ghaccel;

import android.content.Context;
import android.content.SharedPreferences;

/** 设置项；全部用多行文本，便于手机编辑。 */
final class Prefs {
    private static final String NAME = "ghaccel";

    static final String K_SUBS = "subs";
    static final String K_EXTRA = "extra_suffixes";
    static final String K_MANUAL = "manual_map";
    static final String K_DOH = "doh_servers";

    static final String DEFAULT_SUBS =
            "https://cdn.jsdelivr.net/gh/521xueweihan/GitHub520@main/hosts\n" +
            "https://gh-proxy.com/https://raw.githubusercontent.com/521xueweihan/GitHub520/main/hosts\n" +
            "https://raw.githubusercontent.com/521xueweihan/GitHub520/main/hosts";
    static final String DEFAULT_EXTRA = "";
    static final String DEFAULT_MANUAL = "";
    static final String DEFAULT_DOH =
            "dns.alidns.com 223.5.5.5 /dns-query\n" +
            "doh.pub 1.12.12.12 /dns-query\n" +
            "doh.360.cn 101.226.4.6 /dns-query";

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static String get(Context c, String key, String def) {
        return sp(c).getString(key, def);
    }

    static void set(Context c, String key, String val) {
        sp(c).edit().putString(key, val).apply();
    }

    static void reset(Context c) {
        sp(c).edit()
                .putString(K_SUBS, DEFAULT_SUBS)
                .putString(K_EXTRA, DEFAULT_EXTRA)
                .putString(K_MANUAL, DEFAULT_MANUAL)
                .putString(K_DOH, DEFAULT_DOH)
                .apply();
    }
}
