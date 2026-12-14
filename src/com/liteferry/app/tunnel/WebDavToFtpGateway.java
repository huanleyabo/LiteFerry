package com.liteferry.app.tunnel;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量纯 Java「WebDAV → 本地 FTP」回环网关（监听 127.0.0.1:<port>）：
 * 让异地手机上的 MT 管理器免费版（仅开放 FTP）通过本机回环直连远程 Cloudflare 固定域名 WebDAV，
 * 彻底消除公网 TCP 免费节点断线与 FTP PASV 被动端口映射问题。
 */
public class WebDavToFtpGateway {

    public interface LogCallback {
        void onLog(String msg);
    }

    private static volatile WebDavToFtpGateway activeInstance = null;

    public static boolean isRunning() {
        WebDavToFtpGateway g = activeInstance;
        return g != null && g.running.get();
    }

    public static int getActivePort() {
        WebDavToFtpGateway g = activeInstance;
        return (g != null && g.running.get()) ? g.localPort : 0;
    }

    public static String getActiveRemoteUrl() {
        WebDavToFtpGateway g = activeInstance;
        return (g != null && g.running.get()) ? g.remoteBaseUrl : "";
    }

    public static synchronized void startGlobal(String remoteWebDavUrl, String user, String pass,
                                                int localPort, LogCallback cb) throws IOException {
        stopGlobal();
        WebDavToFtpGateway gw = new WebDavToFtpGateway(remoteWebDavUrl, user, pass, localPort, cb);
        gw.start();
        activeInstance = gw;
    }

    public static synchronized void stopGlobal() {
        WebDavToFtpGateway g = activeInstance;
        activeInstance = null;
        if (g != null) g.stop();
    }

    private final String remoteBaseUrl;
    private final String basicAuthHeader;
    private final int localPort;
    private final LogCallback logCb;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    private WebDavToFtpGateway(String remoteUrl, String user, String pass, int localPort, LogCallback cb) {
        String u = remoteUrl == null ? "" : remoteUrl.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            u = "https://" + u;
        }
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        this.remoteBaseUrl = u;
        if (user != null && !user.trim().isEmpty()) {
            String raw = user.trim() + ":" + (pass == null ? "" : pass);
            this.basicAuthHeader = "Basic " + Base64.encodeToString(raw.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        } else {
            this.basicAuthHeader = null;
        }
        this.localPort = localPort;
        this.logCb = cb;
    }

    private void log(String s) {
        if (logCb != null) logCb.onLog("[WebDAV→FTP] " + s);
    }

