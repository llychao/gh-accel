package com.dsh.ghaccel;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 直连 IP + SNI 的 DoH(DNS over HTTPS) 客户端，避免依赖系统 DNS。
 * 性能优化：
 * - 每个 DoH 服务器单线程 + 长连接(keep-alive)，省掉重复 TLS 握手；
 * - 同一域名的并发解析合并为一次请求；
 * - 成功结果短时缓存(120s)；
 * - 任一服务器返回即结束等待，不再额外空等。
 */
final class DohClient {
    static final class Server {
        final String host;
        final String ip;
        final String path;

        Server(String host, String ip, String path) {
            this.host = host;
            this.ip = ip;
            this.path = path;
        }
    }

    private static final long CACHE_TTL_MS = 120_000L;
    private static final int CACHE_MAX = 512;
    private static final long RESOLVE_WAIT_MS = 2500;

    private static final class CacheEntry {
        final List<String> ips;
        final long at;

        CacheEntry(List<String> ips, long at) {
            this.ips = ips;
            this.at = at;
        }
    }

    private static final class InFlight {
        final CompletableFuture<List<String>> future = new CompletableFuture<>();
    }

    private static final class Conn {
        SSLSocket ssl;
        InputStream in;
        OutputStream out;
        byte[] extra = new byte[0];
    }

    private static final ConcurrentHashMap<String, CacheEntry> CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, InFlight> INFLIGHT = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, ExecutorService> SERVER_POOLS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Conn> CONNS = new ConcurrentHashMap<>();
    private static final AtomicInteger THREAD_ID = new AtomicInteger(1);

    private DohClient() {}

    static List<Server> parseServers(String text) {
        List<Server> out = new ArrayList<>();
        if (text == null) return out;
        for (String line : text.split("\\r?\\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            if (p.length < 2) continue;
            String host = p[0];
            String ip = p[1];
            String path = p.length >= 3 ? p[2] : "/dns-query";
            if (!path.startsWith("/")) path = "/" + path;
            out.add(new Server(host, ip, path));
        }
        return out;
    }

    static List<Server> servers(Context c) {
        return parseServers(Prefs.get(c, Prefs.K_DOH, Prefs.DEFAULT_DOH));
    }

    static byte[] buildQuery(String name, int qtype) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int id = (int) (System.nanoTime() & 0xffff);
        out.write((id >> 8) & 0xff);
        out.write(id & 0xff);
        out.write(0x01); // RD
        out.write(0x00);
        out.write(0x00); out.write(0x01); // QDCOUNT=1
        out.write(0x00); out.write(0x00);
        out.write(0x00); out.write(0x00);
        out.write(0x00); out.write(0x00);
        for (String label : name.split("\\.")) {
            if (label.isEmpty()) continue;
            byte[] b = label.getBytes(StandardCharsets.US_ASCII);
            out.write(b.length & 0xff);
            out.write(b, 0, b.length);
        }
        out.write(0);
        out.write((qtype >> 8) & 0xff);
        out.write(qtype & 0xff);
        out.write(0x00); out.write(0x01); // IN
        return out.toByteArray();
    }

    static List<String> resolve(Context c, String domain) {
        return resolve(domain, servers(c));
    }

