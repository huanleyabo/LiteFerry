package com.liteferry.app.nas;

import com.liteferry.app.R;

import android.content.Context;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Enumeration;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public class FtpNasServer {

    private final Context appContext;
    private final int port;
    private final File rootDir;
    private final boolean authEnabled;
    private final String username;
    private final String password;
    private final boolean readOnly;
    private final boolean implicitTls;
    private final boolean allowExplicitTls;
    private final String label;

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private SSLContext sslContext;
    private volatile boolean running = false;

    public FtpNasServer(Context ctx, int port, File rootDir, boolean authEnabled, String username, String password,
                        boolean readOnly, boolean implicitTls, boolean allowExplicitTls) {
        this.appContext = ctx.getApplicationContext();
        this.port = port;
        this.rootDir = rootDir;
        this.authEnabled = authEnabled;
        this.username = username != null ? username : "admin";
        this.password = password != null ? password : "";
        this.readOnly = readOnly;
        this.implicitTls = implicitTls;
        this.allowExplicitTls = allowExplicitTls;
        this.label = implicitTls ? "FTPS" : "FTP";
    }

    private SSLContext getSslContext() throws Exception {
        if (sslContext != null) return sslContext;
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream is = appContext.getResources().openRawResource(R.raw.nas_tls)) {
            ks.load(is, "pocketnas".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "pocketnas".toCharArray());
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), null, null);
        sslContext = sc;
        return sc;
    }

    public void start() throws Exception {
        if (!rootDir.exists()) rootDir.mkdirs();
        if (implicitTls) {
            SSLContext sc = getSslContext();
            SSLServerSocket sss = (SSLServerSocket) sc.getServerSocketFactory().createServerSocket(port);
            serverSocket = sss;
        } else {
            serverSocket = new ServerSocket(port);
        }
        running = true;
        executor = Executors.newCachedThreadPool();
        NasService.addLog(label + " 服务已启动，端口: " + port + (allowExplicitTls && !implicitTls ? " (支持 AUTH TLS)" : ""));

        Thread t = new Thread(() -> {
            while (running && !serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    executor.execute(() -> handleSession(client));
                } catch (IOException e) {
                    if (running) NasService.addLog(label + " 接收异常: " + e.getMessage());
                }
            }
        }, label + "-Accept");
        t.start();
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        if (executor != null) executor.shutdownNow();
        NasService.addLog(label + " 服务已停止");
    }

    private void handleSession(Socket socket) {
        ServerSocket pasvSocket = null;
        try {
            socket.setSoTimeout(300000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));

            send(writer, "220 PocketNAS " + label + " Server Ready");

            boolean loggedIn = !authEnabled;
            String pendingUser = "";
            String cwd = "/";
            long restartOffset = 0;
            File renameFrom = null;
            boolean protectData = implicitTls;

            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                int sp = line.indexOf(' ');
                String cmd = (sp > 0 ? line.substring(0, sp) : line).toUpperCase(Locale.US);
                String arg = sp > 0 ? line.substring(sp + 1).trim() : "";

                if ("QUIT".equals(cmd)) {
                    send(writer, "221 Goodbye");
                    break;
                } else if ("AUTH".equals(cmd)) {
                    if (!allowExplicitTls) {
                        send(writer, "502 AUTH TLS not enabled");
                        continue;
                    }
                    if ("TLS".equalsIgnoreCase(arg) || "SSL".equalsIgnoreCase(arg)) {
                        try {
                            send(writer, "234 Proceed with negotiation");
                            SSLSocketFactory ssf = getSslContext().getSocketFactory();
                            SSLSocket sslSock = (SSLSocket) ssf.createSocket(
                                    socket, socket.getInetAddress().getHostAddress(), socket.getPort(), true);
                            sslSock.setUseClientMode(false);
                            sslSock.startHandshake();
                            socket = sslSock;
                            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                            writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                        } catch (Exception e) {
                            NasService.addLog("FTPS 握手失败: " + e.getMessage());
                            break;
                        }
                    } else {
                        send(writer, "504 Unsupported AUTH type");
                    }
                    continue;
                } else if ("PBSZ".equals(cmd)) {
                    send(writer, "200 PBSZ=0");
                    continue;
                } else if ("PROT".equals(cmd)) {
                    if ("P".equalsIgnoreCase(arg)) {
                        protectData = true;
                        send(writer, "200 Protection level set to Private");
                    } else if ("C".equalsIgnoreCase(arg)) {
                        protectData = false;
                        send(writer, "200 Protection level set to Clear");
                    } else {
                        send(writer, "536 Unsupported PROT level");
                    }
                    continue;
                } else if ("USER".equals(cmd)) {
                    pendingUser = arg;
                    if (!authEnabled) {
                        loggedIn = true;
                        send(writer, "230 Logged in");
                    } else {
                        send(writer, "331 Password required");
                    }
                    continue;
                } else if ("PASS".equals(cmd)) {
                    if (!authEnabled || (username.equals(pendingUser) && password.equals(arg))) {
                        loggedIn = true;
                        send(writer, "230 User logged in");
                    } else {
                        send(writer, "530 Login incorrect");
                    }
                    continue;
                } else if ("SYST".equals(cmd)) {
                    send(writer, "215 UNIX Type: L8");
                    continue;
                } else if ("FEAT".equals(cmd)) {
                    writer.write("211-Features:\r\n");
                    writer.write(" UTF8\r\n");
                    writer.write(" SIZE\r\n");
                    writer.write(" MDTM\r\n");
                    writer.write(" REST STREAM\r\n");
                    writer.write(" MLST type*;size*;modify*;\r\n");
                    writer.write(" PASV\r\n");
                    writer.write(" EPSV\r\n");
                    if (allowExplicitTls || implicitTls) {
                        writer.write(" AUTH TLS\r\n PBSZ\r\n PROT\r\n");
                    }
                    writer.write("211 End\r\n");
                    writer.flush();
                    continue;
                } else if ("OPTS".equals(cmd)) {
                    send(writer, "200 OK");
                    continue;
                } else if ("NOOP".equals(cmd)) {
                    send(writer, "200 NOOP ok");
                    continue;
                }

                if (!loggedIn) {
                    send(writer, "530 Please login with USER and PASS");
                    continue;
                }

                switch (cmd) {
                    case "TYPE":
                        send(writer, "200 Type set to " + arg);
                        break;
                    case "PWD":
                    case "XPWD":
                        send(writer, "257 \"" + cwd + "\" is current directory");
                        break;
                    case "CWD": {
                        String next = normalizePath(cwd, arg);
                        NasMountManager.ResolvedTarget rt = resolveMountTarget(next, false);
                        if (rt != null && (rt.isVirtualRoot || (rt.mergedDirs != null && !rt.mergedDirs.isEmpty()))) {
                            cwd = next;
                            send(writer, "250 Directory changed to " + cwd);
                            break;
                        }
                        File dir = resolveSafe(next);
                        if (dir != null && dir.exists() && dir.isDirectory()) {
                            cwd = next;
                            send(writer, "250 Directory changed to " + cwd);
                        } else {
                            send(writer, "550 Directory not found");
                        }
                        break;
                    }
                    case "CDUP": {
                        String next = normalizePath(cwd, "..");
                        cwd = next;
                        send(writer, "250 Directory changed to " + cwd);
                        break;
                    }
                    case "PASV": {
                        closeQuietly(pasvSocket);
                        pasvSocket = createDataServerSocket(protectData);
                        int p = pasvSocket.getLocalPort();
                        String rawIp = (socket.getLocalAddress() != null && !socket.getLocalAddress().isAnyLocalAddress())
                                ? socket.getLocalAddress().getHostAddress() : getLocalIp();
                        String ip = rawIp.replace('.', ',');
                        send(writer, "227 Entering Passive Mode (" + ip + "," + (p >> 8) + "," + (p & 0xff) + ")");
                        break;
                    }
                    case "EPSV": {
                        closeQuietly(pasvSocket);
                        pasvSocket = createDataServerSocket(protectData);
                        int p = pasvSocket.getLocalPort();
                        send(writer, "229 Entering Extended Passive Mode (|||" + p + "|)");
                        break;
                    }
                    case "REST": {
                        try {
                            restartOffset = Math.max(0, Long.parseLong(arg));
                            send(writer, "350 Restarting at " + restartOffset);
                        } catch (Exception e) {
                            send(writer, "501 Invalid REST offset");
                        }
                        break;
                    }
                    case "SIZE": {
                        File f = resolveSafe(normalizePath(cwd, arg));
                        if (f != null && f.exists() && f.isFile()) {
                            send(writer, "213 " + f.length());
                        } else {
                            send(writer, "550 File not found");
                        }
                        break;
                    }
                    case "MDTM": {
                        File f = resolveSafe(normalizePath(cwd, arg));
                        if (f != null && f.exists()) {
                            SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
                            sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
                            send(writer, "213 " + sdf.format(new Date(f.lastModified())));
                        } else {
                            send(writer, "550 File not found");
                        }
                        break;
                    }
                    case "LIST":
                    case "NLST":
                    case "MLSD": {
                        if (pasvSocket == null) {
                            send(writer, "425 Use PASV or EPSV first");
                            break;
                        }
                        String targetPath = (arg.isEmpty() || arg.startsWith("-")) ? cwd : normalizePath(cwd, arg);
                        NasMountManager.ResolvedTarget lrt = resolveMountTarget(targetPath, false);
                        File dir = resolveSafe(targetPath);
                        boolean isVirtual = (lrt != null && (lrt.isVirtualRoot || (lrt.mergedDirs != null && !lrt.mergedDirs.isEmpty())));
                        if (!isVirtual && (dir == null || !dir.exists())) {
                            send(writer, "550 Not found");
                            break;
                        }
                        send(writer, "150 Opening data connection");
                        try (Socket data = pasvSocket.accept(); OutputStream dos = data.getOutputStream()) {
                            File[] list = listDirEntries(targetPath, dir);
                            if (list != null) {
                                Arrays.sort(list, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                                StringBuilder sb = new StringBuilder();
                                SimpleDateFormat listFmt = new SimpleDateFormat("MMM dd HH:mm", Locale.US);
                                SimpleDateFormat mlsdFmt = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
                                mlsdFmt.setTimeZone(TimeZone.getTimeZone("GMT"));
                                for (File f : list) {
                                    if ("NLST".equals(cmd)) {
                                        sb.append(f.getName()).append("\r\n");
                                    } else if ("MLSD".equals(cmd)) {
                                        sb.append("type=").append(f.isDirectory() ? "dir" : "file")
                                          .append(";size=").append(f.isDirectory() ? 0 : f.length())
                                          .append(";modify=").append(mlsdFmt.format(new Date(f.lastModified())))
                                          .append("; ").append(f.getName()).append("\r\n");
                                    } else {
                                        sb.append(f.isDirectory() ? "drwxr-xr-x 1 owner group " : "-rw-r--r-- 1 owner group ")
                                          .append(f.isDirectory() ? 0 : f.length()).append(' ')
                                          .append(listFmt.format(new Date(f.lastModified()))).append(' ')
                                          .append(f.getName()).append("\r\n");
                                    }
                                }
                                dos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                            }
                            send(writer, "226 Transfer complete");
                        } catch (Exception e) {
                            send(writer, "426 Transfer aborted");
                        } finally {
                            closeQuietly(pasvSocket);
                            pasvSocket = null;
                        }
                        break;
                    }
                    case "RETR": {
                        if (pasvSocket == null) {
                            send(writer, "425 Use PASV or EPSV first");
                            break;
                        }
                        File f = resolveSafe(normalizePath(cwd, arg));
                        if (f == null || !f.isFile()) {
                            send(writer, "550 File not found");
                            break;
                        }
                        send(writer, "150 Opening data connection");
                        long off = restartOffset;
                        restartOffset = 0;
                        try (Socket data = pasvSocket.accept();
                             OutputStream dos = data.getOutputStream();
                             RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                            if (off > 0 && off < f.length()) raf.seek(off);
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = raf.read(buf)) > 0) {
                                dos.write(buf, 0, n);
                                NasService.totalDownloadBytes.addAndGet(n);
                            }
                            send(writer, "226 Transfer complete");
                        } catch (Exception e) {
                            send(writer, "426 Transfer aborted");
                        } finally {
                            closeQuietly(pasvSocket);
                            pasvSocket = null;
                        }
                        break;
                    }
                    case "STOR": {
                        if (readOnly) {
                            send(writer, "550 Read-only mode");
                            break;
                        }
                        if (pasvSocket == null) {
                            send(writer, "425 Use PASV or EPSV first");
                            break;
                        }
                        File f = resolveSafe(normalizePath(cwd, arg));
                        if (f == null) {
                            send(writer, "550 Access denied");
                            break;
                        }
                        send(writer, "150 Ready to receive file");
                        restartOffset = 0;
                        try (Socket data = pasvSocket.accept();
                             InputStream dis = data.getInputStream();
                             FileOutputStream fos = new FileOutputStream(f)) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = dis.read(buf)) > 0) {
                                fos.write(buf, 0, n);
                                NasService.totalUploadBytes.addAndGet(n);
                            }
                            send(writer, "226 Transfer complete");
                        } catch (Exception e) {
                            send(writer, "426 Upload aborted");
                        } finally {
                            closeQuietly(pasvSocket);
                            pasvSocket = null;
                        }
                        break;
                    }
                    case "MKD":
                    case "XMKD": {
                        if (readOnly) { send(writer, "550 Read-only mode"); break; }
                        File f = resolveSafe(normalizePath(cwd, arg));
                        if (f != null && (f.exists() || f.mkdirs())) send(writer, "257 Directory created");
                        else send(writer, "550 Create directory failed");
                        break;
                    }
                    case "DELE":
                    case "RMD":
                    case "XRMD": {
                        if (readOnly) { send(writer, "550 Read-only mode"); break; }
                        File f = resolveSafe(normalizePath(cwd, arg));
                        if (f != null && !f.equals(rootDir) && f.exists() && deleteRecursive(f)) send(writer, "250 Deleted");
                        else send(writer, "550 Delete failed");
                        break;
                    }
                    case "RNFR": {
                        if (readOnly) { send(writer, "550 Read-only mode"); break; }
                        File f = resolveSafe(normalizePath(cwd, arg));
                        if (f != null && f.exists()) {
                            renameFrom = f;
                            send(writer, "350 Ready for RNTO");
                        } else {
                            send(writer, "550 File not found");
                        }
                        break;
                    }
                    case "RNTO": {
                        if (readOnly) { send(writer, "550 Read-only mode"); break; }
                        File dst = resolveSafe(normalizePath(cwd, arg));
                        if (renameFrom != null && dst != null && renameFrom.renameTo(dst)) {
                            renameFrom = null;
                            send(writer, "250 Rename successful");
                        } else {
                            send(writer, "550 Rename failed");
                        }
                        break;
                    }
                    default:
                        send(writer, "502 Command not implemented: " + cmd);
                }
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(pasvSocket);
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private ServerSocket createDataServerSocket(boolean tls) throws Exception {
        if (tls) {
            SSLServerSocket sss = (SSLServerSocket) getSslContext().getServerSocketFactory().createServerSocket(0);
            sss.setSoTimeout(30000);
            return sss;
        }
        ServerSocket ss = new ServerSocket(0);
        ss.setSoTimeout(30000);
        return ss;
    }

    private void send(BufferedWriter writer, String line) throws IOException {
        writer.write(line + "\r\n");
        writer.flush();
    }

    private String normalizePath(String cwd, String arg) {
        String p = arg.startsWith("/") ? arg : (cwd.endsWith("/") ? cwd + arg : cwd + "/" + arg);
        String[] parts = p.split("/");
        StringBuilder sb = new StringBuilder();
        java.util.Deque<String> stack = new java.util.ArrayDeque<>();
        for (String seg : parts) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!stack.isEmpty()) stack.removeLast();
            } else {
                stack.addLast(seg);
            }
        }
        for (String seg : stack) sb.append('/').append(seg);
        return sb.length() == 0 ? "/" : sb.toString();
    }

    private NasMountManager.ResolvedTarget resolveMountTarget(String ftpPath, boolean forWrite) {
        String rel = ftpPath.startsWith("/") ? ftpPath.substring(1) : ftpPath;
        if (appContext != null) {
            return NasMountManager.resolve(appContext, rootDir, readOnly, NasMountManager.PROTO_FTP, getLocalIp(), rel, forWrite);
        }
        return null;
    }

    private File resolveSafe(String ftpPath) {
        try {
            NasMountManager.ResolvedTarget rt = resolveMountTarget(ftpPath, false);
            if (rt != null) {
                if (rt.file != null) return rt.file;
                if (rt.mergedDirs != null && !rt.mergedDirs.isEmpty()) return rt.mergedDirs.get(0);
            }
            String rel = ftpPath.startsWith("/") ? ftpPath.substring(1) : ftpPath;
            File target = rel.isEmpty() ? rootDir : new File(rootDir, rel);
            String rootCan = rootDir.getCanonicalPath();
            String tarCan = target.getCanonicalPath();
            if (tarCan.equals(rootCan) || tarCan.startsWith(rootCan + File.separator)) return target;
            // Allow valid subpaths under /storage (where symlinks like self/primary canonicalize to /storage/emulated/0)
            String rootAbs = rootDir.getAbsolutePath();
            String tarAbs = target.getAbsolutePath();
            if (tarAbs.equals(rootAbs) || tarAbs.startsWith(rootAbs + File.separator)) return target;
        } catch (IOException ignored) {
        }
        return null;
    }

    private File[] listDirEntries(String ftpPath, File fallbackDir) {
        NasMountManager.ResolvedTarget rt = resolveMountTarget(ftpPath, false);
        if (rt != null) {
            if (rt.isVirtualRoot && rt.rootMounts != null && !rt.rootMounts.isEmpty()) {
                java.util.List<File> virtualEntries = new java.util.ArrayList<>();
                for (NasMountManager.MountRule mr : rt.rootMounts) {
                    virtualEntries.add(new File(rootDir, mr.alias) {
                        @Override public boolean isDirectory() { return true; }
                        @Override public boolean exists() { return true; }
                        @Override public long lastModified() { return System.currentTimeMillis(); }
                        @Override public long length() { return 0L; }
                    });
                }
                return virtualEntries.toArray(new File[0]);
            }
            if (rt.mergedDirs != null && rt.mergedDirs.size() > 1) {
                java.util.List<File> merged = NasMountManager.listMergedFiles(rt.mergedDirs);
                return merged.toArray(new File[0]);
            }
        }
        if (fallbackDir == null) return new File[0];
        File[] list = fallbackDir.isDirectory() ? fallbackDir.listFiles() : new File[]{fallbackDir};
        if ((list == null || list.length == 0) && "/storage".equals(fallbackDir.getAbsolutePath())) {
            // Fallback for Android 11+ SELinux where /storage.listFiles() may be restricted
            java.util.List<File> vols = new java.util.ArrayList<>();
            File emu = new File("/storage/emulated");
            if (emu.exists()) vols.add(emu);
            if (appContext != null) {
                File[] extDirs = appContext.getExternalFilesDirs(null);
                if (extDirs != null) {
                    for (File ed : extDirs) {
                        if (ed == null) continue;
                        String p = ed.getAbsolutePath();
                        int idx = p.indexOf("/Android/data");
                        if (idx > 9 && p.startsWith("/storage/")) {
                            String volPath = p.substring(0, idx);
                            if (!volPath.startsWith("/storage/emulated")) {
                                File vf = new File(volPath);
                                if (vf.exists() && !vols.contains(vf)) vols.add(vf);
                            }
                        }
                    }
                }
            }
            return vols.toArray(new File[0]);
        }
        return list != null ? list : new File[0];
    }

    private boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        return f.delete();
    }

    private void closeQuietly(ServerSocket ss) {
        if (ss != null) try { ss.close(); } catch (IOException ignored) {}
    }

    private String getLocalIp() {
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) {
                        if (ni.getName().startsWith("wlan")) return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }
}
