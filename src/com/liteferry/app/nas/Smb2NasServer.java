package com.liteferry.app.nas;

import com.liteferry.app.R;

import android.os.StatFs;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public class Smb2NasServer {

    private static final int CMD_NEGOTIATE = 0x0000;
    private static final int CMD_SESSION_SETUP = 0x0001;
    private static final int CMD_LOGOFF = 0x0002;
    private static final int CMD_TREE_CONNECT = 0x0003;
    private static final int CMD_TREE_DISCONNECT = 0x0004;
    private static final int CMD_CREATE = 0x0005;
    private static final int CMD_CLOSE = 0x0006;
    private static final int CMD_FLUSH = 0x0007;
    private static final int CMD_READ = 0x0008;
    private static final int CMD_WRITE = 0x0009;
    private static final int CMD_ECHO = 0x000D;
    private static final int CMD_QUERY_DIRECTORY = 0x000E;
    private static final int CMD_QUERY_INFO = 0x0010;
    private static final int CMD_SET_INFO = 0x0011;

    private static final int STATUS_SUCCESS = 0x00000000;
    private static final int STATUS_MORE_PROCESSING_REQUIRED = 0xC0000016;
    private static final int STATUS_NO_MORE_FILES = 0x80000006;
    private static final int STATUS_END_OF_FILE = 0xC0000011;
    private static final int STATUS_ACCESS_DENIED = 0xC0000022;
    private static final int STATUS_OBJECT_NAME_NOT_FOUND = 0xC0000034;
    private static final int STATUS_OBJECT_NAME_COLLISION = 0xC0000035;
    private static final int STATUS_NOT_SUPPORTED = 0xC00000BB;
    private static final int STATUS_FILE_CLOSED = 0xC0000128;

    private static final long WINDOWS_EPOCH_DIFF_100NS = 116444736000000000L;

    private final int port;
    private final File rootDir;
    private final boolean readOnly;
    private ServerSocket serverSocket;
    private ExecutorService executor;
    private volatile boolean running = false;
    private final AtomicLong idGen = new AtomicLong(100);

    private static class OpenHandle {
        File file;
        boolean isDir;
        boolean deleteOnClose;
        boolean dirEnumerated;
        int dirOffset;
        File[] dirSnapshot;
        RandomAccessFile raf;

        void closeQuietly() {
            if (raf != null) {
                try { raf.close(); } catch (IOException ignored) {}
                raf = null;
            }
        }
    }

    public Smb2NasServer(int port, File rootDir, boolean readOnly) {
        this.port = port;
        this.rootDir = rootDir;
        this.readOnly = readOnly;
    }

    public void start() throws IOException {
        if (!rootDir.exists()) rootDir.mkdirs();
        serverSocket = new ServerSocket(port);
        running = true;
        executor = Executors.newCachedThreadPool();
        NasService.addLog("SMB2 服务已启动，端口: " + port + " (共享名: PocketNAS)");

        Thread t = new Thread(() -> {
            while (running && !serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    executor.execute(() -> handleConnection(client));
                } catch (IOException e) {
                    if (running) NasService.addLog("SMB2 连接异常: " + e.getMessage());
                }
            }
        }, "Smb2Accept");
        t.start();
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        if (executor != null) executor.shutdownNow();
        NasService.addLog("SMB2 服务已停止");
    }

    private void handleConnection(Socket socket) {
        Map<Long, OpenHandle> handles = new HashMap<>();
        Map<Integer, Boolean> trees = new HashMap<>(); // treeId -> isIpc
        long sessionId = idGen.incrementAndGet();

        try {
            socket.setSoTimeout(300000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 65536));
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 65536);

            while (running && !socket.isClosed()) {
                int b0;
                try {
                    b0 = in.readUnsignedByte();
                } catch (IOException eof) {
                    break;
                }
                int b1 = in.readUnsignedByte();
                int b2 = in.readUnsignedByte();
                int b3 = in.readUnsignedByte();
                int frameLen = (b1 << 16) | (b2 << 8) | b3;
                if (frameLen <= 0 || frameLen > 16 * 1024 * 1024) break;
                byte[] frame = new byte[frameLen];
                in.readFully(frame);

                if (b0 != 0x00) continue;

                // SMB1 multi-protocol negotiate -> upgrade to SMB2
                if (frame.length >= 4 && frame[0] == (byte) 0xFF && frame[1] == 'S' && frame[2] == 'M' && frame[3] == 'B') {
                    byte[] resp = buildNegotiateResponse(0, 0x02FF);
                    writeFrame(out, resp);
                    continue;
                }

                // SMB2 packet
                if (frame.length < 64 || frame[0] != (byte) 0xFE || frame[1] != 'S' || frame[2] != 'M' || frame[3] != 'B') {
                    continue;
                }

                ByteBuffer bb = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
                int cmd = bb.getShort(12) & 0xFFFF;
                int treeId = bb.getInt(36);
                long reqSessionId = bb.getLong(40);
                long msgId = bb.getLong(24);
                long activeSession = reqSessionId != 0 ? reqSessionId : sessionId;

                byte[] resp;
                switch (cmd) {
                    case CMD_NEGOTIATE:
                        resp = buildNegotiateResponse(msgId, 0x0202);
                        break;
                    case CMD_SESSION_SETUP:
                        resp = handleSessionSetup(bb, msgId, activeSession);
                        break;
                    case CMD_LOGOFF:
                        resp = buildSimpleStatus(CMD_LOGOFF, msgId, activeSession, treeId, STATUS_SUCCESS, 4);
                        break;
                    case CMD_TREE_CONNECT:
                        resp = handleTreeConnect(bb, msgId, activeSession, trees);
                        break;
                    case CMD_TREE_DISCONNECT:
                        trees.remove(treeId);
                        resp = buildSimpleStatus(CMD_TREE_DISCONNECT, msgId, activeSession, treeId, STATUS_SUCCESS, 4);
                        break;
                    case CMD_CREATE:
                        resp = handleCreate(bb, msgId, activeSession, treeId, handles);
                        break;
                    case CMD_CLOSE:
                        resp = handleClose(bb, msgId, activeSession, treeId, handles);
                        break;
                    case CMD_FLUSH:
                        resp = buildSimpleStatus(CMD_FLUSH, msgId, activeSession, treeId, STATUS_SUCCESS, 4);
                        break;
                    case CMD_ECHO:
                        resp = buildSimpleStatus(CMD_ECHO, msgId, activeSession, treeId, STATUS_SUCCESS, 4);
                        break;
                    case CMD_QUERY_DIRECTORY:
                        resp = handleQueryDirectory(bb, msgId, activeSession, treeId, handles);
                        break;
                    case CMD_QUERY_INFO:
                        resp = handleQueryInfo(bb, msgId, activeSession, treeId, handles);
                        break;
                    case CMD_READ:
                        resp = handleRead(bb, msgId, activeSession, treeId, handles);
                        break;
                    case CMD_WRITE:
                        resp = handleWrite(bb, msgId, activeSession, treeId, handles);
                        break;
                    case CMD_SET_INFO:
                        resp = handleSetInfo(bb, msgId, activeSession, treeId, handles);
                        break;
                    default:
                        resp = buildError(cmd, msgId, activeSession, treeId, STATUS_NOT_SUPPORTED);
                        break;
                }
                writeFrame(out, resp);
            }
        } catch (Exception ignored) {
        } finally {
            for (OpenHandle h : handles.values()) h.closeQuietly();
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private byte[] buildNegotiateResponse(long msgId, int dialect) {
        // Minimal SPNEGO NegTokenInit advertising NTLMSSP (1.3.6.1.4.1.311.2.2.10)
        byte[] secBuf = new byte[]{
                0x60, 0x28, 0x06, 0x06, 0x2b, 0x06, 0x01, 0x05, 0x05, 0x02,
                (byte) 0xa0, 0x1e, 0x30, 0x1c, (byte) 0xa0, 0x0e, 0x30, 0x0c,
                0x06, 0x0a, 0x2b, 0x06, 0x01, 0x04, 0x01, (byte) 0x82, 0x37, 0x02, 0x02, 0x0a,
                (byte) 0xa3, 0x0a, 0x30, 0x08, (byte) 0xa0, 0x06, 0x1b, 0x04, 'N', 'O', 'N', 'E'
        };
        int bodyLen = 64 + secBuf.length;
        ByteBuffer resp = allocHeader(CMD_NEGOTIATE, msgId, 0, 0, STATUS_SUCCESS, bodyLen);
        int o = 64;
        resp.putShort(o, (short) 65);
        resp.putShort(o + 2, (short) 0x0001); // SecurityMode: signing enabled
        resp.putShort(o + 4, (short) dialect);
        // ServerGuid (16 bytes) at o+8
        resp.putLong(o + 8, 0x506F636B65744E41L);
        resp.putLong(o + 16, 0x5332303236563332L);
        resp.putInt(o + 24, 0); // Capabilities
        resp.putInt(o + 28, 1048576); // MaxTransactSize
        resp.putInt(o + 32, 1048576); // MaxReadSize
        resp.putInt(o + 36, 1048576); // MaxWriteSize
        long now = toFileTime(System.currentTimeMillis());
        resp.putLong(o + 40, now);
        resp.putLong(o + 48, now);
        resp.putShort(o + 56, (short) (64 + 64)); // SecurityBufferOffset
        resp.putShort(o + 58, (short) secBuf.length);
        resp.position(o + 64);
        resp.put(secBuf);
        return resp.array();
    }

    private byte[] handleSessionSetup(ByteBuffer req, long msgId, long sessionId) {
        int secOff = req.getShort(64 + 12) & 0xFFFF;
        int secLen = req.getShort(64 + 14) & 0xFFFF;
        int ntlmType = 0;
        if (secOff > 0 && secLen > 12 && secOff + secLen <= req.limit()) {
            byte[] arr = req.array();
            for (int i = secOff; i <= secOff + secLen - 12; i++) {
                if (arr[i] == 'N' && arr[i + 1] == 'T' && arr[i + 2] == 'L' && arr[i + 3] == 'M'
                        && arr[i + 4] == 'S' && arr[i + 5] == 'S' && arr[i + 6] == 'P' && arr[i + 7] == 0) {
                    ntlmType = (arr[i + 8] & 0xFF);
                    break;
                }
            }
        }

        if (ntlmType == 1) {
            byte[] challenge = buildNtlmChallenge();
            byte[] spnego = wrapSpnegoChallenge(challenge);
            ByteBuffer resp = allocHeader(CMD_SESSION_SETUP, msgId, sessionId, 0, STATUS_MORE_PROCESSING_REQUIRED, 8 + spnego.length);
            resp.putShort(64, (short) 9);
            resp.putShort(66, (short) 0);
            resp.putShort(68, (short) (64 + 8));
            resp.putShort(70, (short) spnego.length);
            resp.position(72);
            resp.put(spnego);
            return resp.array();
        } else {
            // Accept-completed SPNEGO token
            byte[] accept = new byte[]{(byte) 0xa1, 0x07, 0x30, 0x05, (byte) 0xa0, 0x03, 0x0a, 0x01, 0x00};
            ByteBuffer resp = allocHeader(CMD_SESSION_SETUP, msgId, sessionId, 0, STATUS_SUCCESS, 8 + accept.length);
            resp.putShort(64, (short) 9);
            resp.putShort(66, (short) 0x0001); // SessionFlags: GUEST
            resp.putShort(68, (short) (64 + 8));
            resp.putShort(70, (short) accept.length);
            resp.position(72);
            resp.put(accept);
            return resp.array();
        }
    }

    private byte[] buildNtlmChallenge() {
        byte[] targetName = "POCKETNAS".getBytes(StandardCharsets.UTF_16LE);
        int len = 56 + targetName.length;
        ByteBuffer b = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'N', 'T', 'L', 'M', 'S', 'S', 'P', 0});
        b.putInt(2); // Type 2 Challenge
        b.putShort((short) targetName.length);
        b.putShort((short) targetName.length);
        b.putInt(56);
        b.putInt(0x00028205); // Negotiate Unicode, NTLM, TargetName
        b.putLong(0x1122334455667788L); // ServerChallenge
        b.putLong(0);
        b.putShort((short) 0);
        b.putShort((short) 0);
        b.putInt(56);
        b.putLong(0);
        b.put(targetName);
        return b.array();
    }

    private byte[] wrapSpnegoChallenge(byte[] ntlm) {
        // NegTokenResp { negState: accept-incomplete(1), supportedMech: NTLMSSP, responseToken: ntlm }
        byte[] mech = new byte[]{0x06, 0x0a, 0x2b, 0x06, 0x01, 0x04, 0x01, (byte) 0x82, 0x37, 0x02, 0x02, 0x0a};
        byte[] state = new byte[]{(byte) 0xa0, 0x03, 0x0a, 0x01, 0x01};
        byte[] mechWrap = derTag(0xa1, mech);
        byte[] tokenOct = derTag(0x04, ntlm);
        byte[] tokenWrap = derTag(0xa2, tokenOct);
        byte[] seq = derTag(0x30, concat(state, mechWrap, tokenWrap));
        return derTag(0xa1, seq);
    }

    private byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        baos.write(tag);
        int len = content.length;
        if (len < 128) {
            baos.write(len);
        } else if (len < 256) {
            baos.write(0x81);
            baos.write(len);
        } else {
            baos.write(0x82);
            baos.write((len >> 8) & 0xFF);
            baos.write(len & 0xFF);
        }
        baos.write(content, 0, content.length);
        return baos.toByteArray();
    }

    private byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) total += a.length;
        byte[] r = new byte[total];
        int p = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, r, p, a.length);
            p += a.length;
        }
        return r;
    }

    private byte[] handleTreeConnect(ByteBuffer req, long msgId, long sessionId, Map<Integer, Boolean> trees) {
        int pathOff = req.getShort(64 + 4) & 0xFFFF;
        int pathLen = req.getShort(64 + 6) & 0xFFFF;
        String sharePath = "";
        if (pathOff > 0 && pathLen > 0 && pathOff + pathLen <= req.limit()) {
            sharePath = new String(req.array(), pathOff, pathLen, StandardCharsets.UTF_16LE);
        }
        boolean isIpc = sharePath.toUpperCase(Locale.US).endsWith("\\IPC$");
        int tid = (int) idGen.incrementAndGet();
        trees.put(tid, isIpc);

        ByteBuffer resp = allocHeader(CMD_TREE_CONNECT, msgId, sessionId, tid, STATUS_SUCCESS, 16);
        resp.putShort(64, (short) 16);
        resp.put(66, (byte) (isIpc ? 0x02 : 0x01)); // DISK=1, PIPE=2
        resp.put(67, (byte) 0);
        resp.putInt(68, 0);
        resp.putInt(72, 0);
        resp.putInt(76, 0x001F01FF); // MaximalAccess
        return resp.array();
    }

    private byte[] handleCreate(ByteBuffer req, long msgId, long sessionId, int treeId, Map<Long, OpenHandle> handles) {
        int createDisp = req.getInt(64 + 36);
        int createOpts = req.getInt(64 + 40);
        int nameOff = req.getShort(64 + 44) & 0xFFFF;
        int nameLen = req.getShort(64 + 46) & 0xFFFF;

        String rel = "";
        if (nameOff > 0 && nameLen > 0 && nameOff + nameLen <= req.limit()) {
            rel = new String(req.array(), nameOff, nameLen, StandardCharsets.UTF_16LE).replace('\\', '/');
        }
        while (rel.startsWith("/")) rel = rel.substring(1);

        File target = resolveSafe(rel);
        if (target == null) return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);

        boolean wantDir = (createOpts & 0x00000001) != 0;
        boolean deleteOnClose = (createOpts & 0x00001000) != 0;

        int actionTaken = 1; // FILE_OPENED
        if (!target.exists()) {
            if (createDisp == 1) { // FILE_OPEN only
                return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_OBJECT_NAME_NOT_FOUND);
            }
            if (readOnly) {
                return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
            }
            try {
                if (wantDir) {
                    if (!target.mkdirs()) return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
                } else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    if (!target.createNewFile()) return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
                }
                actionTaken = 2; // FILE_CREATED
            } catch (IOException e) {
                return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
            }
        } else {
            if (createDisp == 2) { // FILE_CREATE (fail if exists)
                return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_OBJECT_NAME_COLLISION);
            }
            if ((createDisp == 0 || createDisp == 4 || createDisp == 5) && !target.isDirectory()) {
                if (readOnly) return buildError(CMD_CREATE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
                try (RandomAccessFile raf = new RandomAccessFile(target, "rw")) {
                    raf.setLength(0);
                } catch (IOException ignored) {
                }
                actionTaken = 3; // FILE_OVERWRITTEN
            }
        }

        long fid = idGen.incrementAndGet();
        OpenHandle h = new OpenHandle();
        h.file = target;
        h.isDir = target.isDirectory();
        h.deleteOnClose = deleteOnClose;
        handles.put(fid, h);

        ByteBuffer resp = allocHeader(CMD_CREATE, msgId, sessionId, treeId, STATUS_SUCCESS, 88);
        int o = 64;
        resp.putShort(o, (short) 89);
        resp.put(o + 2, (byte) 0); // OplockLevel
        resp.put(o + 3, (byte) 0);
        resp.putInt(o + 4, actionTaken);
        long ft = toFileTime(target.lastModified());
        resp.putLong(o + 8, ft);
        resp.putLong(o + 16, ft);
        resp.putLong(o + 24, ft);
        resp.putLong(o + 32, ft);
        long len = h.isDir ? 0 : target.length();
        resp.putLong(o + 40, allocSize(len));
        resp.putLong(o + 48, len);
        resp.putInt(o + 56, h.isDir ? 0x10 : 0x20); // FileAttributes
        resp.putInt(o + 60, 0);
        resp.putLong(o + 64, fid); // Persistent
        resp.putLong(o + 72, fid); // Volatile
        resp.putInt(o + 80, 0);
        resp.putInt(o + 84, 0);
        return resp.array();
    }

    private byte[] handleClose(ByteBuffer req, long msgId, long sessionId, int treeId, Map<Long, OpenHandle> handles) {
        long fid = req.getLong(64 + 8);
        OpenHandle h = handles.remove(fid);
        if (h != null) {
            h.closeQuietly();
            if (h.deleteOnClose && !readOnly && !h.file.equals(rootDir)) {
                deleteRecursive(h.file);
            }
        }
        ByteBuffer resp = allocHeader(CMD_CLOSE, msgId, sessionId, treeId, STATUS_SUCCESS, 60);
        resp.putShort(64, (short) 60);
        return resp.array();
    }

    private byte[] handleQueryDirectory(ByteBuffer req, long msgId, long sessionId, int treeId, Map<Long, OpenHandle> handles) {
        int infoClass = req.get(64 + 2) & 0xFF;
        int flags = req.get(64 + 3) & 0xFF;
        long fid = req.getLong(64 + 8);
        int maxOut = req.getInt(64 + 28);
        if (maxOut <= 0 || maxOut > 65536) maxOut = 32768;

        OpenHandle h = handles.get(fid);
        if (h == null || !h.isDir) return buildError(CMD_QUERY_DIRECTORY, msgId, sessionId, treeId, STATUS_FILE_CLOSED);

        boolean restart = (flags & 0x01) != 0;
        boolean single = (flags & 0x02) != 0;
        if (restart || h.dirSnapshot == null) {
            File[] raw = h.file.listFiles();
            if (raw == null) raw = new File[0];
            Arrays.sort(raw, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            h.dirSnapshot = raw;
            h.dirOffset = 0;
            h.dirEnumerated = false;
        }

        if (h.dirEnumerated || h.dirOffset >= h.dirSnapshot.length) {
            h.dirEnumerated = true;
            return buildError(CMD_QUERY_DIRECTORY, msgId, sessionId, treeId, STATUS_NO_MORE_FILES);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int lastEntryStart = -1;
        while (h.dirOffset < h.dirSnapshot.length) {
            File f = h.dirSnapshot[h.dirOffset];
            byte[] entry = encodeDirEntry(infoClass, f);
            if (out.size() > 0 && out.size() + entry.length > maxOut) break;
            lastEntryStart = out.size();
            out.write(entry, 0, entry.length);
            h.dirOffset++;
            if (single) break;
        }

        if (h.dirOffset >= h.dirSnapshot.length) {
            h.dirEnumerated = true;
        }

        byte[] data = out.toByteArray();
        if (lastEntryStart >= 0 && lastEntryStart + 4 <= data.length) {
            // Clear NextEntryOffset on last entry
            data[lastEntryStart] = 0;
            data[lastEntryStart + 1] = 0;
            data[lastEntryStart + 2] = 0;
            data[lastEntryStart + 3] = 0;
        }

        ByteBuffer resp = allocHeader(CMD_QUERY_DIRECTORY, msgId, sessionId, treeId, STATUS_SUCCESS, 8 + data.length);
        resp.putShort(64, (short) 9);
        resp.putShort(66, (short) (64 + 8));
        resp.putInt(68, data.length);
        resp.position(72);
        resp.put(data);
        return resp.array();
    }

    private byte[] encodeDirEntry(int infoClass, File f) {
        byte[] nameBytes = f.getName().getBytes(StandardCharsets.UTF_16LE);
        long ft = toFileTime(f.lastModified());
        long size = f.isDirectory() ? 0 : f.length();
        long alloc = allocSize(size);
        int attrs = f.isDirectory() ? 0x10 : 0x20;

        int fixedLen;
        if (infoClass == 0x25) fixedLen = 104;       // FileIdBothDirectoryInformation
        else if (infoClass == 0x03) fixedLen = 94;   // FileBothDirectoryInformation
        else if (infoClass == 0x02) fixedLen = 68;   // FileFullDirectoryInformation
        else if (infoClass == 0x0C) fixedLen = 12;   // FileNamesInformation
        else fixedLen = 64;                          // FileDirectoryInformation (0x01)

        int rawLen = fixedLen + nameBytes.length;
        int paddedLen = (rawLen + 7) & ~7;
        ByteBuffer b = ByteBuffer.allocate(paddedLen).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0, paddedLen); // NextEntryOffset
        b.putInt(4, 0);         // FileIndex

        if (infoClass == 0x0C) {
            b.putInt(8, nameBytes.length);
            b.position(12);
            b.put(nameBytes);
            return b.array();
        }

        b.putLong(8, ft);
        b.putLong(16, ft);
        b.putLong(24, ft);
        b.putLong(32, ft);
        b.putLong(40, size);
        b.putLong(48, alloc);
        b.putInt(56, attrs);
        b.putInt(60, nameBytes.length);

        if (infoClass == 0x25) {
            b.putLong(96, f.getAbsolutePath().hashCode() & 0xFFFFFFFFL); // FileId
        }
        b.position(fixedLen);
        b.put(nameBytes);
        return b.array();
    }

    private byte[] handleQueryInfo(ByteBuffer req, long msgId, long sessionId, int treeId, Map<Long, OpenHandle> handles) {
        int infoType = req.get(64 + 2) & 0xFF;
        int infoClass = req.get(64 + 3) & 0xFF;
        long fid = req.getLong(64 + 24);
        OpenHandle h = handles.get(fid);
        if (h == null) return buildError(CMD_QUERY_INFO, msgId, sessionId, treeId, STATUS_FILE_CLOSED);

        byte[] payload = null;
        if (infoType == 0x01) { // SMB2_0_INFO_FILE
            long ft = toFileTime(h.file.lastModified());
            long size = h.isDir ? 0 : h.file.length();
            int attrs = h.isDir ? 0x10 : 0x20;
            if (infoClass == 0x04) { // FileBasicInformation
                ByteBuffer b = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, ft); b.putLong(8, ft); b.putLong(16, ft); b.putLong(24, ft); b.putInt(32, attrs);
                payload = b.array();
            } else if (infoClass == 0x05) { // FileStandardInformation
                ByteBuffer b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, allocSize(size)); b.putLong(8, size); b.putInt(16, 1);
                b.put(20, (byte) (h.deleteOnClose ? 1 : 0)); b.put(21, (byte) (h.isDir ? 1 : 0));
                payload = b.array();
            } else if (infoClass == 0x06) { // FileInternalInformation
                ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, h.file.getAbsolutePath().hashCode() & 0xFFFFFFFFL);
                payload = b.array();
            } else if (infoClass == 0x07) { // FileEaInformation
                payload = new byte[4];
            } else if (infoClass == 0x22) { // FileNetworkOpenInformation
                ByteBuffer b = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, ft); b.putLong(8, ft); b.putLong(16, ft); b.putLong(24, ft);
                b.putLong(32, allocSize(size)); b.putLong(40, size); b.putInt(48, attrs);
                payload = b.array();
            } else if (infoClass == 0x12) { // FileAllInformation
                byte[] name = h.file.getName().getBytes(StandardCharsets.UTF_16LE);
                ByteBuffer b = ByteBuffer.allocate(100 + name.length).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, ft); b.putLong(8, ft); b.putLong(16, ft); b.putLong(24, ft); b.putInt(32, attrs);
                b.putLong(40, allocSize(size)); b.putLong(48, size); b.putInt(56, 1); b.put(61, (byte) (h.isDir ? 1 : 0));
                b.putInt(96, name.length);
                b.position(100);
                b.put(name);
                payload = b.array();
            }
        } else if (infoType == 0x02) { // SMB2_0_INFO_FILESYSTEM
            long total = 1024L * 1024 * 1024 * 64, free = total / 2;
            try {
                StatFs stat = new StatFs(rootDir.getAbsolutePath());
                total = stat.getTotalBytes();
                free = stat.getAvailableBytes();
            } catch (Throwable ignored) {
            }
            if (infoClass == 0x01) { // FileFsVolumeInformation
                byte[] label = "PocketNAS".getBytes(StandardCharsets.UTF_16LE);
                ByteBuffer b = ByteBuffer.allocate(18 + label.length).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, toFileTime(System.currentTimeMillis()));
                b.putInt(8, 0x20260001);
                b.putInt(12, label.length);
                b.position(18);
                b.put(label);
                payload = b.array();
            } else if (infoClass == 0x03) { // FileFsSizeInformation
                ByteBuffer b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, total / 4096); b.putLong(8, free / 4096); b.putInt(16, 8); b.putInt(20, 512);
                payload = b.array();
            } else if (infoClass == 0x07) { // FileFsFullSizeInformation
                ByteBuffer b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, total / 4096); b.putLong(8, free / 4096); b.putLong(16, free / 4096);
                b.putInt(24, 8); b.putInt(28, 512);
                payload = b.array();
            } else if (infoClass == 0x05) { // FileFsAttributeInformation
                byte[] fs = "NTFS".getBytes(StandardCharsets.UTF_16LE);
                ByteBuffer b = ByteBuffer.allocate(12 + fs.length).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(0, 0x00000003); // CasePreserved + Unicode
                b.putInt(4, 255);
                b.putInt(8, fs.length);
                b.position(12);
                b.put(fs);
                payload = b.array();
            }
        }

        if (payload == null) return buildError(CMD_QUERY_INFO, msgId, sessionId, treeId, STATUS_NOT_SUPPORTED);

        ByteBuffer resp = allocHeader(CMD_QUERY_INFO, msgId, sessionId, treeId, STATUS_SUCCESS, 8 + payload.length);
        resp.putShort(64, (short) 9);
        resp.putShort(66, (short) (64 + 8));
        resp.putInt(68, payload.length);
        resp.position(72);
        resp.put(payload);
        return resp.array();
    }

    private byte[] handleRead(ByteBuffer req, long msgId, long sessionId, int treeId, Map<Long, OpenHandle> handles) {
        int len = req.getInt(64 + 4);
        long offset = req.getLong(64 + 8);
        long fid = req.getLong(64 + 16);
        OpenHandle h = handles.get(fid);
        if (h == null || h.isDir) return buildError(CMD_READ, msgId, sessionId, treeId, STATUS_FILE_CLOSED);
        if (len > 1048576) len = 1048576;

        try {
            if (h.raf == null) h.raf = new RandomAccessFile(h.file, readOnly ? "r" : "rw");
            long fileLen = h.raf.length();
            if (offset >= fileLen) return buildError(CMD_READ, msgId, sessionId, treeId, STATUS_END_OF_FILE);
            int toRead = (int) Math.min(len, fileLen - offset);
            byte[] buf = new byte[toRead];
            h.raf.seek(offset);
            int n = h.raf.read(buf);
            if (n <= 0) return buildError(CMD_READ, msgId, sessionId, treeId, STATUS_END_OF_FILE);
            NasService.totalDownloadBytes.addAndGet(n);

            ByteBuffer resp = allocHeader(CMD_READ, msgId, sessionId, treeId, STATUS_SUCCESS, 16 + n);
            resp.putShort(64, (short) 17);
            resp.put(66, (byte) (64 + 16));
            resp.putInt(68, n);
            resp.position(80);
            resp.put(buf, 0, n);
            return resp.array();
        } catch (IOException e) {
            return buildError(CMD_READ, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
        }
    }

    private byte[] handleWrite(ByteBuffer req, long msgId, long sessionId, int treeId, Map<Long, OpenHandle> handles) {
        if (readOnly) return buildError(CMD_WRITE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
        int dataOff = req.getShort(64 + 2) & 0xFFFF;
        int len = req.getInt(64 + 4);
        long offset = req.getLong(64 + 8);
        long fid = req.getLong(64 + 16);
        OpenHandle h = handles.get(fid);
        if (h == null || h.isDir) return buildError(CMD_WRITE, msgId, sessionId, treeId, STATUS_FILE_CLOSED);
        if (dataOff + len > req.limit()) len = Math.max(0, req.limit() - dataOff);

        try {
            if (h.raf == null) h.raf = new RandomAccessFile(h.file, "rw");
            h.raf.seek(offset);
            h.raf.write(req.array(), dataOff, len);
            NasService.totalUploadBytes.addAndGet(len);

            ByteBuffer resp = allocHeader(CMD_WRITE, msgId, sessionId, treeId, STATUS_SUCCESS, 16);
            resp.putShort(64, (short) 17);
            resp.putInt(68, len);
            return resp.array();
        } catch (IOException e) {
            return buildError(CMD_WRITE, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
        }
    }

    private byte[] handleSetInfo(ByteBuffer req, long msgId, long sessionId, int treeId, Map<Long, OpenHandle> handles) {
        if (readOnly) return buildError(CMD_SET_INFO, msgId, sessionId, treeId, STATUS_ACCESS_DENIED);
        int infoType = req.get(64 + 2) & 0xFF;
        int infoClass = req.get(64 + 3) & 0xFF;
        int bufLen = req.getInt(64 + 4);
        int bufOff = req.getShort(64 + 8) & 0xFFFF;
        long fid = req.getLong(64 + 16);
        OpenHandle h = handles.get(fid);
        if (h == null) return buildError(CMD_SET_INFO, msgId, sessionId, treeId, STATUS_FILE_CLOSED);

        if (infoType == 0x01 && bufOff + bufLen <= req.limit()) {
            if (infoClass == 0x0D && bufLen >= 1) { // FileDispositionInformation
                h.deleteOnClose = req.get(bufOff) != 0;
            } else if (infoClass == 0x14 && bufLen >= 8 && !h.isDir) { // FileEndOfFileInformation
                long newLen = req.getLong(bufOff);
                try {
                    if (h.raf == null) h.raf = new RandomAccessFile(h.file, "rw");
                    h.raf.setLength(Math.max(0, newLen));
                } catch (IOException ignored) {
                }
            } else if (infoClass == 0x0A && bufLen >= 20) { // FileRenameInformation
                int nameLen = req.getInt(bufOff + 16);
                if (bufOff + 20 + nameLen <= req.limit()) {
                    String newRel = new String(req.array(), bufOff + 20, nameLen, StandardCharsets.UTF_16LE).replace('\\', '/');
                    while (newRel.startsWith("/")) newRel = newRel.substring(1);
                    File dst = resolveSafe(newRel);
                    if (dst != null) {
                        h.closeQuietly();
                        if (h.file.renameTo(dst)) h.file = dst;
                    }
                }
            }
        }
        return buildSimpleStatus(CMD_SET_INFO, msgId, sessionId, treeId, STATUS_SUCCESS, 2);
    }

    private ByteBuffer allocHeader(int cmd, long msgId, long sessionId, int treeId, int status, int bodyLen) {
        ByteBuffer bb = ByteBuffer.allocate(64 + bodyLen).order(ByteOrder.LITTLE_ENDIAN);
        bb.put(0, (byte) 0xFE);
        bb.put(1, (byte) 'S');
        bb.put(2, (byte) 'M');
        bb.put(3, (byte) 'B');
        bb.putShort(4, (short) 64);
        bb.putInt(8, status);
        bb.putShort(12, (short) cmd);
        bb.putShort(14, (short) 32); // Credits
        bb.putInt(16, 0x00000001); // SMB2_FLAGS_SERVER_TO_REDIR
        bb.putLong(24, msgId);
        bb.putInt(36, treeId);
        bb.putLong(40, sessionId);
        return bb;
    }

    private byte[] buildSimpleStatus(int cmd, long msgId, long sessionId, int treeId, int status, int structSize) {
        ByteBuffer bb = allocHeader(cmd, msgId, sessionId, treeId, status, structSize);
        bb.putShort(64, (short) structSize);
        return bb.array();
    }

    private byte[] buildError(int cmd, long msgId, long sessionId, int treeId, int status) {
        ByteBuffer bb = allocHeader(cmd, msgId, sessionId, treeId, status, 9);
        bb.putShort(64, (short) 9);
        return bb.array();
    }

    private void writeFrame(OutputStream out, byte[] payload) throws IOException {
        int len = payload.length;
        out.write(0x00);
        out.write((len >> 16) & 0xFF);
        out.write((len >> 8) & 0xFF);
        out.write(len & 0xFF);
        out.write(payload);
        out.flush();
    }

    private long toFileTime(long unixMs) {
        return unixMs * 10000L + WINDOWS_EPOCH_DIFF_100NS;
    }

    private long allocSize(long len) {
        return ((len + 4095L) / 4096L) * 4096L;
    }

    private File resolveSafe(String rel) {
        try {
            File target = rel.isEmpty() ? rootDir : new File(rootDir, rel);
            String rootCan = rootDir.getCanonicalPath();
            String tarCan = target.getCanonicalPath();
            if (tarCan.equals(rootCan) || tarCan.startsWith(rootCan + File.separator)) return target;
        } catch (IOException ignored) {
        }
        return null;
    }

    private boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        return f.delete();
    }
}