    static List<String> resolve(String domain, List<Server> servers) {
        if (servers == null || servers.isEmpty()) return Collections.emptyList();
        String key = cacheKey(domain, servers);
        CacheEntry ce = CACHE.get(key);
        if (ce != null && !ce.ips.isEmpty() && System.currentTimeMillis() - ce.at < CACHE_TTL_MS) {
            return ce.ips;
        }
        InFlight cur = new InFlight();
        InFlight prev = INFLIGHT.putIfAbsent(key, cur);
        if (prev != null) {
            // 同一域名已有解析在途，直接等它的结果
            try {
                return prev.future.get(RESOLVE_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                return Collections.emptyList();
            }
        }
        try {
            List<String> r = race(domain, servers);
            if (!r.isEmpty()) {
                if (CACHE.size() > CACHE_MAX) CACHE.clear();
                CACHE.put(key, new CacheEntry(Collections.unmodifiableList(r), System.currentTimeMillis()));
            }
            cur.future.complete(r);
            return r;
        } finally {
            INFLIGHT.remove(key, cur);
        }
    }

    private static String cacheKey(String domain, List<Server> servers) {
        StringBuilder sb = new StringBuilder(domain);
        for (Server s : servers) {
            sb.append('|').append(s.host).append('@').append(s.ip).append(s.path);
        }
        return sb.toString();
    }

    /** 并发请求所有服务器，任一返回非空结果立即结束。 */
    private static List<String> race(String domain, List<Server> servers) {
        final Set<String> ips = new LinkedHashSet<>();
        final CompletableFuture<List<String>> first = new CompletableFuture<>();
        final AtomicInteger remaining = new AtomicInteger(servers.size());
        for (final Server s : servers) {
            try {
                serverPool(s).execute(() -> {
                    try {
                        List<String> r = queryServer(s, domain, 1);
                        if (r != null && !r.isEmpty()) {
                            synchronized (ips) {
                                boolean wasEmpty = ips.isEmpty();
                                ips.addAll(r);
                                if (wasEmpty) first.complete(Collections.unmodifiableList(new ArrayList<>(ips)));
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (remaining.decrementAndGet() == 0 && !first.isDone()) {
                            synchronized (ips) {
                                first.complete(Collections.unmodifiableList(new ArrayList<>(ips)));
                            }
                        }
                    }
                });
            } catch (Exception e) {
                if (remaining.decrementAndGet() == 0 && !first.isDone()) {
                    first.complete(Collections.emptyList());
                }
            }
        }
        try {
            return first.get(RESOLVE_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            synchronized (ips) {
                return new ArrayList<>(ips);
            }
        }
    }

    private static ExecutorService serverPool(final Server s) {
        final String key = s.host + "@" + s.ip + ":" + s.path;
        ExecutorService ex = SERVER_POOLS.get(key);
        if (ex != null) return ex;
        ExecutorService created = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "doh-" + THREAD_ID.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        ExecutorService prev = SERVER_POOLS.putIfAbsent(key, created);
        if (prev != null) {
            created.shutdownNow();
            return prev;
        }
        return created;
    }

    private static List<String> queryServer(Server s, String domain, int qtype) throws Exception {
        byte[] q = buildQuery(domain, qtype);
        byte[] resp = post(s, q);
        if (resp.length < 12) return Collections.emptyList();
        int rcode = resp[3] & 0x0f;
        if (rcode != 0) return Collections.emptyList();
        return parseAddresses(resp, qtype);
    }

    private static String connKey(Server s) {
        return s.host + "@" + s.ip + ":" + s.path;
    }

    private static Conn openConn(Server s) throws Exception {
        Socket raw = new Socket();
        VpnDnsService.protectSocket(raw);
        raw.connect(new InetSocketAddress(s.ip, 443), 1500);
        SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                .createSocket(raw, s.host, 443, true);
        SSLParameters p = ssl.getSSLParameters();
        p.setEndpointIdentificationAlgorithm("HTTPS");
        p.setServerNames(Collections.singletonList(new SNIHostName(s.host)));
        ssl.setSSLParameters(p);
        ssl.setSoTimeout(2000);
        ssl.startHandshake();
        Conn c = new Conn();
        c.ssl = ssl;
        c.in = ssl.getInputStream();
        c.out = ssl.getOutputStream();
        return c;
    }

    private static void closeConn(String key, Conn c) {
        if (c != null) {
            try { c.ssl.close(); } catch (Exception ignored) {}
        }
        CONNS.remove(key, c);
    }

    private static byte[] post(Server s, byte[] body) throws Exception {
        String key = connKey(s);
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            Conn c = CONNS.get(key);
            try {
                if (c == null) {
                    c = openConn(s);
                    CONNS.put(key, c);
                }
                return exchange(c, s, body);
            } catch (Exception e) {
                last = e;
                closeConn(key, c);
            }
        }
        throw last != null ? last : new Exception("DoH 请求失败");
    }

    private static byte[] exchange(Conn c, Server s, byte[] body) throws Exception {
        String head = "POST " + s.path + " HTTP/1.1\r\n" +
                "Host: " + s.host + "\r\n" +
                "Content-Type: application/dns-message\r\n" +
                "Accept: application/dns-message\r\n" +
                "Content-Length: " + body.length + "\r\n" +
                "Connection: keep-alive\r\n\r\n";
        c.out.write(head.getBytes(StandardCharsets.US_ASCII));
        c.out.write(body);
        c.out.flush();
        String respHead = readHead(c);
        int bodyStart = respHead.indexOf(0);
        String headText = respHead.substring(0, bodyStart);
        if (!headText.startsWith("HTTP/1.") || headText.indexOf(" 200") < 0) {
            throw new Exception("DoH HTTP " + headText.split("\\r\\n")[0]);
        }
        int contentLength = -1;
        boolean close = false;
        String[] lines = headText.split("\\r\\n");
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.US);
            String v = lines[i].substring(colon + 1).trim();
            if (k.equals("content-length")) {
                try { contentLength = Integer.parseInt(v); } catch (Exception ignored) {}
            } else if (k.equals("connection") && v.equalsIgnoreCase("close")) {
                close = true;
            }
        }
        byte[] resp;
        if (contentLength >= 0) {
            resp = readExactly(c, contentLength);
        } else {
            resp = readToEof(c);
            close = true;
        }
        if (close) closeConn(connKey(s), c);
        return resp;
    }

    /** 读响应头：返回值把 \r\n\r\n 替换为单个 \0 作为分隔。 */
    private static String readHead(Conn c) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (c.extra.length > 0) {
            baos.write(c.extra);
            c.extra = new byte[0];
        }
        byte[] buf = new byte[4096];
        while (true) {
            byte[] arr = baos.toByteArray();
            for (int i = 0; i + 3 < arr.length; i++) {
                if (arr[i] == '\r' && arr[i + 1] == '\n' && arr[i + 2] == '\r' && arr[i + 3] == '\n') {
                    String head = new String(arr, 0, i, StandardCharsets.ISO_8859_1);
                    c.extra = Arrays.copyOfRange(arr, i + 4, arr.length);
                    return head + '\0';
                }
            }
            if (baos.size() > 65536) throw new Exception("DoH 响应头过大");
            int n = c.in.read(buf);
            if (n <= 0) throw new EOFException("DoH 连接已关闭");
            baos.write(buf, 0, n);
        }
    }

