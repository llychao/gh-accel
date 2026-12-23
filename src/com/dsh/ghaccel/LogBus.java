package com.dsh.ghaccel;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

/** 内存日志，界面轮询读取。 */
final class LogBus {
    private static final LinkedList<String> LOGS = new LinkedList<>();
    private static final int MAX = 300;

    private LogBus() {}

    static synchronized void log(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        LOGS.addLast(ts + " " + msg);
        while (LOGS.size() > MAX) LOGS.removeFirst();
    }

    static synchronized List<String> tail(int n) {
        int from = Math.max(0, LOGS.size() - n);
        return new ArrayList<>(LOGS.subList(from, LOGS.size()));
    }
}
