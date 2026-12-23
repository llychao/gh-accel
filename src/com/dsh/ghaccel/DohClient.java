package com.dsh.ghaccel;

import android.content.Context;

import java.io.ByteArrayOutputStream;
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
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** 直连 IP + SNI 的 DoH(DNS over HTTPS) 客户端，避免依赖系统 DNS。 */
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
        final Set<String> ips = new LinkedHashSet<>();
        if (servers == null || servers.isEmpty()) return new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(servers.size(), 4));
        CompletionService<List<String>> cs = new ExecutorCompletionService<>(pool);
        for (final Server s : servers) {
            cs.submit(() -> {
                try {
                    return queryServer(s, domain, 1);
                } catch (Exception e) {
                    return Collections.<String>emptyList();
                }
            });
        }
        long deadline = System.currentTimeMillis() + 2800;
        long firstAt = 0;
        int done = 0;
        while (done < servers.size()) {
            long now = System.currentTimeMillis();
            if (now >= deadline) break;
            // 拿到第一个有效结果后最多再等 500ms，避免被不可达的 DoH 拖慢
            if (!ips.isEmpty() && firstAt > 0 && now - firstAt > 500) break;
            Future<List<String>> f;
            try {
                f = cs.poll(Math.min(500, deadline - now), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (f == null) continue;
            done++;
            try {
                List<String> r = f.get();
                if (r != null && !r.isEmpty()) {
                    ips.addAll(r);
                    if (firstAt == 0) firstAt = System.currentTimeMillis();
                }
            } catch (Exception ignored) {}
        }
        pool.shutdownNow();
        return new ArrayList<>(ips);
    }

    private static List<String> queryServer(Server s, String domain, int qtype) throws Exception {
        byte[] q = buildQuery(domain, qtype);
        byte[] resp = post(s, q);
        if (resp.length < 12) return Collections.emptyList();
        int rcode = resp[3] & 0x0f;
        if (rcode != 0) return Collections.emptyList();
        return parseAddresses(resp, qtype);
    }

    private static byte[] post(Server s, byte[] body) throws Exception {
        Socket raw = new Socket();
        VpnDnsService.protectSocket(raw);
        try {
            raw.connect(new InetSocketAddress(s.ip, 443), 1500);
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, s.host, 443, true);
            try {
                SSLParameters p = ssl.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");
                p.setServerNames(Collections.singletonList(new SNIHostName(s.host)));
                ssl.setSSLParameters(p);
                ssl.setSoTimeout(2500);
                ssl.startHandshake();
                OutputStream os = ssl.getOutputStream();
                String head = "POST " + s.path + " HTTP/1.1\r\n" +
                        "Host: " + s.host + "\r\n" +
                        "Content-Type: application/dns-message\r\n" +
                        "Accept: application/dns-message\r\n" +
                        "Content-Length: " + body.length + "\r\n" +
                        "Connection: close\r\n\r\n";
                os.write(head.getBytes(StandardCharsets.US_ASCII));
                os.write(body);
                os.flush();
                InputStream is = ssl.getInputStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) {
                    baos.write(buf, 0, n);
                    if (baos.size() > 65536) break;
                }
                byte[] all = baos.toByteArray();
                int idx = -1;
                for (int i = 0; i + 3 < all.length; i++) {
                    if (all[i] == '\r' && all[i + 1] == '\n' && all[i + 2] == '\r' && all[i + 3] == '\n') {
                        idx = i;
                        break;
                    }
                }
                if (idx < 0) throw new Exception("DoH 响应格式错误");
                String headText = new String(all, 0, idx, StandardCharsets.US_ASCII);
                if (!headText.startsWith("HTTP/1.") || headText.indexOf(" 200") < 0) {
                    throw new Exception("DoH HTTP " + headText.split("\\r\\n")[0]);
                }
                return Arrays.copyOfRange(all, idx + 4, all.length);
            } finally {
                try { ssl.close(); } catch (Exception ignored) {}
            }
        } finally {
            try { raw.close(); } catch (Exception ignored) {}
        }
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