    private void start() throws IOException {
        if (!running.compareAndSet(false, true)) return;
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), localPort), 32);
        log("本地 FTP 网关已启动：ftp://127.0.0.1:" + localPort + " → " + remoteBaseUrl);
        pool.execute(() -> {
            while (running.get()) {
                try {
                    Socket client = serverSocket.accept();
                    pool.execute(() -> handleClient(client));
                } catch (IOException e) {
                    if (!running.get()) break;
                }
            }
        });
    }

    private void stop() {
        if (!running.compareAndSet(true, false)) return;
        try { if (serverSocket != null) serverSocket.close(); } catch (Throwable ignored) {}
        pool.shutdownNow();
        log("本地 FTP 网关已停止");
    }

    private void handleClient(Socket sock) {
        ServerSocket pasvServer = null;
        String cwd = "/";
        String renameFrom = null;
        try (Socket s = sock;
             BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {

            out.print("220 LiteFerry WebDAV-to-FTP Gateway Ready\r\n");
            out.flush();

            String line;
            while (running.get() && (line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                int sp = line.indexOf(' ');
                String cmd = (sp > 0 ? line.substring(0, sp) : line).toUpperCase(Locale.US);
                String arg = sp > 0 ? line.substring(sp + 1).trim() : "";

                if ("USER".equals(cmd)) {
                    out.print("331 User OK, send password\r\n");
                } else if ("PASS".equals(cmd)) {
                    out.print("230 Logged in\r\n");
                } else if ("SYST".equals(cmd)) {
                    out.print("215 UNIX Type: L8\r\n");
                } else if ("FEAT".equals(cmd)) {
                    out.print("211-Features:\r\n UTF8\r\n SIZE\r\n PASV\r\n EPSV\r\n211 End\r\n");
                } else if ("OPTS".equals(cmd) || "TYPE".equals(cmd) || "NOOP".equals(cmd)) {
                    out.print("200 OK\r\n");
                } else if ("PWD".equals(cmd) || "XPWD".equals(cmd)) {
                    out.print("257 \"" + cwd + "\" is current directory\r\n");
                } else if ("CWD".equals(cmd)) {
                    cwd = resolvePath(cwd, arg);
                    out.print("250 Directory changed to " + cwd + "\r\n");
                } else if ("CDUP".equals(cmd)) {
                    cwd = parentDir(cwd);
                    out.print("250 Directory changed to " + cwd + "\r\n");
                } else if ("PASV".equals(cmd)) {
                    if (pasvServer != null) { try { pasvServer.close(); } catch (Throwable ignored) {} }
                    pasvServer = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
                    int p = pasvServer.getLocalPort();
                    out.print("227 Entering Passive Mode (127,0,0,1," + (p >> 8) + "," + (p & 255) + ")\r\n");
                } else if ("EPSV".equals(cmd)) {
                    if (pasvServer != null) { try { pasvServer.close(); } catch (Throwable ignored) {} }
                    pasvServer = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
                    out.print("229 Entering Extended Passive Mode (|||" + pasvServer.getLocalPort() + "|)\r\n");
                } else if ("LIST".equals(cmd) || "NLST".equals(cmd)) {
                    if (pasvServer == null) {
                        out.print("425 Use PASV first\r\n");
                    } else {
                        String targetPath = (arg.isEmpty() || arg.startsWith("-")) ? cwd : resolvePath(cwd, arg);
                        out.print("150 Opening data connection for directory list\r\n");
                        out.flush();
                        try (Socket data = acceptPasv(pasvServer);
                             OutputStream dos = new BufferedOutputStream(data.getOutputStream())) {
                            List<DavItem> items = propfind(targetPath);
                            StringBuilder sb = new StringBuilder();
                            SimpleDateFormat df = new SimpleDateFormat("MMM dd HH:mm", Locale.US);
                            df.setTimeZone(TimeZone.getDefault());
                            String nowStr = df.format(new Date());
                            for (DavItem it : items) {
                                if ("NLST".equals(cmd)) {
                                    sb.append(it.name).append("\r\n");
                                } else {
                                    String perms = it.isDir ? "drwxr-xr-x" : "-rw-r--r--";
                                    sb.append(perms).append(" 1 user group ")
                                            .append(it.size).append(" ").append(nowStr).append(" ")
                                            .append(it.name).append("\r\n");
                                }
                            }
                            dos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                            dos.flush();
                            out.print("226 Transfer complete\r\n");
                        } catch (Exception e) {
                            log("列目录失败 " + targetPath + ": " + e.getMessage());
                            out.print("550 Failed to list directory\r\n");
                        }
                    }
                } else if ("RETR".equals(cmd)) {
                    if (pasvServer == null) {
                        out.print("425 Use PASV first\r\n");
                    } else {
                        String filePath = resolvePath(cwd, arg);
                        out.print("150 Opening binary data connection\r\n");
                        out.flush();
                        try (Socket data = acceptPasv(pasvServer);
                             OutputStream dos = new BufferedOutputStream(data.getOutputStream())) {
                            downloadFile(filePath, dos);
                            dos.flush();
                            out.print("226 Transfer complete\r\n");
                        } catch (Exception e) {
                            log("下载失败 " + filePath + ": " + e.getMessage());
                            out.print("550 Failed to retrieve file\r\n");
                        }
                    }
                } else if ("STOR".equals(cmd)) {
                    if (pasvServer == null) {
                        out.print("425 Use PASV first\r\n");
                    } else {
                        String filePath = resolvePath(cwd, arg);
                        out.print("150 Opening binary data connection for upload\r\n");
                        out.flush();
                        try (Socket data = acceptPasv(pasvServer);
                             InputStream dis = new BufferedInputStream(data.getInputStream())) {
                            uploadFile(filePath, dis);
                            out.print("226 Upload complete\r\n");
                        } catch (Exception e) {
                            log("上传失败 " + filePath + ": " + e.getMessage());
                            out.print("550 Failed to store file\r\n");
                        }
                    }
                } else if ("SIZE".equals(cmd)) {
                    long sz = headSize(resolvePath(cwd, arg));
                    if (sz >= 0) out.print("213 " + sz + "\r\n");
                    else out.print("550 File not found\r\n");
                } else if ("MKD".equals(cmd) || "XMKD".equals(cmd)) {
                    String dirPath = resolvePath(cwd, arg);
                    if (simpleDavRequest("MKCOL", dirPath, null) < 300) {
                        out.print("257 \"" + dirPath + "\" created\r\n");
                    } else {
                        out.print("550 Failed to create directory\r\n");
                    }
                } else if ("DELE".equals(cmd) || "RMD".equals(cmd) || "XRMD".equals(cmd)) {
                    String target = resolvePath(cwd, arg);
                    if (simpleDavRequest("DELETE", target, null) < 300) {
                        out.print("250 Deleted\r\n");
                    } else {
                        out.print("550 Delete failed\r\n");
                    }
                } else if ("RNFR".equals(cmd)) {
                    renameFrom = resolvePath(cwd, arg);
                    out.print("350 Ready for destination name\r\n");
                } else if ("RNTO".equals(cmd)) {
                    if (renameFrom == null) {
                        out.print("503 Bad sequence\r\n");
                    } else {
                        String dst = resolvePath(cwd, arg);
                        int code = simpleDavRequest("MOVE", renameFrom, buildRemoteUrl(dst));
                        renameFrom = null;
                        out.print(code < 300 ? "250 Renamed\r\n" : "550 Rename failed\r\n");
                    }
                } else if ("QUIT".equals(cmd)) {
                    out.print("221 Goodbye\r\n");
                    out.flush();
                    break;
                } else {
                    out.print("502 Command not implemented: " + cmd + "\r\n");
                }
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            if (pasvServer != null) { try { pasvServer.close(); } catch (Throwable ignored) {} }
        }
    }

    private Socket acceptPasv(ServerSocket pasv) throws IOException {
        pasv.setSoTimeout(15000);
        return pasv.accept();
    }

    private String resolvePath(String cwd, String arg) {
        if (arg == null || arg.isEmpty() || ".".equals(arg)) return cwd;
        if ("..".equals(arg)) return parentDir(cwd);
        String combined = arg.startsWith("/") ? arg : (cwd.endsWith("/") ? cwd + arg : cwd + "/" + arg);
        String[] parts = combined.split("/");
        List<String> stack = new ArrayList<>();
        for (String p : parts) {
            if (p.isEmpty() || ".".equals(p)) continue;
            if ("..".equals(p)) {
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
            } else {
                stack.add(p);
            }
        }
        StringBuilder sb = new StringBuilder("/");
        for (int i = 0; i < stack.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(stack.get(i));
        }
        return sb.toString();
    }

    private String parentDir(String path) {
        if (path == null || path.length() <= 1) return "/";
        int idx = path.lastIndexOf('/');
        return idx <= 0 ? "/" : path.substring(0, idx);
    }

    private String buildRemoteUrl(String path) {
        if (path == null || "/".equals(path)) return remoteBaseUrl + "/";
        String[] parts = path.split("/");
        StringBuilder sb = new StringBuilder(remoteBaseUrl);
        for (String p : parts) {
            if (p.isEmpty()) continue;
            try {
                sb.append('/').append(URLEncoder.encode(p, "UTF-8").replace("+", "%20"));
            } catch (Exception e) {
                sb.append('/').append(p);
            }
        }
        return sb.toString();
    }

    private HttpURLConnection openConn(String urlStr, String method) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestMethod(method);
        if (basicAuthHeader != null) {
            conn.setRequestProperty("Authorization", basicAuthHeader);
        }
        return conn;
    }

    private int simpleDavRequest(String method, String path, String destinationUrl) {
        HttpURLConnection conn = null;
        try {
            conn = openConn(buildRemoteUrl(path), method);
            if (destinationUrl != null) {
                conn.setRequestProperty("Destination", destinationUrl);
                conn.setRequestProperty("Overwrite", "T");
            }
            return conn.getResponseCode();
        } catch (Exception e) {
            return 500;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private long headSize(String path) {
        HttpURLConnection conn = null;
        try {
            conn = openConn(buildRemoteUrl(path), "HEAD");
            if (conn.getResponseCode() < 300) {
                return conn.getContentLengthLong();
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return -1;
    }

    private void downloadFile(String path, OutputStream out) throws IOException {
        HttpURLConnection conn = openConn(buildRemoteUrl(path), "GET");
        try {
            int code = conn.getResponseCode();
            if (code >= 300) throw new IOException("HTTP " + code);
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            }
        } finally {
            conn.disconnect();
        }
    }

    private void uploadFile(String path, InputStream in) throws IOException {
        HttpURLConnection conn = openConn(buildRemoteUrl(path), "PUT");
        try {
            conn.setDoOutput(true);
            conn.setChunkedStreamingMode(32768);
            try (OutputStream os = conn.getOutputStream()) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
            }
            int code = conn.getResponseCode();
            if (code >= 300) throw new IOException("HTTP " + code);
        } finally {
            conn.disconnect();
        }
    }

    private static class DavItem {
        final String name;
        final boolean isDir;
        final long size;
        DavItem(String name, boolean isDir, long size) {
            this.name = name;
            this.isDir = isDir;
            this.size = size;
        }
    }

    private List<DavItem> propfind(String dirPath) throws IOException {
        String urlStr = buildRemoteUrl(dirPath);
        if (!urlStr.endsWith("/")) urlStr += "/";
        HttpURLConnection conn = openConn(urlStr, "PROPFIND");
        try {
            conn.setRequestProperty("Depth", "1");
            conn.setRequestProperty("Content-Type", "application/xml; charset=utf-8");
            conn.setDoOutput(true);
            byte[] body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>"
                    .getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) { os.write(body); }
            int code = conn.getResponseCode();
            if (code >= 300) throw new IOException("PROPFIND HTTP " + code);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
            }
            return parsePropfindXml(baos.toString("UTF-8"), urlStr);
        } finally {
            conn.disconnect();
        }
    }

    private List<DavItem> parsePropfindXml(String xml, String reqUrl) {
        List<DavItem> list = new ArrayList<>();
        String basePath = "";
        try { basePath = new URL(reqUrl).getPath(); } catch (Exception ignored) {}
        while (basePath.endsWith("/") && basePath.length() > 1) basePath = basePath.substring(0, basePath.length() - 1);

        Pattern respPat = Pattern.compile("<(?:[a-zA-Z0-9_]+:)?response\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_]+:)?response>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Pattern hrefPat = Pattern.compile("<(?:[a-zA-Z0-9_]+:)?href\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_]+:)?href>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Pattern colPat = Pattern.compile("<(?:[a-zA-Z0-9_]+:)?collection\\b", Pattern.CASE_INSENSITIVE);
        Pattern lenPat = Pattern.compile("<(?:[a-zA-Z0-9_]+:)?getcontentlength\\b[^>]*>(\\d+)</", Pattern.CASE_INSENSITIVE);

        Matcher m = respPat.matcher(xml);
        while (m.find()) {
            String block = m.group(1);
            Matcher hm = hrefPat.matcher(block);
            if (!hm.find()) continue;
            String href = hm.group(1).trim();
            if (href.startsWith("http://") || href.startsWith("https://")) {
                try { href = new URL(href).getPath(); } catch (Exception ignored) {}
            }
            boolean isDir = colPat.matcher(block).find() || href.endsWith("/");
            String cleanHref = href;
            while (cleanHref.endsWith("/") && cleanHref.length() > 1) cleanHref = cleanHref.substring(0, cleanHref.length() - 1);
            if (cleanHref.equals(basePath) || cleanHref.isEmpty() || "/".equals(cleanHref)) continue;

            int slash = cleanHref.lastIndexOf('/');
            String rawName = slash >= 0 ? cleanHref.substring(slash + 1) : cleanHref;
            String name;
            try { name = URLDecoder.decode(rawName, "UTF-8"); } catch (Exception e) { name = rawName; }
            if (name.isEmpty()) continue;

            long size = 0;
            Matcher lm = lenPat.matcher(block);
            if (lm.find()) {
                try { size = Long.parseLong(lm.group(1)); } catch (Exception ignored) {}
            }
            list.add(new DavItem(name, isDir, size));
        }
        return list;
    }
}
