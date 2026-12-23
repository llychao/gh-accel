package com.dsh.ghaccel;

import android.content.Context;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** GitHub 域名 → 优选 IP 池：DoH 解析 + 订阅源 + 手动映射 + TCP 443 测速。 */
final class IpPool {

    private static final long STATE_TTL_MS = 5 * 60 * 1000L;
    private static final long SUB_TTL_MS = 6 * 60 * 60 * 1000L;
    private static final long SUB_FETCH_TIMEOUT_MS = 2200;
    private static final long PROBE_HARD_TIMEOUT_MS = 1200;
    private static final long PROBE_GRACE_MS = 200;
    private static final int PROBE_STOP_GOOD = 2;
    private static final int MAX_PROBES = 16;

    static final String[] DEFAULT_SUFFIXES = {
            "github.com", "githubusercontent.com", "githubassets.com", "github.io",
            "github.dev", "ghcr.io", "github.blog", "githubcopilot.com"
    };

    private static final String[] PREFETCH = {
            "github.com", "api.github.com", "raw.githubusercontent.com", "gist.github.com",
            "codeload.github.com", "objects.githubusercontent.com", "github.githubassets.com",
            "avatars.githubusercontent.com", "release-assets.githubusercontent.com",
            "github.dev", "github.blog", "ghcr.io",
            "camo.githubusercontent.com", "user-images.githubusercontent.com",
            "private-user-images.githubusercontent.com", "collector.github.com"
    };

    /** 内置兜底 IP（只在 DoH 全失败且无订阅/手动映射时使用）。 */
    private static final String SEED_HOSTS =
            "20.205.243.166 github.com api.github.com gist.github.com\n" +
            "20.247.166.64 github.com\n" +
            "20.6.7.17 github.com\n" +
            "20.205.243.168 api.github.com\n" +
            "140.82.112.9 codeload.github.com\n" +
            "140.82.113.9 codeload.github.com\n" +
            "185.199.108.133 raw.githubusercontent.com objects.githubusercontent.com release-assets.githubusercontent.com avatars.githubusercontent.com\n" +
            "185.199.109.133 raw.githubusercontent.com objects.githubusercontent.com release-assets.githubusercontent.com avatars.githubusercontent.com\n" +
            "185.199.110.133 raw.githubusercontent.com objects.githubusercontent.com release-assets.githubusercontent.com avatars.githubusercontent.com\n" +
            "185.199.111.133 raw.githubusercontent.com objects.githubusercontent.com release-assets.githubusercontent.com avatars.githubusercontent.com\n" +
            "185.199.108.154 github.githubassets.com\n" +
            "185.199.109.154 github.githubassets.com\n" +
            "185.199.110.154 github.githubassets.com\n" +
            "185.199.111.154 github.githubassets.com\n";

