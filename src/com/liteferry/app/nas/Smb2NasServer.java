package com.liteferry.app.nas;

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
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java SMB2 (2.0.2 / 2.1) Server for LiteFerry PocketNAS.
 * Supports:
 * - Real NTLMv2 authentication + SessionKey derivation + HMAC-SHA256 SMB2 message signing (Win11 24H2 compatible)
 * - Anonymous / Guest fallback for Android SMB clients when auth is disabled
 * - Both SPNEGO-wrapped and raw NTLMSSP tokens
 * - Compound SMB2 requests (NextCommand + RELATED_OPERATIONS FileId/TreeId chaining)
 * - FSCTL_VALIDATE_NEGOTIATE_INFO (0x00140204) for Secure Negotiate
 * - IPC$ / srvsvc DCE-RPC share discovery (NetrShareEnum / NetrShareGetInfo / NetrServerGetInfo)
 * - Full directory wildcard filtering, FileIdFullDirectoryInformation (0x26), and Android /storage fallback
 */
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
    private static final int CMD_IOCTL = 0x000B;
    private static final int CMD_ECHO = 0x000D;
    private static final int CMD_QUERY_DIRECTORY = 0x000E;
    private static final int CMD_CHANGE_NOTIFY = 0x000F;
    private static final int CMD_QUERY_INFO = 0x0010;
    private static final int CMD_SET_INFO = 0x0011;

    private static final int STATUS_SUCCESS = 0x00000000;
    private static final int STATUS_NO_MORE_FILES = 0x80000006;
    private static final int STATUS_NO_SUCH_FILE = 0xC000000F;
    private static final int STATUS_END_OF_FILE = 0xC0000011;
    private static final int STATUS_MORE_PROCESSING_REQUIRED = 0xC0000016;
    private static final int STATUS_ACCESS_DENIED = 0xC0000022;
    private static final int STATUS_OBJECT_NAME_NOT_FOUND = 0xC0000034;
    private static final int STATUS_OBJECT_NAME_COLLISION = 0xC0000035;
    private static final int STATUS_LOGON_FAILURE = 0xC000006D;
    private static final int STATUS_NOT_SUPPORTED = 0xC00000BB;
    private static final int STATUS_FILE_CLOSED = 0xC0000128;
    private static final int STATUS_FS_DRIVER_REQUIRED = 0xC000019C;

    private static final int SMB2_FLAGS_SERVER_TO_REDIR = 0x00000001;
    private static final int SMB2_FLAGS_RELATED_OPERATIONS = 0x00000004;
    private static final int SMB2_FLAGS_SIGNED = 0x00000008;

    private static final int NEG_SECURITY_MODE = 0x0001; // SMB2_NEGOTIATE_SIGNING_ENABLED
    private static final int NEG_CAPABILITIES = 0x00000004; // SMB2_GLOBAL_CAP_LARGE_MTU
    private static final long SERVER_GUID_LO = 0x506F636B65744E41L;
    private static final long SERVER_GUID_HI = 0x5332303236563530L;

    private static final long WINDOWS_EPOCH_DIFF_100NS = 116444736000000000L;

    private final android.content.Context appContext;
    private final int port;
    private final File rootDir;
    private final boolean authRequired;
    private final String authUser;
    private final String authPass;
    private final boolean readOnly;
    private ServerSocket serverSocket;
    private ExecutorService executor;
    private volatile boolean running = false;
    private final AtomicLong idGen = new AtomicLong(100);
    private final SecureRandom rng = new SecureRandom();

    private static class ConnState {
        long sessionId;
        int dialect = 0x0210;
        byte[] serverChallenge = new byte[8];
        byte[] signingKey = null; // 16-byte SMB2 signing key when authenticated
        boolean isGuestOrNull = true;
        final Map<Long, OpenHandle> handles = new HashMap<>();
        final Map<Integer, Boolean> trees = new HashMap<>(); // treeId -> isIpc
    }

    private static class OpenHandle {
        File file;
        boolean isDir;
        boolean deleteOnClose;
        boolean dirEnumerated;
        boolean dirHadFirstQuery;
        int dirOffset;
        File[] dirSnapshot;
        String dirPattern;
        RandomAccessFile raf;
        boolean isPipe;
        byte[] pipeResponse;
        int pipeReadOffset;

        void closeQuietly() {
            if (raf != null) {
                try { raf.close(); } catch (IOException ignored) {}
                raf = null;
            }
        }
    }

    public Smb2NasServer(int port, File rootDir, boolean readOnly) {
        this(null, port, rootDir, false, "", "", readOnly);
    }

    public Smb2NasServer(android.content.Context ctx, int port, File rootDir, boolean readOnly) {
        this(ctx, port, rootDir, false, "", "", readOnly);
    }

    public Smb2NasServer(android.content.Context ctx, int port, File rootDir,
                         boolean authRequired, String authUser, String authPass, boolean readOnly) {
        this.appContext = ctx;
        this.port = port;
        this.rootDir = rootDir;
        this.authRequired = authRequired;
        this.authUser = authUser == null ? "" : authUser;
        this.authPass = authPass == null ? "" : authPass;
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
        ConnState st = new ConnState();
        st.sessionId = idGen.incrementAndGet();
        rng.nextBytes(st.serverChallenge);

        try {
            socket.setSoTimeout(300000);
            socket.setTcpNoDelay(true);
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

                // SMB1 multi-protocol negotiate -> upgrade to SMB2 wildcard (0x02FF)
                if (frame.length >= 4 && frame[0] == (byte) 0xFF && frame[1] == 'S' && frame[2] == 'M' && frame[3] == 'B') {
                    st.dialect = 0x02FF;
                    byte[] resp = buildNegotiateResponse(0, 1, 0x02FF);
                    writeFrame(out, resp);
                    continue;
                }

                // SMB2 packet (supports single & compounded NextCommand chains)
                if (frame.length < 64 || frame[0] != (byte) 0xFE || frame[1] != 'S' || frame[2] != 'M' || frame[3] != 'B') {
                    continue;
                }

                List<byte[]> compoundResps = new ArrayList<>();
                List<Boolean> shouldSignList = new ArrayList<>();
                int offset = 0;
                long lastCreatedFileId = 0;
                int lastTreeId = 0;

                while (offset + 64 <= frame.length) {
                    int nextCmd = ByteBuffer.wrap(frame, offset + 20, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                    int sliceLen = (nextCmd > 0 && offset + nextCmd <= frame.length) ? nextCmd : (frame.length - offset);
                    byte[] slice = Arrays.copyOfRange(frame, offset, offset + sliceLen);
                    ByteBuffer bb = ByteBuffer.wrap(slice).order(ByteOrder.LITTLE_ENDIAN);

                    int creditCharge = bb.getShort(6) & 0xFFFF;
                    int cmd = bb.getShort(12) & 0xFFFF;
                    int flags = bb.getInt(16);
                    boolean isRelated = (flags & SMB2_FLAGS_RELATED_OPERATIONS) != 0;
                    boolean reqSigned = (flags & SMB2_FLAGS_SIGNED) != 0;
                    int treeId = bb.getInt(36);
                    if (isRelated && (treeId == 0 || treeId == -1)) treeId = lastTreeId;
                    else if (treeId != 0) lastTreeId = treeId;

                    long reqSessionId = bb.getLong(40);
                    long msgId = bb.getLong(24);
                    long activeSession = (reqSessionId != 0 && reqSessionId != -1L) ? reqSessionId : st.sessionId;

                    if (isRelated && lastCreatedFileId != 0) {
                        patchRelatedFileId(bb, cmd, lastCreatedFileId);
                    }

                    byte[] resp;
                    boolean signThis = false;
                    switch (cmd) {
                        case CMD_NEGOTIATE:
                            st.dialect = pickDialect(bb);
                            resp = buildNegotiateResponse(msgId, creditCharge, st.dialect);
                            break;
                        case CMD_SESSION_SETUP:
                            resp = handleSessionSetup(st, bb, msgId, creditCharge, activeSession);
                            // Per MS-SMB2 3.3.5.5.3: final non-guest SESSION_SETUP response MUST be signed if signingKey is available
                            if (resp.length >= 12
                                    && ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getInt(8) == STATUS_SUCCESS
                                    && st.signingKey != null && !st.isGuestOrNull) {
                                signThis = true;
                            }
                            break;
                        case CMD_LOGOFF:
                            resp = buildSimpleStatus(CMD_LOGOFF, msgId, creditCharge, activeSession, treeId, STATUS_SUCCESS, 4);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_TREE_CONNECT:
                            resp = handleTreeConnect(st, bb, msgId, creditCharge, activeSession);
                            if (resp.length >= 40) lastTreeId = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getInt(36);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_TREE_DISCONNECT:
                            st.trees.remove(treeId);
                            resp = buildSimpleStatus(CMD_TREE_DISCONNECT, msgId, creditCharge, activeSession, treeId, STATUS_SUCCESS, 4);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_CREATE:
                            resp = handleCreate(st, bb, msgId, creditCharge, activeSession, treeId);
                            if (resp.length >= 64 + 80) {
                                int status = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getInt(8);
                                if (status == STATUS_SUCCESS) {
                                    lastCreatedFileId = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getLong(64 + 64);
                                }
                            }
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_CLOSE:
                            resp = handleClose(st, bb, msgId, creditCharge, activeSession, treeId);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_FLUSH:
                            resp = buildSimpleStatus(CMD_FLUSH, msgId, creditCharge, activeSession, treeId, STATUS_SUCCESS, 4);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_ECHO:
                            resp = buildSimpleStatus(CMD_ECHO, msgId, creditCharge, activeSession, treeId, STATUS_SUCCESS, 4);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_IOCTL:
                            resp = handleIoctl(st, bb, msgId, creditCharge, activeSession, treeId);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_QUERY_DIRECTORY:
                            resp = handleQueryDirectory(st, bb, msgId, creditCharge, activeSession, treeId);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_QUERY_INFO:
                            resp = handleQueryInfo(st, bb, msgId, creditCharge, activeSession, treeId);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_READ:
                            resp = handleRead(st, bb, msgId, creditCharge, activeSession, treeId);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_WRITE:
                            resp = handleWrite(st, bb, msgId, creditCharge, activeSession, treeId);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_SET_INFO:
                            resp = handleSetInfo(st, bb, msgId, creditCharge, activeSession, treeId);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                        case CMD_CHANGE_NOTIFY:
                        default:
                            resp = buildError(cmd, msgId, creditCharge, activeSession, treeId, STATUS_NOT_SUPPORTED);
                            signThis = reqSigned && st.signingKey != null;
                            break;
                    }

                    if (isRelated && resp.length >= 20) {
                        ByteBuffer rb = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                        rb.putInt(16, rb.getInt(16) | SMB2_FLAGS_RELATED_OPERATIONS);
                    }
                    compoundResps.add(resp);
                    shouldSignList.add(signThis);
                    if (nextCmd <= 0) break;
                    offset += nextCmd;
                }

                if (compoundResps.size() == 1) {
                    byte[] r = compoundResps.get(0);
                    if (shouldSignList.get(0) && st.signingKey != null) {
                        signSmb2Message(r, 0, r.length, st.signingKey);
                    }
                    writeFrame(out, r);
                } else if (compoundResps.size() > 1) {
                    ByteArrayOutputStream merged = new ByteArrayOutputStream();
                    for (int i = 0; i < compoundResps.size(); i++) {
                        byte[] r = compoundResps.get(i);
                        boolean hasNext = (i + 1 < compoundResps.size());
                        int padded = hasNext ? ((r.length + 7) & ~7) : r.length;
                        byte[] paddedBuf = Arrays.copyOf(r, padded);
                        if (hasNext && paddedBuf.length >= 24) {
                            ByteBuffer.wrap(paddedBuf).order(ByteOrder.LITTLE_ENDIAN).putInt(20, padded);
                        }
                        if (shouldSignList.get(i) && st.signingKey != null) {
                            signSmb2Message(paddedBuf, 0, paddedBuf.length, st.signingKey);
                        }
                        merged.write(paddedBuf);
                    }
                    writeFrame(out, merged.toByteArray());
                }
            }
        } catch (Exception ignored) {
        } finally {
            for (OpenHandle h : st.handles.values()) h.closeQuietly();
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private byte[] buildNegotiateResponse(long msgId, int creditCharge, int dialect) {
        // Minimal SPNEGO NegTokenInit advertising NTLMSSP (1.3.6.1.4.1.311.2.2.10)
        byte[] secBuf = new byte[]{
                0x60, 0x28, 0x06, 0x06, 0x2b, 0x06, 0x01, 0x05, 0x05, 0x02,
                (byte) 0xa0, 0x1e, 0x30, 0x1c, (byte) 0xa0, 0x0e, 0x30, 0x0c,
                0x06, 0x0a, 0x2b, 0x06, 0x01, 0x04, 0x01, (byte) 0x82, 0x37, 0x02, 0x02, 0x0a,
                (byte) 0xa3, 0x0a, 0x30, 0x08, (byte) 0xa0, 0x06, 0x1b, 0x04, 'N', 'O', 'N', 'E'
        };
        int bodyLen = 64 + secBuf.length;
        ByteBuffer resp = allocHeader(CMD_NEGOTIATE, msgId, creditCharge, 0, 0, STATUS_SUCCESS, bodyLen);
        int o = 64;
        resp.putShort(o, (short) 65);
        resp.putShort(o + 2, (short) NEG_SECURITY_MODE);
        resp.putShort(o + 4, (short) dialect);
        resp.putLong(o + 8, SERVER_GUID_LO);
        resp.putLong(o + 16, SERVER_GUID_HI);
        resp.putInt(o + 24, NEG_CAPABILITIES);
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

    private byte[] handleSessionSetup(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId) {
        int secOff = req.getShort(64 + 12) & 0xFFFF;
        int secLen = req.getShort(64 + 14) & 0xFFFF;
        byte[] arr = req.array();
        int ntlmPos = -1;
        int ntlmType = 0;
        boolean rawNtlm = false;

        if (secOff > 0 && secLen >= 12 && secOff + secLen <= req.limit()) {
            for (int i = secOff; i <= secOff + secLen - 12; i++) {
                if (arr[i] == 'N' && arr[i + 1] == 'T' && arr[i + 2] == 'L' && arr[i + 3] == 'M'
                        && arr[i + 4] == 'S' && arr[i + 5] == 'S' && arr[i + 6] == 'P' && arr[i + 7] == 0) {
                    ntlmPos = i;
                    ntlmType = arr[i + 8] & 0xFF;
                    rawNtlm = (i == secOff);
                    break;
                }
            }
        }

        if (ntlmType == 1) {
            int clientFlags = 0;
            if (ntlmPos >= 0 && ntlmPos + 16 <= req.limit()) {
                clientFlags = ByteBuffer.wrap(arr, ntlmPos + 12, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            }
            byte[] challenge = buildNtlmChallenge(st.serverChallenge, clientFlags);
            byte[] outToken = rawNtlm ? challenge : wrapSpnegoChallenge(challenge);
            ByteBuffer resp = allocHeader(CMD_SESSION_SETUP, msgId, creditCharge, sessionId, 0,
                    STATUS_MORE_PROCESSING_REQUIRED, 8 + outToken.length);
            resp.putShort(64, (short) 9);
            resp.putShort(66, (short) 0);
            resp.putShort(68, (short) (64 + 8));
            resp.putShort(70, (short) outToken.length);
            resp.position(72);
            resp.put(outToken);
            return resp.array();
        }

        // Type 3 Authenticate (or anonymous empty token)
        int sessionFlags = 0x0002; // default IS_NULL
        st.signingKey = null;
        st.isGuestOrNull = true;

        if (ntlmType == 3 && ntlmPos >= 0) {
            int ntlmLen = (secOff + secLen) - ntlmPos;
            NtlmAuthResult authRes = processNtlmType3(arr, ntlmPos, ntlmLen, st.serverChallenge);
            if (!authRes.allowed) {
                return buildError(CMD_SESSION_SETUP, msgId, creditCharge, sessionId, 0, STATUS_LOGON_FAILURE);
            }
            if (authRes.signingKey != null) {
                st.signingKey = authRes.signingKey;
                st.isGuestOrNull = false;
                sessionFlags = 0x0000; // Authenticated non-guest session (Win11 24H2 compliant)
            } else {
                st.signingKey = null;
                st.isGuestOrNull = true;
                sessionFlags = authRes.isNull ? 0x0002 : 0x0001; // IS_NULL or IS_GUEST (no signing required)
            }
        } else if (authRequired) {
            return buildError(CMD_SESSION_SETUP, msgId, creditCharge, sessionId, 0, STATUS_LOGON_FAILURE);
        }

        byte[] accept = rawNtlm
                ? new byte[0]
                : new byte[]{(byte) 0xa1, 0x07, 0x30, 0x05, (byte) 0xa0, 0x03, 0x0a, 0x01, 0x00};
        int bodyLen = Math.max(9, 8 + accept.length);
        ByteBuffer resp = allocHeader(CMD_SESSION_SETUP, msgId, creditCharge, sessionId, 0, STATUS_SUCCESS, bodyLen);
        resp.putShort(64, (short) 9);
        resp.putShort(66, (short) sessionFlags);
        resp.putShort(68, (short) (accept.length > 0 ? 72 : 0));
        resp.putShort(70, (short) accept.length);
        if (accept.length > 0) {
            resp.position(72);
            resp.put(accept);
        }
        return resp.array();
    }

    private static class NtlmAuthResult {
        boolean allowed;
        boolean isNull;
        byte[] signingKey;
    }

    private NtlmAuthResult processNtlmType3(byte[] buf, int off, int len, byte[] serverChallenge) {
        NtlmAuthResult res = new NtlmAuthResult();
        if (len < 64) {
            res.allowed = !authRequired;
            res.isNull = true;
            return res;
        }
        ByteBuffer b = ByteBuffer.wrap(buf, off, len).slice().order(ByteOrder.LITTLE_ENDIAN);
        int ntRespLen = b.getShort(20) & 0xFFFF;
        int ntRespOff = b.getInt(24);
        int domLen = b.getShort(28) & 0xFFFF;
        int domOff = b.getInt(32);
        int userLen = b.getShort(36) & 0xFFFF;
        int userOff = b.getInt(40);
        int encKeyLen = b.getShort(52) & 0xFFFF;
        int encKeyOff = b.getInt(56);
        int flags = b.getInt(60);

        boolean unicode = (flags & 0x00000001) != 0;
        boolean keyExch = (flags & 0x40000000) != 0;

        String domain = readNtlmString(buf, off, len, domOff, domLen, unicode);
        String user = readNtlmString(buf, off, len, userOff, userLen, unicode);
        byte[] ntResp = readNtlmBytes(buf, off, len, ntRespOff, ntRespLen);
        byte[] encKey = readNtlmBytes(buf, off, len, encKeyOff, encKeyLen);

        // Anonymous / Null session
        if (user.isEmpty() && ntResp.length == 0) {
            res.allowed = !authRequired;
            res.isNull = true;
            return res;
        }

        // Build candidate passwords to verify NTLMv2 proof and derive real SMB2 SigningKey
        List<String> candidatePasses = new ArrayList<>();
        if (authRequired) {
            if (!authUser.isEmpty() && !user.equalsIgnoreCase(authUser)) {
                res.allowed = false;
                return res;
            }
            candidatePasses.add(authPass);
        } else {
            if (!authPass.isEmpty()) candidatePasses.add(authPass);
            candidatePasses.add("");
            candidatePasses.add("123456");
            candidatePasses.add("admin");
            candidatePasses.add("guest");
        }

        // NTLMv2 response is always > 24 bytes (16-byte NTProofStr + NTLMv2ClientChallenge blob)
        if (ntResp.length > 24) {
            byte[] ntProof = Arrays.copyOfRange(ntResp, 0, 16);
            byte[] clientBlob = Arrays.copyOfRange(ntResp, 16, ntResp.length);
            byte[] chalAndBlob = concat(serverChallenge, clientBlob);

            String[] domVariants = domain.isEmpty() ? new String[]{""} : new String[]{domain, "", domain.toUpperCase(Locale.US)};
            for (String candPass : candidatePasses) {
                byte[] ntHash = md4(candPass.getBytes(StandardCharsets.UTF_16LE));
                for (String d : domVariants) {
                    byte[] userDom = (user.toUpperCase(Locale.US) + d).getBytes(StandardCharsets.UTF_16LE);
                    byte[] responseKeyNT = hmacMd5(ntHash, userDom);
                    byte[] expectedProof = hmacMd5(responseKeyNT, chalAndBlob);
                    if (Arrays.equals(expectedProof, ntProof)) {
                        byte[] sessionBaseKey = hmacMd5(responseKeyNT, ntProof);
                        byte[] exportedKey = (keyExch && encKey.length == 16)
                                ? rc4(sessionBaseKey, encKey)
                                : sessionBaseKey;
                        res.allowed = true;
                        res.isNull = false;
                        res.signingKey = exportedKey;
                        return res;
                    }
                }
            }
        }

        if (authRequired) {
            res.allowed = false;
            return res;
        }
        // Auth disabled and client supplied arbitrary credentials -> allow as Guest (unsigned)
        res.allowed = true;
        res.isNull = user.isEmpty();
        res.signingKey = null;
        return res;
    }

    private String readNtlmString(byte[] buf, int base, int limit, int relOff, int len, boolean unicode) {
        if (len <= 0 || relOff < 0 || relOff + len > limit) return "";
        return new String(buf, base + relOff, len, unicode ? StandardCharsets.UTF_16LE : StandardCharsets.ISO_8859_1);
    }

    private byte[] readNtlmBytes(byte[] buf, int base, int limit, int relOff, int len) {
        if (len <= 0 || relOff < 0 || relOff + len > limit) return new byte[0];
        return Arrays.copyOfRange(buf, base + relOff, base + relOff + len);
    }

    private void signSmb2Message(byte[] msg, int off, int len, byte[] signingKey) {
        if (signingKey == null || len < 64) return;
        ByteBuffer bb = ByteBuffer.wrap(msg, off, len).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(off + 16, bb.getInt(off + 16) | SMB2_FLAGS_SIGNED);
        Arrays.fill(msg, off + 48, off + 64, (byte) 0);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            mac.update(msg, off, len);
            byte[] sig = mac.doFinal();
            System.arraycopy(sig, 0, msg, off + 48, 16);
        } catch (Exception ignored) {
        }
    }

    private int pickDialect(ByteBuffer req) {
        try {
            int count = req.getShort(64 + 2) & 0xFFFF;
            boolean has210 = false;
            for (int i = 0; i < count && (64 + 36 + i * 2 + 2) <= req.limit(); i++) {
                int d = req.getShort(64 + 36 + i * 2) & 0xFFFF;
                if (d == 0x0210) has210 = true;
            }
            return has210 ? 0x0210 : 0x0202;
        } catch (Throwable ignored) {
            return 0x0202;
        }
    }

    private void patchRelatedFileId(ByteBuffer bb, int cmd, long fileId) {
        int off = -1;
        if (cmd == CMD_CLOSE || cmd == CMD_FLUSH || cmd == CMD_QUERY_DIRECTORY) off = 64 + 8;
        else if (cmd == CMD_READ || cmd == CMD_WRITE) off = 64 + 16;
        else if (cmd == CMD_QUERY_INFO) off = 64 + 24;
        else if (cmd == CMD_SET_INFO) off = 64 + 16;
        else if (cmd == CMD_IOCTL) off = 64 + 8;
        if (off > 0 && off + 16 <= bb.limit()) {
            long fid = bb.getLong(off);
            if (fid == -1L || fid == 0L) {
                bb.putLong(off, fileId);
                bb.putLong(off + 8, fileId);
            }
        }
    }

    private byte[] buildNtlmChallenge(byte[] serverChallenge, int clientFlags) {
        byte[] targetName = "LITEFERRY".getBytes(StandardCharsets.UTF_16LE);
        ByteArrayOutputStream av = new ByteArrayOutputStream();
        try {
            writeAvPair(av, 2, "WORKGROUP".getBytes(StandardCharsets.UTF_16LE)); // MsvAvNbDomainName
            writeAvPair(av, 1, "LITEFERRY".getBytes(StandardCharsets.UTF_16LE)); // MsvAvNbComputerName
            writeAvPair(av, 4, "workgroup".getBytes(StandardCharsets.UTF_16LE)); // MsvAvDnsDomainName
            writeAvPair(av, 3, "liteferry".getBytes(StandardCharsets.UTF_16LE)); // MsvAvDnsComputerName
            ByteBuffer ts = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            ts.putLong(toFileTime(System.currentTimeMillis()));
            writeAvPair(av, 7, ts.array()); // MsvAvTimestamp
            writeAvPair(av, 0, new byte[0]); // MsvAvEOL
        } catch (IOException ignored) {}
        byte[] targetInfo = av.toByteArray();

        int negFlags = 0x228A8205; // UNICODE | REQ_TARGET | NTLM | ALWAYS_SIGN | TARGET_TYPE_SERVER | ESS | TARGET_INFO | VERSION | 128
        if ((clientFlags & 0x40000000) != 0) negFlags |= 0x40000000; // KEY_EXCH
        if ((clientFlags & 0x00000010) != 0) negFlags |= 0x00000010; // SIGN

        int targetNameOff = 56;
        int targetInfoOff = 56 + targetName.length;
        int len = targetInfoOff + targetInfo.length;
        ByteBuffer b = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'N', 'T', 'L', 'M', 'S', 'S', 'P', 0});
        b.putInt(2); // Type 2 Challenge
        b.putShort((short) targetName.length);
        b.putShort((short) targetName.length);
        b.putInt(targetNameOff);
        b.putInt(negFlags);
        b.put(serverChallenge, 0, 8);
        b.putLong(0); // Reserved
        b.putShort((short) targetInfo.length);
        b.putShort((short) targetInfo.length);
        b.putInt(targetInfoOff);
        // Version (Windows 10 / NTLM rev 15)
        b.put((byte) 10); b.put((byte) 0); b.putShort((short) 19041);
        b.put((byte) 0); b.put((byte) 0); b.put((byte) 0); b.put((byte) 15);
        b.put(targetName);
        b.put(targetInfo);
        return b.array();
    }

    private void writeAvPair(ByteArrayOutputStream out, int id, byte[] val) throws IOException {
        out.write(id & 0xFF); out.write((id >> 8) & 0xFF);
        out.write(val.length & 0xFF); out.write((val.length >> 8) & 0xFF);
        out.write(val);
    }

    private byte[] wrapSpnegoChallenge(byte[] ntlm) {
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

    private byte[] handleTreeConnect(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId) {
        int pathOff = req.getShort(64 + 4) & 0xFFFF;
        int pathLen = req.getShort(64 + 6) & 0xFFFF;
        String sharePath = "";
        if (pathOff > 0 && pathLen > 0 && pathOff + pathLen <= req.limit()) {
            sharePath = new String(req.array(), pathOff, pathLen, StandardCharsets.UTF_16LE);
        }
        boolean isIpc = sharePath.toUpperCase(Locale.US).endsWith("\\IPC$");
        int tid = (int) idGen.incrementAndGet();
        st.trees.put(tid, isIpc);

        ByteBuffer resp = allocHeader(CMD_TREE_CONNECT, msgId, creditCharge, sessionId, tid, STATUS_SUCCESS, 16);
        resp.putShort(64, (short) 16);
        resp.put(66, (byte) (isIpc ? 0x02 : 0x01)); // DISK=1, PIPE=2
        resp.put(67, (byte) 0);
        resp.putInt(68, 0);
        resp.putInt(72, 0);
        resp.putInt(76, 0x001F01FF); // MaximalAccess
        return resp.array();
    }

    private byte[] handleCreate(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        boolean isIpc = Boolean.TRUE.equals(st.trees.get(treeId));
        if (isIpc) {
            long fid = idGen.incrementAndGet();
            OpenHandle h = new OpenHandle();
            h.isPipe = true;
            st.handles.put(fid, h);
            ByteBuffer resp = allocHeader(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 89);
            int o = 64;
            resp.putShort(o, (short) 89);
            resp.put(o + 2, (byte) 0);
            resp.putInt(o + 4, 1); // FILE_OPENED
            long now = toFileTime(System.currentTimeMillis());
            resp.putLong(o + 8, now);
            resp.putLong(o + 16, now);
            resp.putLong(o + 24, now);
            resp.putLong(o + 32, now);
            resp.putLong(o + 40, 4096);
            resp.putLong(o + 48, 0);
            resp.putInt(o + 56, 0x00000080);
            resp.putLong(o + 64, fid);
            resp.putLong(o + 72, fid);
            return resp.array();
        }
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
        if (target == null) return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);

        boolean wantDir = (createOpts & 0x00000001) != 0;
        boolean deleteOnClose = (createOpts & 0x00001000) != 0;

        int actionTaken = 1; // FILE_OPENED
        if (!target.exists()) {
            if (createDisp == 1) { // FILE_OPEN only
                return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_OBJECT_NAME_NOT_FOUND);
            }
            if (readOnly) {
                return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
            }
            try {
                if (wantDir) {
                    if (!target.mkdirs()) return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
                } else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    if (!target.createNewFile()) return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
                }
                actionTaken = 2; // FILE_CREATED
            } catch (IOException e) {
                return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
            }
        } else {
            if (createDisp == 2) { // FILE_CREATE (fail if exists)
                return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_OBJECT_NAME_COLLISION);
            }
            if ((createDisp == 0 || createDisp == 4 || createDisp == 5) && !target.isDirectory()) {
                if (readOnly) return buildError(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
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
        st.handles.put(fid, h);

        // MS-SMB2 2.2.14: StructureSize = 89 -> body must be at least 89 bytes
        ByteBuffer resp = allocHeader(CMD_CREATE, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 89);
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
        resp.putInt(o + 80, 0); // CreateContextsOffset
        resp.putInt(o + 84, 0); // CreateContextsLength
        return resp.array();
    }

    private byte[] handleIoctl(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        int ctlCode = req.getInt(64 + 4);
        long fid = req.getLong(64 + 8);
        int inOff = req.getInt(64 + 24);
        int inLen = req.getInt(64 + 28);

        // FSCTL_VALIDATE_NEGOTIATE_INFO (0x00140204) - required by Win10/11 & smbprotocol Secure Negotiate
        if (ctlCode == 0x00140204) {
            ByteBuffer outBuf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
            outBuf.putInt(0, NEG_CAPABILITIES);
            outBuf.putLong(4, SERVER_GUID_LO);
            outBuf.putLong(12, SERVER_GUID_HI);
            outBuf.putShort(20, (short) NEG_SECURITY_MODE);
            outBuf.putShort(22, (short) st.dialect);
            byte[] ob = outBuf.array();
            ByteBuffer resp = allocHeader(CMD_IOCTL, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 48 + ob.length);
            int o = 64;
            resp.putShort(o, (short) 49);
            resp.putInt(o + 4, ctlCode);
            resp.putLong(o + 8, -1L);
            resp.putLong(o + 16, -1L);
            resp.putInt(o + 24, 64 + 48);
            resp.putInt(o + 28, 0);
            resp.putInt(o + 32, 64 + 48);
            resp.putInt(o + 36, ob.length);
            resp.position(o + 48);
            resp.put(ob);
            return resp.array();
        }

        // FSCTL_DFS_GET_REFERRALS (0x00060194)
        if (ctlCode == 0x00060194) {
            return buildError(CMD_IOCTL, msgId, creditCharge, sessionId, treeId, STATUS_FS_DRIVER_REQUIRED);
        }

        // FSCTL_PIPE_TRANSCEIVE (0x0011C017) on IPC$
        OpenHandle h = st.handles.get(fid);
        if (ctlCode == 0x0011C017 && h != null && h.isPipe && inOff > 0 && inLen > 0 && inOff + inLen <= req.limit()) {
            byte[] inBuf = Arrays.copyOfRange(req.array(), inOff, inOff + inLen);
            byte[] outBuf = processDceRpc(inBuf);
            ByteBuffer resp = allocHeader(CMD_IOCTL, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 48 + outBuf.length);
            int o = 64;
            resp.putShort(o, (short) 49);
            resp.putInt(o + 4, ctlCode);
            resp.putLong(o + 8, fid);
            resp.putLong(o + 16, fid);
            resp.putInt(o + 24, 64 + 48);
            resp.putInt(o + 28, 0);
            resp.putInt(o + 32, 64 + 48);
            resp.putInt(o + 36, outBuf.length);
            resp.position(o + 48);
            resp.put(outBuf);
            return resp.array();
        }
        return buildError(CMD_IOCTL, msgId, creditCharge, sessionId, treeId, STATUS_NOT_SUPPORTED);
    }

    private byte[] processDceRpc(byte[] req) {
        if (req == null || req.length < 16) return new byte[0];
        int ptype = req[2] & 0xFF;
        int callId = ByteBuffer.wrap(req, 12, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (ptype == 11) { // DCE/RPC Bind -> BindAck (12)
            byte[] secAddr = "\\PIPE\\srvsvc\0".getBytes(StandardCharsets.US_ASCII);
            int pad = (4 - ((2 + secAddr.length) % 4)) % 4;
            int total = 24 + 2 + secAddr.length + pad + 4 + 24;
            ByteBuffer b = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
            b.put((byte) 5); b.put((byte) 0);
            b.put((byte) 12); // BindAck
            b.put((byte) 0x03);
            b.putInt(0x00000010);
            b.putShort((short) total);
            b.putShort((short) 0);
            b.putInt(callId);
            b.putShort((short) 4280);
            b.putShort((short) 4280);
            b.putInt(1);
            b.putShort((short) secAddr.length);
            b.put(secAddr);
            for (int i = 0; i < pad; i++) b.put((byte) 0);
            b.putInt(1);
            b.putShort((short) 0); b.putShort((short) 0);
            b.put(new byte[]{0x04, 0x5d, (byte) 0x88, (byte) 0x8a, (byte) 0xeb, 0x1c, (byte) 0xc9, 0x11,
                    (byte) 0x9f, (byte) 0xe8, 0x08, 0x00, 0x2b, 0x10, 0x48, 0x60});
            b.putInt(2);
            return b.array();
        }
        int opnum = (req.length >= 24) ? (ByteBuffer.wrap(req, 22, 2).order(ByteOrder.LITTLE_ENDIAN).getShort() & 0xFFFF) : 15;
        ByteArrayOutputStream stub = new ByteArrayOutputStream();
        try {
            if (opnum == 21) { // NetrServerGetInfo (level 101)
                putLeInt(stub, 101); // switch
                putLeInt(stub, 0x00020000); // ptr
                putLeInt(stub, 500); // platform NT
                putLeInt(stub, 0x00020004); // name ptr
                putLeInt(stub, 10); putLeInt(stub, 0); // ver 10.0
                putLeInt(stub, 0x00000001); // SV_TYPE_WORKSTATION
                putLeInt(stub, 0x00020008); // comment ptr
                writeNdrUtf16(stub, "LITEFERRY");
                writeNdrUtf16(stub, "LiteFerry PocketNAS");
                putLeInt(stub, 0);
            } else if (opnum == 16) { // NetrShareGetInfo (level 1)
                putLeInt(stub, 1); // switch
                putLeInt(stub, 0x00020000); // ptr
                putLeInt(stub, 0x00020004); // name ptr
                putLeInt(stub, 0); // STYPE_DISKTREE
                putLeInt(stub, 0x00020008); // remark ptr
                writeNdrUtf16(stub, "PocketNAS");
                writeNdrUtf16(stub, "LiteFerry NAS");
                putLeInt(stub, 0);
            } else { // NetrShareEnumAll (opnum 15)
                putLeInt(stub, 1); putLeInt(stub, 1); putLeInt(stub, 0x00020000);
                putLeInt(stub, 1); putLeInt(stub, 0x00020004);
                putLeInt(stub, 1);
                putLeInt(stub, 0x00020008); putLeInt(stub, 0); putLeInt(stub, 0x0002000C);
                writeNdrUtf16(stub, "PocketNAS");
                writeNdrUtf16(stub, "LiteFerry NAS");
                putLeInt(stub, 1); putLeInt(stub, 0); putLeInt(stub, 0);
            }
        } catch (IOException ignored) {}
        byte[] stubBytes = stub.toByteArray();
        int total = 24 + stubBytes.length;
        ByteBuffer b = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 5); b.put((byte) 0);
        b.put((byte) 2); // Response
        b.put((byte) 0x03);
        b.putInt(0x00000010);
        b.putShort((short) total);
        b.putShort((short) 0);
        b.putInt(callId);
        b.putInt(stubBytes.length);
        b.putShort((short) 0);
        b.put((byte) 0); b.put((byte) 0);
        b.put(stubBytes);
        return b.array();
    }

    private void putLeInt(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >> 8) & 0xFF); out.write((v >> 16) & 0xFF); out.write((v >> 24) & 0xFF);
    }

    private void writeNdrUtf16(ByteArrayOutputStream out, String s) throws IOException {
        int chars = s.length() + 1;
        putLeInt(out, chars);
        putLeInt(out, 0);
        putLeInt(out, chars);
        out.write((s + "\0").getBytes(StandardCharsets.UTF_16LE));
        int bytes = chars * 2;
        int pad = (4 - (bytes % 4)) % 4;
        for (int i = 0; i < pad; i++) out.write(0);
    }

    private byte[] handleClose(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        long fid = req.getLong(64 + 8);
        OpenHandle h = st.handles.remove(fid);
        if (h != null) {
            h.closeQuietly();
            if (h.deleteOnClose && !readOnly && h.file != null && !h.file.equals(rootDir)) {
                deleteRecursive(h.file);
            }
        }
        ByteBuffer resp = allocHeader(CMD_CLOSE, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 60);
        resp.putShort(64, (short) 60);
        return resp.array();
    }

    private byte[] handleQueryDirectory(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        int infoClass = req.get(64 + 2) & 0xFF;
        int flags = req.get(64 + 3) & 0xFF;
        long fid = req.getLong(64 + 8);
        int nameOff = req.getShort(64 + 24) & 0xFFFF;
        int nameLen = req.getShort(64 + 26) & 0xFFFF;
        int maxOut = req.getInt(64 + 28);
        if (maxOut <= 0 || maxOut > 1048576) maxOut = 65536;

        OpenHandle h = st.handles.get(fid);
        if (h == null || !h.isDir) return buildError(CMD_QUERY_DIRECTORY, msgId, creditCharge, sessionId, treeId, STATUS_FILE_CLOSED);

        String pattern = "*";
        if (nameOff > 0 && nameLen > 0 && nameOff + nameLen <= req.limit()) {
            pattern = new String(req.array(), nameOff, nameLen, StandardCharsets.UTF_16LE);
            if (pattern.isEmpty()) pattern = "*";
        }

        boolean restart = (flags & 0x01) != 0;
        boolean single = (flags & 0x02) != 0;
        boolean reopen = (flags & 0x10) != 0;

        if (restart || reopen || h.dirSnapshot == null) {
            File[] raw = listDirSafe(h.file);
            Arrays.sort(raw, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            List<File> filtered = new ArrayList<>();
            for (File f : raw) {
                if (matchesDosWildcard(f.getName(), pattern)) filtered.add(f);
            }
            h.dirSnapshot = filtered.toArray(new File[0]);
            h.dirPattern = pattern;
            h.dirOffset = 0;
            h.dirEnumerated = false;
            h.dirHadFirstQuery = false;
        }

        if (h.dirEnumerated || h.dirOffset >= h.dirSnapshot.length) {
            int err = (!h.dirHadFirstQuery && h.dirSnapshot.length == 0) ? STATUS_NO_SUCH_FILE : STATUS_NO_MORE_FILES;
            h.dirHadFirstQuery = true;
            h.dirEnumerated = true;
            return buildError(CMD_QUERY_DIRECTORY, msgId, creditCharge, sessionId, treeId, err);
        }

        h.dirHadFirstQuery = true;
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
            data[lastEntryStart] = 0;
            data[lastEntryStart + 1] = 0;
            data[lastEntryStart + 2] = 0;
            data[lastEntryStart + 3] = 0;
        }

        ByteBuffer resp = allocHeader(CMD_QUERY_DIRECTORY, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 8 + data.length);
        resp.putShort(64, (short) 9);
        resp.putShort(66, (short) 72);
        resp.putInt(68, data.length);
        resp.position(72);
        resp.put(data);
        return resp.array();
    }

    private File[] listDirSafe(File dir) {
        File[] raw = dir.listFiles();
        if (raw != null && raw.length > 0) return raw;
        if ("/storage".equals(dir.getAbsolutePath()) || "/storage/".equals(dir.getAbsolutePath())) {
            Set<File> vols = new LinkedHashSet<>();
            File emu = new File("/storage/emulated");
            if (emu.exists()) vols.add(emu);
            File self = new File("/storage/self");
            if (self.exists()) vols.add(self);
            if (appContext != null) {
                try {
                    File[] ext = appContext.getExternalFilesDirs(null);
                    if (ext != null) {
                        for (File ef : ext) {
                            if (ef == null) continue;
                            String p = ef.getAbsolutePath();
                            if (p.startsWith("/storage/")) {
                                String[] segs = p.substring(9).split("/");
                                if (segs.length > 0 && !segs[0].isEmpty()) {
                                    File v = new File("/storage/" + segs[0]);
                                    if (v.exists()) vols.add(v);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            return vols.toArray(new File[0]);
        }
        return raw != null ? raw : new File[0];
    }

    private boolean matchesDosWildcard(String name, String pattern) {
        if (pattern == null || pattern.isEmpty() || "*".equals(pattern) || "*.*".equals(pattern)) return true;
        String n = name.toLowerCase(Locale.US);
        String p = pattern.toLowerCase(Locale.US).replace('<', '*').replace('>', '?').replace('"', '.');
        int ni = 0, pi = 0, starIdx = -1, matchIdx = 0;
        while (ni < n.length()) {
            if (pi < p.length() && (p.charAt(pi) == '?' || p.charAt(pi) == n.charAt(ni))) {
                ni++; pi++;
            } else if (pi < p.length() && p.charAt(pi) == '*') {
                starIdx = pi++; matchIdx = ni;
            } else if (starIdx != -1) {
                pi = starIdx + 1; ni = ++matchIdx;
            } else {
                return false;
            }
        }
        while (pi < p.length() && p.charAt(pi) == '*') pi++;
        return pi == p.length();
    }

    private byte[] encodeDirEntry(int infoClass, File f) {
        byte[] nameBytes = f.getName().getBytes(StandardCharsets.UTF_16LE);
        long ft = toFileTime(f.lastModified());
        long size = f.isDirectory() ? 0 : f.length();
        long alloc = allocSize(size);
        int attrs = f.isDirectory() ? 0x10 : 0x20;

        int fixedLen;
        if (infoClass == 0x25) fixedLen = 104;       // FileIdBothDirectoryInformation
        else if (infoClass == 0x26) fixedLen = 80;   // FileIdFullDirectoryInformation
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

        long fileIdVal = f.getAbsolutePath().hashCode() & 0xFFFFFFFFL;
        if (infoClass == 0x25) {
            b.putLong(96, fileIdVal);
        } else if (infoClass == 0x26) {
            b.putLong(72, fileIdVal);
        }
        b.position(fixedLen);
        b.put(nameBytes);
        return b.array();
    }

    private byte[] handleQueryInfo(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        int infoType = req.get(64 + 2) & 0xFF;
        int infoClass = req.get(64 + 3) & 0xFF;
        long fid = req.getLong(64 + 24);
        OpenHandle h = st.handles.get(fid);
        if (h == null || h.file == null) return buildError(CMD_QUERY_INFO, msgId, creditCharge, sessionId, treeId, STATUS_FILE_CLOSED);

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
            } else if (infoClass == 0x09) { // FileNameInformation
                byte[] name = ("\\" + h.file.getName()).getBytes(StandardCharsets.UTF_16LE);
                ByteBuffer b = ByteBuffer.allocate(4 + name.length).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(0, name.length); b.position(4); b.put(name);
                payload = b.array();
            } else if (infoClass == 0x0E) { // FilePositionInformation
                payload = new byte[8];
            } else if (infoClass == 0x16) { // FileStreamInformation
                byte[] sname = "::$DATA".getBytes(StandardCharsets.UTF_16LE);
                ByteBuffer b = ByteBuffer.allocate(24 + sname.length).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(0, 0); b.putInt(4, sname.length);
                b.putLong(8, size); b.putLong(16, allocSize(size));
                b.position(24); b.put(sname);
                payload = b.array();
            } else if (infoClass == 0x22) { // FileNetworkOpenInformation
                ByteBuffer b = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, ft); b.putLong(8, ft); b.putLong(16, ft); b.putLong(24, ft);
                b.putLong(32, allocSize(size)); b.putLong(40, size); b.putInt(48, attrs);
                payload = b.array();
            } else if (infoClass == 0x23) { // FileAttributeTagInformation
                ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(0, attrs); b.putInt(4, 0);
                payload = b.array();
            } else if (infoClass == 0x12) { // FileAllInformation
                byte[] name = ("\\" + h.file.getName()).getBytes(StandardCharsets.UTF_16LE);
                ByteBuffer b = ByteBuffer.allocate(100 + name.length).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, ft); b.putLong(8, ft); b.putLong(16, ft); b.putLong(24, ft); b.putInt(32, attrs);
                b.putLong(40, allocSize(size)); b.putLong(48, size); b.putInt(56, 1); b.put(61, (byte) (h.isDir ? 1 : 0));
                b.putLong(64, h.file.getAbsolutePath().hashCode() & 0xFFFFFFFFL);
                b.putInt(76, 0x001F01FF); // AccessFlags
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
            } else if (infoClass == 0x04) { // FileFsDeviceInformation
                ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(0, 0x00000007); // FILE_DEVICE_DISK
                b.putInt(4, 0x00000020); // FILE_DEVICE_IS_MOUNTED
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
            } else if (infoClass == 0x07) { // FileFsFullSizeInformation
                ByteBuffer b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
                b.putLong(0, total / 4096); b.putLong(8, free / 4096); b.putLong(16, free / 4096);
                b.putInt(24, 8); b.putInt(28, 512);
                payload = b.array();
            } else if (infoClass == 0x0B) { // FileFsSectorSizeInformation
                ByteBuffer b = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(0, 512); b.putInt(4, 4096); b.putInt(8, 4096); b.putInt(12, 4096);
                b.putInt(16, 0x00000003); b.putInt(20, 0); b.putInt(24, 0);
                payload = b.array();
            }
        }

        if (payload == null) return buildError(CMD_QUERY_INFO, msgId, creditCharge, sessionId, treeId, STATUS_NOT_SUPPORTED);

        ByteBuffer resp = allocHeader(CMD_QUERY_INFO, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 8 + payload.length);
        resp.putShort(64, (short) 9);
        resp.putShort(66, (short) 72);
        resp.putInt(68, payload.length);
        resp.position(72);
        resp.put(payload);
        return resp.array();
    }

    private byte[] handleRead(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        int len = req.getInt(64 + 4);
        long offset = req.getLong(64 + 8);
        long fid = req.getLong(64 + 16);
        OpenHandle h = st.handles.get(fid);
        if (h != null && h.isPipe) {
            byte[] pr = h.pipeResponse != null ? h.pipeResponse : new byte[0];
            int avail = Math.max(0, pr.length - h.pipeReadOffset);
            if (avail == 0) return buildError(CMD_READ, msgId, creditCharge, sessionId, treeId, STATUS_END_OF_FILE);
            int toRead = Math.min(len, avail);
            ByteBuffer resp = allocHeader(CMD_READ, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 16 + toRead);
            resp.putShort(64, (short) 17);
            resp.put(66, (byte) 80);
            resp.putInt(68, toRead);
            resp.position(80);
            resp.put(pr, h.pipeReadOffset, toRead);
            h.pipeReadOffset += toRead;
            return resp.array();
        }
        if (h == null || h.isDir) return buildError(CMD_READ, msgId, creditCharge, sessionId, treeId, STATUS_FILE_CLOSED);
        if (len > 1048576) len = 1048576;

        try {
            if (h.raf == null) h.raf = new RandomAccessFile(h.file, readOnly ? "r" : "rw");
            long fileLen = h.raf.length();
            if (offset >= fileLen) return buildError(CMD_READ, msgId, creditCharge, sessionId, treeId, STATUS_END_OF_FILE);
            int toRead = (int) Math.min(len, fileLen - offset);
            byte[] buf = new byte[toRead];
            h.raf.seek(offset);
            int n = h.raf.read(buf);
            if (n <= 0) return buildError(CMD_READ, msgId, creditCharge, sessionId, treeId, STATUS_END_OF_FILE);
            NasService.totalDownloadBytes.addAndGet(n);

            ByteBuffer resp = allocHeader(CMD_READ, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 16 + n);
            resp.putShort(64, (short) 17);
            resp.put(66, (byte) 80);
            resp.putInt(68, n);
            resp.position(80);
            resp.put(buf, 0, n);
            return resp.array();
        } catch (IOException e) {
            return buildError(CMD_READ, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
        }
    }

    private byte[] handleWrite(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        OpenHandle ph = st.handles.get(req.getLong(64 + 16));
        if (ph != null && ph.isPipe) {
            int dataOff = req.getShort(64 + 2) & 0xFFFF;
            int dataLen = req.getInt(64 + 4);
            if (dataOff > 0 && dataLen > 0 && dataOff + dataLen <= req.limit()) {
                ph.pipeResponse = processDceRpc(Arrays.copyOfRange(req.array(), dataOff, dataOff + dataLen));
                ph.pipeReadOffset = 0;
            }
            ByteBuffer resp = allocHeader(CMD_WRITE, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 17);
            resp.putShort(64, (short) 17);
            resp.putInt(68, dataLen);
            return resp.array();
        }
        if (readOnly) return buildError(CMD_WRITE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
        int dataOff = req.getShort(64 + 2) & 0xFFFF;
        int len = req.getInt(64 + 4);
        long offset = req.getLong(64 + 8);
        long fid = req.getLong(64 + 16);
        OpenHandle h = st.handles.get(fid);
        if (h == null || h.isDir) return buildError(CMD_WRITE, msgId, creditCharge, sessionId, treeId, STATUS_FILE_CLOSED);
        if (dataOff + len > req.limit()) len = Math.max(0, req.limit() - dataOff);

        try {
            if (h.raf == null) h.raf = new RandomAccessFile(h.file, "rw");
            h.raf.seek(offset);
            h.raf.write(req.array(), dataOff, len);
            NasService.totalUploadBytes.addAndGet(len);

            ByteBuffer resp = allocHeader(CMD_WRITE, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 17);
            resp.putShort(64, (short) 17);
            resp.putInt(68, len);
            return resp.array();
        } catch (IOException e) {
            return buildError(CMD_WRITE, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
        }
    }

    private byte[] handleSetInfo(ConnState st, ByteBuffer req, long msgId, int creditCharge, long sessionId, int treeId) {
        if (readOnly) return buildError(CMD_SET_INFO, msgId, creditCharge, sessionId, treeId, STATUS_ACCESS_DENIED);
        int infoType = req.get(64 + 2) & 0xFF;
        int infoClass = req.get(64 + 3) & 0xFF;
        int bufLen = req.getInt(64 + 4);
        int bufOff = req.getShort(64 + 8) & 0xFFFF;
        long fid = req.getLong(64 + 16);
        OpenHandle h = st.handles.get(fid);
        if (h == null) return buildError(CMD_SET_INFO, msgId, creditCharge, sessionId, treeId, STATUS_FILE_CLOSED);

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
        return buildSimpleStatus(CMD_SET_INFO, msgId, creditCharge, sessionId, treeId, STATUS_SUCCESS, 2);
    }

    private ByteBuffer allocHeader(int cmd, long msgId, int creditCharge, long sessionId, int treeId, int status, int bodyLen) {
        ByteBuffer bb = ByteBuffer.allocate(64 + bodyLen).order(ByteOrder.LITTLE_ENDIAN);
        bb.put(0, (byte) 0xFE);
        bb.put(1, (byte) 'S');
        bb.put(2, (byte) 'M');
        bb.put(3, (byte) 'B');
        bb.putShort(4, (short) 64);
        bb.putShort(6, (short) Math.max(1, creditCharge));
        bb.putInt(8, status);
        bb.putShort(12, (short) cmd);
        bb.putShort(14, (short) Math.max(32, creditCharge)); // Credits granted
        bb.putInt(16, SMB2_FLAGS_SERVER_TO_REDIR);
        bb.putLong(24, msgId);
        bb.putInt(36, treeId);
        bb.putLong(40, sessionId);
        return bb;
    }

    private byte[] buildSimpleStatus(int cmd, long msgId, int creditCharge, long sessionId, int treeId, int status, int structSize) {
        ByteBuffer bb = allocHeader(cmd, msgId, creditCharge, sessionId, treeId, status, structSize);
        bb.putShort(64, (short) structSize);
        return bb.array();
    }

    private byte[] buildError(int cmd, long msgId, int creditCharge, long sessionId, int treeId, int status) {
        ByteBuffer bb = allocHeader(cmd, msgId, creditCharge, sessionId, treeId, status, 9);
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
            if (appContext != null) {
                NasMountManager.ResolvedTarget rt = NasMountManager.resolve(
                        appContext, rootDir, readOnly, NasMountManager.PROTO_SMB, "ALL", rel, false);
                if (rt != null && rt.file != null) return rt.file;
            }
            File target = rel.isEmpty() ? rootDir : new File(rootDir, rel);
            String rootCan = rootDir.getCanonicalPath();
            String tarCan = target.getCanonicalPath();
            if (tarCan.equals(rootCan) || tarCan.startsWith(rootCan + File.separator)) return target;
            String rootAbs = rootDir.getAbsolutePath();
            String tarAbs = target.getAbsolutePath();
            if (tarAbs.equals(rootAbs) || tarAbs.startsWith(rootAbs + File.separator)) return target;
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

    // ---- Pure-Java NTLMv2 Crypto Primitives (MD4, HMAC-MD5, RC4) ----

    private static byte[] hmacMd5(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacMD5");
            mac.init(new SecretKeySpec(key, "HmacMD5"));
            return mac.doFinal(data);
        } catch (Exception e) {
            return new byte[16];
        }
    }

    private static byte[] rc4(byte[] key, byte[] data) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) s[i] = i;
        int j = 0;
        for (int i = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) & 0xFF;
            int tmp = s[i]; s[i] = s[j]; s[j] = tmp;
        }
        byte[] out = new byte[data.length];
        int i = 0; j = 0;
        for (int k = 0; k < data.length; k++) {
            i = (i + 1) & 0xFF;
            j = (j + s[i]) & 0xFF;
            int tmp = s[i]; s[i] = s[j]; s[j] = tmp;
            out[k] = (byte) (data[k] ^ s[(s[i] + s[j]) & 0xFF]);
        }
        return out;
    }

    private static byte[] md4(byte[] input) {
        int bitLen = input.length * 8;
        int padLen = ((56 - ((input.length + 1) % 64)) + 64) % 64;
        byte[] msg = new byte[input.length + 1 + padLen + 8];
        System.arraycopy(input, 0, msg, 0, input.length);
        msg[input.length] = (byte) 0x80;
        ByteBuffer.wrap(msg, msg.length - 8, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(bitLen);

        int a = 0x67452301, b = 0xEFCDAB89, c = 0x98BADCFE, d = 0x10325476;
        int[] x = new int[16];
        for (int off = 0; off < msg.length; off += 64) {
            ByteBuffer blk = ByteBuffer.wrap(msg, off, 64).slice().order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 16; i++) x[i] = blk.getInt(i * 4);
            int aa = a, bb = b, cc = c, dd = d;

            // Round 1
            a = rotl(a + ((b & c) | (~b & d)) + x[0], 3);
            d = rotl(d + ((a & b) | (~a & c)) + x[1], 7);
            c = rotl(c + ((d & a) | (~d & b)) + x[2], 11);
            b = rotl(b + ((c & d) | (~c & a)) + x[3], 19);
            a = rotl(a + ((b & c) | (~b & d)) + x[4], 3);
            d = rotl(d + ((a & b) | (~a & c)) + x[5], 7);
            c = rotl(c + ((d & a) | (~d & b)) + x[6], 11);
            b = rotl(b + ((c & d) | (~c & a)) + x[7], 19);
            a = rotl(a + ((b & c) | (~b & d)) + x[8], 3);
            d = rotl(d + ((a & b) | (~a & c)) + x[9], 7);
            c = rotl(c + ((d & a) | (~d & b)) + x[10], 11);
            b = rotl(b + ((c & d) | (~c & a)) + x[11], 19);
            a = rotl(a + ((b & c) | (~b & d)) + x[12], 3);
            d = rotl(d + ((a & b) | (~a & c)) + x[13], 7);
            c = rotl(c + ((d & a) | (~d & b)) + x[14], 11);
            b = rotl(b + ((c & d) | (~c & a)) + x[15], 19);

            // Round 2
            a = rotl(a + ((b & c) | (b & d) | (c & d)) + x[0] + 0x5A827999, 3);
            d = rotl(d + ((a & b) | (a & c) | (b & c)) + x[4] + 0x5A827999, 5);
            c = rotl(c + ((d & a) | (d & b) | (a & b)) + x[8] + 0x5A827999, 9);
            b = rotl(b + ((c & d) | (c & a) | (d & a)) + x[12] + 0x5A827999, 13);
            a = rotl(a + ((b & c) | (b & d) | (c & d)) + x[1] + 0x5A827999, 3);
            d = rotl(d + ((a & b) | (a & c) | (b & c)) + x[5] + 0x5A827999, 5);
            c = rotl(c + ((d & a) | (d & b) | (a & b)) + x[9] + 0x5A827999, 9);
            b = rotl(b + ((c & d) | (c & a) | (d & a)) + x[13] + 0x5A827999, 13);
            a = rotl(a + ((b & c) | (b & d) | (c & d)) + x[2] + 0x5A827999, 3);
            d = rotl(d + ((a & b) | (a & c) | (b & c)) + x[6] + 0x5A827999, 5);
            c = rotl(c + ((d & a) | (d & b) | (a & b)) + x[10] + 0x5A827999, 9);
            b = rotl(b + ((c & d) | (c & a) | (d & a)) + x[14] + 0x5A827999, 13);
            a = rotl(a + ((b & c) | (b & d) | (c & d)) + x[3] + 0x5A827999, 3);
            d = rotl(d + ((a & b) | (a & c) | (b & c)) + x[7] + 0x5A827999, 5);
            c = rotl(c + ((d & a) | (d & b) | (a & b)) + x[11] + 0x5A827999, 9);
            b = rotl(b + ((c & d) | (c & a) | (d & a)) + x[15] + 0x5A827999, 13);

            // Round 3
            a = rotl(a + (b ^ c ^ d) + x[0] + 0x6ED9EBA1, 3);
            d = rotl(d + (a ^ b ^ c) + x[8] + 0x6ED9EBA1, 9);
            c = rotl(c + (d ^ a ^ b) + x[4] + 0x6ED9EBA1, 11);
            b = rotl(b + (c ^ d ^ a) + x[12] + 0x6ED9EBA1, 15);
            a = rotl(a + (b ^ c ^ d) + x[2] + 0x6ED9EBA1, 3);
            d = rotl(d + (a ^ b ^ c) + x[10] + 0x6ED9EBA1, 9);
            c = rotl(c + (d ^ a ^ b) + x[6] + 0x6ED9EBA1, 11);
            b = rotl(b + (c ^ d ^ a) + x[14] + 0x6ED9EBA1, 15);
            a = rotl(a + (b ^ c ^ d) + x[1] + 0x6ED9EBA1, 3);
            d = rotl(d + (a ^ b ^ c) + x[9] + 0x6ED9EBA1, 9);
            c = rotl(c + (d ^ a ^ b) + x[5] + 0x6ED9EBA1, 11);
            b = rotl(b + (c ^ d ^ a) + x[13] + 0x6ED9EBA1, 15);
            a = rotl(a + (b ^ c ^ d) + x[3] + 0x6ED9EBA1, 3);
            d = rotl(d + (a ^ b ^ c) + x[11] + 0x6ED9EBA1, 9);
            c = rotl(c + (d ^ a ^ b) + x[7] + 0x6ED9EBA1, 11);
            b = rotl(b + (c ^ d ^ a) + x[15] + 0x6ED9EBA1, 15);

            a += aa; b += bb; c += cc; d += dd;
        }
        ByteBuffer out = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(a); out.putInt(b); out.putInt(c); out.putInt(d);
        return out.array();
    }

    private static int rotl(int v, int s) {
        return (v << s) | (v >>> (32 - s));
    }
}
