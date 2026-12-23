package com.dsh.ghaccel;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** 轻量 HTTPS/HTTP 拉取：先 DoH 解析并直连 IP + SNI，避免依赖被污染的系统 DNS。 */
final class NetUtils {
    private NetUtils() {}

    static final class Resp {
        int status;
        String location;
        String body;
    }

    static String fetchText(Context c, String url) {
        return fetchText(c, url, 8000);
    }

    static String fetchText(Context c, String url, long timeoutMs) {
        try {
            long deadline = System.currentTimeMillis() + timeoutMs;
            Resp r = fetch(c, url, 0, deadline);
            return r.body;
        } catch (Exception e) {
            LogBus.log("拉取失败 " + url + ": " + e.getMessage());
            return null;
        }
    }

    private static Resp fetch(Context c, String url, int depth, long deadline) throws Exception {
        if (depth > 4) throw new Exception("重定向过多");
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) throw new Exception("拉取超时");
        URL u = new URL(url);
        String host = u.getHost();
        boolean tls = "https".equalsIgnoreCase(u.getProtocol());
        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
        String path = u.getFile();
        if (path == null || path.isEmpty()) path = "/";
        List<String> ips = IpPool.INSTANCE.hostCandidates(c, host);
        if (ips.isEmpty()) throw new Exception("无法解析 " + host);
        Exception last = null;
        int tries = Math.min(ips.size(), 3);
        for (int i = 0; i < tries; i++) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 50) break;
            try {
                Resp r = request(ips.get(i), host, port, tls, path, remain);
                if (r.status >= 300 && r.status < 400 && r.location != null) {
                    URL next = new URL(u, r.location);
                    return fetch(c, next.toString(), depth + 1, deadline);
                }
                if (r.status >= 200 && r.status < 300) return r;
                throw new Exception("HTTP " + r.status);
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new Exception("连接失败");
    }

    private static Resp request(String ip, String host, int port, boolean tls, String path, long timeoutMs) throws Exception {
        int timeout = (int) Math.max(200, Math.min(4000, timeoutMs));
        Socket raw = new Socket();
        VpnDnsService.protectSocket(raw);
        try {
            raw.connect(new InetSocketAddress(ip, port), timeout);
            raw.setSoTimeout(timeout);
            Socket sock = raw;
            if (tls) {
                SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(raw, host, port, true);
                SSLParameters p = ssl.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");
                p.setServerNames(Collections.singletonList(new SNIHostName(host)));
                ssl.setSSLParameters(p);
                ssl.setSoTimeout(timeout);
                ssl.startHandshake();
                sock = ssl;
            }
            OutputStream os = sock.getOutputStream();
            String req = "GET " + path + " HTTP/1.1\r\n" +
                    "Host: " + host + "\r\n" +
                    "User-Agent: GitHubAccel/1.0\r\n" +
                    "Accept: */*\r\n" +
                    "Connection: close\r\n\r\n";
            os.write(req.getBytes(StandardCharsets.US_ASCII));
            os.flush();
            InputStream is = sock.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                baos.write(buf, 0, n);
                if (baos.size() > 4 * 1024 * 1024) break;
            }
            try { sock.close(); } catch (Exception ignored) {}
            byte[] all = baos.toByteArray();
            int idx = -1;
            for (int i = 0; i + 3 < all.length; i++) {
                if (all[i] == '\r' && all[i + 1] == '\n' && all[i + 2] == '\r' && all[i + 3] == '\n') {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) throw new Exception("响应格式错误");
            String head = new String(all, 0, idx, StandardCharsets.ISO_8859_1);
            String[] lines = head.split("\\r\\n");
            String[] st = lines[0].split(" ");
            if (st.length < 2) throw new Exception("状态行错误");
            Resp r = new Resp();
            try { r.status = Integer.parseInt(st[1]); } catch (Exception e) { throw new Exception("状态码错误"); }
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0) continue;
                String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.US);
                String v = lines[i].substring(colon + 1).trim();
                if (k.equals("location")) r.location = v;
            }
            r.body = new String(all, idx + 4, all.length - (idx + 4), StandardCharsets.UTF_8);
            return r;
        } finally {
            try { raw.close(); } catch (Exception ignored) {}
        }
    }
}