    private static final ThreadFactory DAEMON = new ThreadFactory() {
        private final AtomicInteger n = new AtomicInteger(1);
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "ghaccel-" + n.getAndIncrement());
            t.setDaemon(true);
            return t;
        }
    };

    // 必须放在 DAEMON 之后：INSTANCE 构造时会创建线程池
    static final IpPool INSTANCE = new IpPool();

    private static final class State {
        final Object lock = new Object();
        volatile List<String> ips = Collections.emptyList();
        volatile List<String> raw = Collections.emptyList();
        volatile long updatedAt = 0;
        volatile long gen = 0;
    }

    private static final class ProbeResult {
        final String ip;
        final long ms;
        ProbeResult(String ip, long ms) { this.ip = ip; this.ms = ms; }
    }

    private volatile Context appCtx;
    private volatile Set<String> suffixes = new HashSet<>(Arrays.asList(DEFAULT_SUFFIXES));
    private volatile Map<String, List<String>> manual = new HashMap<>();
    private volatile Map<String, List<String>> subscribed = new HashMap<>();
    private volatile List<String> subUrls = new ArrayList<>();
    private final Map<String, List<String>> seeds = new HashMap<>();
    private final ConcurrentHashMap<String, State> states = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> resolving = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> probing = new ConcurrentHashMap<>();
    private final AtomicBoolean refreshing = new AtomicBoolean(false);
    private final AtomicBoolean subRefreshing = new AtomicBoolean(false);
    private volatile long subUpdatedAt = 0;
    private volatile boolean configLoaded = false;
    private volatile String lastConfigKey = null;
    private final ExecutorService bg = Executors.newFixedThreadPool(4, DAEMON);
    private final ExecutorService resolvePool = Executors.newFixedThreadPool(12, DAEMON);
    private final ExecutorService refinePool = Executors.newFixedThreadPool(16, DAEMON);
    private final ExecutorService subFetchPool = Executors.newFixedThreadPool(4, DAEMON);
    private final ExecutorService probePool = Executors.newFixedThreadPool(64, DAEMON);

    private IpPool() {
        parseHosts(SEED_HOSTS, seeds, null);
    }

    synchronized void reloadConfig(Context c) {
        if (c == null) return;
        appCtx = c.getApplicationContext();
        Set<String> sf = new HashSet<>(Arrays.asList(DEFAULT_SUFFIXES));
        String extra = Prefs.get(appCtx, Prefs.K_EXTRA, Prefs.DEFAULT_EXTRA);
        for (String line : extra.split("\\r?\\n")) {
            line = line.trim().toLowerCase();
            if (line.startsWith("*.")) line = line.substring(2);
            if (line.startsWith(".")) line = line.substring(1);
            if (!line.isEmpty()) sf.add(line);
        }
        suffixes = sf;
        Map<String, List<String>> man = new HashMap<>();
        parseHosts(Prefs.get(appCtx, Prefs.K_MANUAL, Prefs.DEFAULT_MANUAL), man, null);
        manual = man;
        List<String> urls = new ArrayList<>();
        for (String line : Prefs.get(appCtx, Prefs.K_SUBS, Prefs.DEFAULT_SUBS).split("\\r?\\n")) {
            line = line.trim();
            if (line.startsWith("http://") || line.startsWith("https://")) urls.add(line);
        }
        String dohText = Prefs.get(appCtx, Prefs.K_DOH, Prefs.DEFAULT_DOH);
        String key = sf.toString() + "|" + man.keySet() + "|" + urls + "|" + dohText;
        if (lastConfigKey != null && !key.equals(lastConfigKey)) {
            // 配置有变化：清空 IP 缓存并强制重新拉取订阅
            states.clear();
            subUpdatedAt = 0;
            LogBus.log("加速配置已变更，IP 缓存已清空");
        }
        lastConfigKey = key;
        subUrls = urls;
        configLoaded = true;
    }

    private void ensureConfig() {
        if (!configLoaded && appCtx == null) return;
    }

    boolean isTarget(String host) {
        if (host == null) return false;
        host = host.toLowerCase();
        for (String s : suffixes) {
            if (host.equals(s) || host.endsWith("." + s)) return true;
        }
        return false;
    }

    private static List<String> ancestors(String host) {
        List<String> out = new ArrayList<>();
        if (host == null) return out;
        host = host.toLowerCase();
        out.add(host);
        int idx;
        while ((idx = host.indexOf('.')) > 0) {
            host = host.substring(idx + 1);
            out.add(host);
        }
        return out;
    }

    /** 解析 hosts 文本或简单 JSON：{ "domain": ["ip", ...] }。只保留目标域名（filter 传入时）。 */
    private void parseHosts(String text, Map<String, List<String>> into, Set<String> filter) {
        if (text == null || text.trim().isEmpty()) return;
        String t = text.trim();
        if (t.startsWith("{")) {
            Pattern p = Pattern.compile("\"([A-Za-z0-9_.-]+)\"\\s*:\\s*\\[([^\\]]*)\\]");
            Matcher m = p.matcher(t);
            while (m.find()) {
                String host = m.group(1).toLowerCase();
                if (filter != null ? !isTarget(host) : false) continue;
                Matcher ipm = Pattern.compile("\"([0-9]{1,3}(?:\\.[0-9]{1,3}){3})\"").matcher(m.group(2));
                while (ipm.find()) addOne(into, host, ipm.group(1));
            }
            return;
        }
        for (String rawLine : t.split("\\r?\\n")) {
            int hash = rawLine.indexOf('#');
            String line = (hash >= 0 ? rawLine.substring(0, hash) : rawLine).trim();
            if (line.isEmpty()) continue;
            String[] p = line.split("\\s+");
            if (p.length < 2) continue;
            String ip = p[0];
            if (!isValidIp(ip)) {
                // 也接受 hosts 反向写法 "domain ip"
                if (isValidIp(p[1])) {
                    ip = p[1];
                    addHost(into, ip, p[0], filter);
                    for (int i = 2; i < p.length; i++) addHost(into, ip, p[i], filter);
                }
                continue;
            }
            for (int i = 1; i < p.length; i++) addHost(into, ip, p[i], filter);
        }
    }

    private static boolean isValidIp(String s) {
        if (s == null) return false;
        if (s.contains(":")) return s.length() > 2 && !s.equals("::"); // IPv6 简单判断
        String[] parts = s.split("\\.");
        if (parts.length != 4) return false;
        for (String x : parts) {
            try {
                int v = Integer.parseInt(x);
                if (v < 0 || v > 255) return false;
            } catch (Exception e) { return false; }
        }
        return !s.startsWith("0.") && !s.startsWith("127.");
    }

    private void addHost(Map<String, List<String>> into, String ip, String host, Set<String> filter) {
        host = host.toLowerCase();
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || host.equals("localhost")) return;
        if (filter != null && !filter.contains(host)) return;
        addOne(into, host, ip);
    }

    private static void addOne(Map<String, List<String>> into, String host, String ip) {
        List<String> l = into.get(host);
        if (l == null) {
            l = new ArrayList<>();
            into.put(host, l);
        }
        if (!l.contains(ip)) l.add(ip);
    }

    private void addAll(Set<String> dest, Map<String, List<String>> src, String host) {
        for (String anc : ancestors(host)) {
            List<String> l = src.get(anc);
            if (l != null) dest.addAll(l);
        }
    }

    /** 刷新订阅源：并发拉取，失败不影响已有数据。 */
    private void refreshSubscriptions(boolean force) {
        Context c = appCtx;
        if (c == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - subUpdatedAt < SUB_TTL_MS && subUpdatedAt > 0) return;
        if (!subRefreshing.compareAndSet(false, true)) return;
        try {
            final List<String> urls = subUrls;
            if (urls.isEmpty()) return;
            Map<String, List<String>> next = new HashMap<>();
            CompletionService<String> cs = new ExecutorCompletionService<>(subFetchPool);
            for (final String url : urls) {
                cs.submit(() -> NetUtils.fetchText(c, url, SUB_FETCH_TIMEOUT_MS));
            }
            long deadline = System.currentTimeMillis() + SUB_FETCH_TIMEOUT_MS + 300;
            long firstOkAt = 0;
            int done = 0;
            int ok = 0;
            while (done < urls.size()) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                if (firstOkAt > 0 && System.currentTimeMillis() - firstOkAt > 300) break;
                Future<String> f;
                try {
                    f = cs.poll(left, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (f == null) continue;
                done++;
                try {
                    String text = f.get();
                    if (text == null || text.trim().isEmpty()) continue;
                    int before = countHosts(next);
                    parseHosts(text, next, null);
                    if (countHosts(next) > before) {
                        ok++;
                        if (firstOkAt == 0) firstOkAt = System.currentTimeMillis();
                    }
                } catch (Exception ignored) {}
            }
            if (ok > 0) {
                subscribed = next;
                subUpdatedAt = System.currentTimeMillis();
                LogBus.log("订阅更新: " + ok + "/" + urls.size() + " 个源，映射 "
                        + next.size() + " 个域名 / " + countHosts(next) + " 个 IP");
            } else if (!urls.isEmpty()) {
                LogBus.log("订阅暂不可达（保留现有缓存）");
            }
        } finally {
            subRefreshing.set(false);
        }
    }

    private static int countHosts(Map<String, List<String>> m) {
        int count = 0;
        for (List<String> l : m.values()) count += l.size();
        return count;
    }

    List<String> getIps(String host, boolean syncAllowed) {
        State st = states.get(host);
        long now = System.currentTimeMillis();
        if (st != null && !st.ips.isEmpty()) {
            if (now - st.updatedAt >= STATE_TTL_MS) triggerAsync(host);
            return st.ips;
        }
        if (syncAllowed) return resolveNow(host, false);
        triggerAsync(host);
        return Collections.emptyList();
    }

    void triggerAsync(final String host) {
        if (host == null || host.isEmpty()) return;
        if (resolving.putIfAbsent(host, Boolean.TRUE) != null) return;
        bg.execute(() -> {
            try {
                resolveNow(host, true);
            } catch (Exception e) {
                LogBus.log("解析异常 " + host + ": " + e.getMessage());
            } finally {
                resolving.remove(host);
            }
        });
    }

    List<String> resolveNow(String host, boolean force) {
        return resolveNow(host, force, false);
    }

    private List<String> resolveNow(String host, boolean force, boolean waitProbe) {
        long startedAt = System.currentTimeMillis();
        State st = states.get(host);
        if (st == null) {
            st = new State();
            State prev = states.putIfAbsent(host, st);
            if (prev != null) st = prev;
        }
        long now = System.currentTimeMillis();
        if (!force && now - st.updatedAt < STATE_TTL_MS && !st.ips.isEmpty()) return st.ips;
        synchronized (st.lock) {
            now = System.currentTimeMillis();
            if (!force && now - st.updatedAt < STATE_TTL_MS && !st.ips.isEmpty()) return st.ips;
            Set<String> cands = new LinkedHashSet<>();
            addAll(cands, manual, host);
            Context c = appCtx;
            if (c != null) {
                List<String> dohIps = DohClient.resolve(c, host);
                cands.addAll(dohIps);
            }
            // 订阅可能刚在后台刷新完成，合并一次
            addAll(cands, subscribed, host);
            addAll(cands, seeds, host);
            List<String> raw = new ArrayList<>(cands);
            st.raw = raw;
            final long gen = ++st.gen;
            if (raw.isEmpty()) {
                st.ips = Collections.emptyList();
                st.updatedAt = System.currentTimeMillis();
                return st.ips;
            }
            if (waitProbe) {
                List<String> best = probeAll(raw, host);
                if (best.isEmpty()) best = raw;
                st.ips = Collections.unmodifiableList(best);
                st.updatedAt = System.currentTimeMillis();
                LogBus.log("优选 " + host + " → " + best.size() + "/" + raw.size() + " 个 IP 可用"
                        + (best.isEmpty() ? "（TLS 探测均失败，仍返回候选）" : "（首选 " + best.get(0) + "）")
                        + " 耗时 " + (System.currentTimeMillis() - startedAt) + "ms");
                return st.ips;
            }
            // 快速路径：先返回候选 IP，不阻塞浏览器 DNS；测速在后台完成后再替换优选列表
            st.ips = Collections.unmodifiableList(raw);
            st.updatedAt = System.currentTimeMillis();
            LogBus.log("解析 " + host + " → " + raw.size() + " 个候选（后台测速，耗时 "
                    + (System.currentTimeMillis() - startedAt) + "ms）");
            probeAsync(host, raw, gen);
            return st.ips;
        }
    }

    private void probeAsync(final String host, final List<String> raw, final long gen) {
        if (raw.isEmpty() || probing.putIfAbsent(host, Boolean.TRUE) != null) return;
        refinePool.execute(() -> {
            try {
                List<String> best = probeAll(raw, host);
                if (best.isEmpty()) best = raw;
                State st = states.get(host);
                if (st == null) return;
                synchronized (st.lock) {
                    if (st.gen != gen) return;
                    st.ips = Collections.unmodifiableList(best);
                    st.updatedAt = System.currentTimeMillis();
                }
                LogBus.log("测速完成 " + host + " → " + best.size() + "/" + raw.size()
                        + " 个可用（首选 " + best.get(0) + "）");
            } catch (Exception e) {
                LogBus.log("测速异常 " + host + ": " + e.getMessage());
            } finally {
                probing.remove(host);
            }
        });
    }

    private List<String> probeAll(List<String> ips, final String host) {
        List<String> list = new ArrayList<>(new LinkedHashSet<>(ips));
        if (list.isEmpty()) return Collections.emptyList();
        if (list.size() > MAX_PROBES) list = new ArrayList<>(list.subList(0, MAX_PROBES));
        List<Future<ProbeResult>> fs = new ArrayList<>();
        CompletionService<ProbeResult> cs = new ExecutorCompletionService<>(probePool);
        for (final String ip : list) {
            fs.add(cs.submit(() -> probe(ip, host)));
        }
        List<ProbeResult> ok = new ArrayList<>();
        long deadline = System.currentTimeMillis() + PROBE_HARD_TIMEOUT_MS;
        long firstOkAt = 0;
        int done = 0;
        while (done < fs.size()) {
            long now = System.currentTimeMillis();
            long left = deadline - now;
            if (left <= 0) break;
            if (firstOkAt > 0 && (now - firstOkAt >= PROBE_GRACE_MS || ok.size() >= PROBE_STOP_GOOD)) break;
            try {
                Future<ProbeResult> f = cs.poll(left, TimeUnit.MILLISECONDS);
                if (f == null) continue;
                done++;
                ProbeResult r = f.get();
                if (r != null && r.ms >= 0) {
                    ok.add(r);
                    if (firstOkAt == 0) firstOkAt = System.currentTimeMillis();
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            }
        }
        for (Future<ProbeResult> f : fs) f.cancel(true);
        Collections.sort(ok, new Comparator<ProbeResult>() {
            public int compare(ProbeResult a, ProbeResult b) {
                return Long.compare(a.ms, b.ms);
            }
        });
        List<String> out = new ArrayList<>();
        for (ProbeResult r : ok) out.add(r.ip);
        return out;
    }

    private ProbeResult probe(String ip, String host) {
        long t0 = System.nanoTime();
        Socket s = new Socket();
        try {
            VpnDnsService.protectSocket(s);
            s.connect(new InetSocketAddress(ip, 443), 700);
            s.setSoTimeout(700);
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(s, host, 443, true);
            SSLParameters p = ssl.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            p.setServerNames(Collections.singletonList(new SNIHostName(host)));
            ssl.setSSLParameters(p);
            ssl.setSoTimeout(700);
            ssl.startHandshake();
            long ms = (System.nanoTime() - t0) / 1000000L;
            try { ssl.close(); } catch (Exception ignored) {}
            return new ProbeResult(ip, ms);
        } catch (Exception e) {
            return new ProbeResult(ip, -1);
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** 供 NetUtils 拉取订阅源：目标域名走优选池，其它域名用 DoH。 */
    List<String> hostCandidates(Context c, String host) {
        if (appCtx == null) reloadConfig(c);
        host = host.toLowerCase();
        if (isTarget(host)) {
            List<String> l = getIps(host, true);
            if (!l.isEmpty()) return l;
        }
        Set<String> cands = new LinkedHashSet<>();
        addAll(cands, manual, host);
        addAll(cands, subscribed, host);
        addAll(cands, seeds, host);
        cands.addAll(DohClient.resolve(c, host));
        return new ArrayList<>(cands);
    }

    void bootstrapAsync(Context c) {
        reloadConfig(c);
        bg.execute(() -> {
            long t0 = System.currentTimeMillis();
            bg.submit(() -> {
                try {
                    refreshSubscriptions(false);
                } catch (Exception e) {
                    LogBus.log("订阅刷新异常: " + e.getMessage());
                }
            });
            List<Future<?>> fs = new ArrayList<>();
            for (final String d : PREFETCH) {
                fs.add(resolvePool.submit(() -> {
                    try {
                        resolveNow(d, false);
                    } catch (Exception e) {
                        LogBus.log("预解析失败 " + d + ": " + e.getMessage());
                    }
                }));
            }
            for (Future<?> f : fs) {
                try { f.get(); } catch (Exception ignored) {}
            }
            LogBus.log("启动预热完成（" + PREFETCH.length + " 个常用域名，耗时 "
                    + (System.currentTimeMillis() - t0) + "ms）");
        });
    }

    void refreshAllAsync(Context c) {
        reloadConfig(c);
        if (!refreshing.compareAndSet(false, true)) {
            LogBus.log("IP 池正在刷新中，请稍候…");
            return;
        }
        bg.execute(() -> {
            try {
                long t0 = System.currentTimeMillis();
                LogBus.log("开始强制刷新 IP 池…");
                bg.submit(() -> {
                    try {
                        refreshSubscriptions(true);
                    } catch (Exception e) {
                        LogBus.log("订阅刷新异常: " + e.getMessage());
                    }
                });
                Set<String> domains = new LinkedHashSet<>(Arrays.asList(PREFETCH));
                domains.addAll(states.keySet());
                List<Future<?>> fs = new ArrayList<>();
                for (final String d : domains) {
                    fs.add(resolvePool.submit(() -> {
                        try {
                            resolveNow(d, true, true);
                        } catch (Exception e) {
                            LogBus.log("刷新失败 " + d + ": " + e.getMessage());
                        }
                    }));
                }
                for (Future<?> f : fs) {
                    try { f.get(); } catch (Exception ignored) {}
                }
                LogBus.log("IP 池刷新完成，共 " + states.size() + " 个域名，耗时 "
                        + (System.currentTimeMillis() - t0) + "ms");
            } finally {
                refreshing.set(false);
            }
        });
    }

    String stats() {
        int ok = 0;
        for (State st : states.values()) if (!st.ips.isEmpty()) ok++;
        int subIps = 0;
        for (List<String> l : subscribed.values()) subIps += l.size();
        return "已缓存域名 " + states.size() + "（可用 " + ok + "）· 订阅映射 IP " + subIps;
    }
}