    private static byte[] readExactly(Conn c, int len) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream(Math.max(16, len));
        if (c.extra.length > 0) {
            int take = Math.min(len, c.extra.length);
            b.write(c.extra, 0, take);
            c.extra = (take == c.extra.length) ? new byte[0] : Arrays.copyOfRange(c.extra, take, c.extra.length);
        }
        byte[] buf = new byte[4096];
        while (b.size() < len) {
            int want = Math.min(buf.length, len - b.size());
            int n = c.in.read(buf, 0, want);
            if (n <= 0) throw new EOFException("DoH 响应不完整");
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }

    private static byte[] readToEof(Conn c) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        if (c.extra.length > 0) {
            b.write(c.extra);
            c.extra = new byte[0];
        }
        byte[] buf = new byte[4096];
        int n;
        while ((n = c.in.read(buf)) > 0) {
            b.write(buf, 0, n);
            if (b.size() > 65536) break;
        }
        return b.toByteArray();
    }

    private static List<String> parseAddresses(byte[] msg, int qtype) {
        List<String> out = new ArrayList<>();
        int qd = u16(msg, 4);
        int an = u16(msg, 6);
        int off = 12;
        for (int i = 0; i < qd; i++) {
            off = skipName(msg, off) + 4;
            if (off > msg.length) return out;
        }
        for (int i = 0; i < an; i++) {
            off = skipName(msg, off);
            if (off + 10 > msg.length) break;
            int type = u16(msg, off);
            int rdlen = u16(msg, off + 8);
            off += 10;
            if (off + rdlen > msg.length) break;
            if (type == 1 && rdlen == 4 && qtype == 1) {
                out.add((msg[off] & 0xff) + "." + (msg[off + 1] & 0xff) + "."
                        + (msg[off + 2] & 0xff) + "." + (msg[off + 3] & 0xff));
            }
            off += rdlen;
        }
        return out;
    }

    static int u16(byte[] b, int off) {
        return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    static int skipName(byte[] m, int off) {
        int len = m.length;
        int guard = 0;
        while (off < len && guard++ < 256) {
            int l = m[off] & 0xff;
            if (l == 0) return off + 1;
            if ((l & 0xc0) == 0xc0) return off + 2;
            off += 1 + l;
        }
        return len;
    }

    static String readName(byte[] m, int off) {
        StringBuilder sb = new StringBuilder();
        int len = m.length;
        int guard = 0;
        int jumped = -1;
        while (off < len && guard++ < 256) {
            int l = m[off] & 0xff;
            if (l == 0) break;
            if ((l & 0xc0) == 0xc0) {
                if (off + 1 >= len) break;
                int ptr = ((l & 0x3f) << 8) | (m[off + 1] & 0xff);
                if (jumped < 0) jumped = off + 2;
                off = ptr;
                continue;
            }
            if (off + 1 + l > len) break;
            if (sb.length() > 0) sb.append('.');
            sb.append(new String(m, off + 1, l, StandardCharsets.US_ASCII));
            off += 1 + l;
        }
        return sb.toString().toLowerCase(Locale.US);
    }
}
