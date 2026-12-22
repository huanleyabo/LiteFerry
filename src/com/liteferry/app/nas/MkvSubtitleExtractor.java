package com.liteferry.app.nas;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 轻量纯 Java 视频字幕与音轨检测器（零外部依赖）：
 * - 解析 MKV / WebM (EBML) 的 Tracks 获取内挂字幕轨（SRT / ASS / SSA / WebVTT）及音频编码（AAC / Opus / E-AC-3 / DTS 等）
 * - 流式扫描 MKV Cluster 提取指定内挂字幕轨并实时转换为标准 WebVTT（跳过音视频帧载荷，低内存高速度）
 * - 自动扫描同目录外挂 .srt / .vtt / .ass / .ssa 字幕并实时转为 WebVTT
 */
public final class MkvSubtitleExtractor {

    private static final long ID_EBML = 0x1A45DFA3L;
    private static final long ID_SEGMENT = 0x18538067L;
    private static final long ID_INFO = 0x1549A966L;
    private static final long ID_TIMECODE_SCALE = 0x2AD7B1L;
    private static final long ID_TRACKS = 0x1654AE6BL;
    private static final long ID_TRACK_ENTRY = 0xAEL;
    private static final long ID_TRACK_NUMBER = 0xD7L;
    private static final long ID_TRACK_TYPE = 0x83L;
    private static final long ID_CODEC_ID = 0x86L;
    private static final long ID_NAME = 0x536EL;
    private static final long ID_LANGUAGE = 0x22B59CL;
    private static final long ID_LANGUAGE_BCP47 = 0x22B59DL;
    private static final long ID_CLUSTER = 0x1F43B675L;
    private static final long ID_CLUSTER_TIMECODE = 0xE7L;
    private static final long ID_SIMPLE_BLOCK = 0xA3L;
    private static final long ID_BLOCK_GROUP = 0xA0L;
    private static final long ID_BLOCK = 0xA1L;
    private static final long ID_BLOCK_DURATION = 0x9BL;

    public static final class SubTrack {
        public final String type;      // "mkv" or "ext"
        public final int trackNumber;  // for mkv
        public final String fileName;  // for ext
        public final String label;
        public final String lang;
        public final String codec;

        public SubTrack(String type, int trackNumber, String fileName, String label, String lang, String codec) {
            this.type = type;
            this.trackNumber = trackNumber;
            this.fileName = fileName;
            this.label = label;
            this.lang = lang;
            this.codec = codec;
        }
    }

    public static final class MediaProbe {
        public final List<SubTrack> subtitles = new ArrayList<>();
        public final List<String> audioCodecs = new ArrayList<>();
        public long timecodeScale = 1000000L;
    }

    private static final class Cue implements Comparable<Cue> {
        final long startMs;
        long endMs;
        final String text;

        Cue(long startMs, long endMs, String text) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.text = text;
        }

        @Override
        public int compareTo(Cue o) {
            return Long.compare(this.startMs, o.startMs);
        }
    }

    public static MediaProbe probe(File videoFile) {
        MediaProbe probe = new MediaProbe();
        if (videoFile == null || !videoFile.isFile()) return probe;

        String nameLower = videoFile.getName().toLowerCase(Locale.US);
        if (nameLower.endsWith(".mkv") || nameLower.endsWith(".webm") || nameLower.endsWith(".mka")) {
            probeMkvHeader(videoFile, probe);
        }

        // Scan same directory for external subtitles matching video base name
        File parent = videoFile.getParentFile();
        if (parent != null && parent.isDirectory()) {
            String baseName = videoFile.getName();
            int dot = baseName.lastIndexOf('.');
            if (dot > 0) baseName = baseName.substring(0, dot);
            String baseLower = baseName.toLowerCase(Locale.US);
            File[] siblings = parent.listFiles();
            if (siblings != null) {
                for (File f : siblings) {
                    if (!f.isFile()) continue;
                    String fn = f.getName();
                    String fnLow = fn.toLowerCase(Locale.US);
                    if (!(fnLow.endsWith(".srt") || fnLow.endsWith(".vtt") || fnLow.endsWith(".ass") || fnLow.endsWith(".ssa"))) {
                        continue;
                    }
                    if (fnLow.startsWith(baseLower)) {
                        String ext = fnLow.substring(fnLow.lastIndexOf('.') + 1).toUpperCase(Locale.US);
                        probe.subtitles.add(new SubTrack("ext", -1, fn, "外挂 · " + fn, "und", ext));
                    }
                }
            }
        }
        return probe;
    }

    private static void probeMkvHeader(File file, MediaProbe probe) {
        try (CountingInputStream in = new CountingInputStream(new BufferedInputStream(new FileInputStream(file), 65536))) {
            long fileLen = file.length();
            boolean foundTracks = false;
            int topElements = 0;
            // Read top-level EBML & Segment; stop as soon as we hit first Cluster after finding Tracks
            while (in.pos < fileLen && topElements < 16) {
                long id = readElementId(in);
                if (id < 0) break;
                long size = readVintSize(in);
                if (size < 0) break;
                topElements++;
                if (id == ID_EBML) {
                    skipFully(in, size);
                } else if (id == ID_SEGMENT) {
                    long segEnd = (size == Long.MAX_VALUE) ? fileLen : Math.min(fileLen, in.pos + size);
                    int subCount = 0;
                    while (in.pos < segEnd && subCount < 64) {
                        long cid = readElementId(in);
                        if (cid < 0) break;
                        long csize = readVintSize(in);
                        if (csize < 0) break;
                        subCount++;
                        if (cid == ID_INFO) {
                            parseInfo(in, csize, probe);
                        } else if (cid == ID_TRACKS) {
                            parseTracks(in, csize, probe);
                            foundTracks = true;
                        } else if (cid == ID_CLUSTER) {
                            // Tracks normally appear before first Cluster; if already found, stop immediately!
                            if (foundTracks) return;
                            // Otherwise stop scanning after 12 MB to stay instant
                            if (in.pos > 12L * 1024 * 1024) return;
                            skipFully(in, csize);
                        } else {
                            skipFully(in, csize);
                        }
                    }
                    return;
                } else {
                    skipFully(in, size);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void parseInfo(CountingInputStream in, long size, MediaProbe probe) throws IOException {
        long end = in.pos + size;
        while (in.pos < end) {
            long id = readElementId(in);
            if (id < 0) break;
            long sz = readVintSize(in);
            if (sz < 0) break;
            if (id == ID_TIMECODE_SCALE && sz <= 8) {
                long v = readUnsignedInt(in, (int) sz);
                if (v > 0) probe.timecodeScale = v;
            } else {
                skipFully(in, sz);
            }
        }
    }

    private static void parseTracks(CountingInputStream in, long size, MediaProbe probe) throws IOException {
        long end = in.pos + size;
        int subIdx = 0;
        while (in.pos < end) {
            long id = readElementId(in);
            if (id < 0) break;
            long sz = readVintSize(in);
            if (sz < 0) break;
            if (id == ID_TRACK_ENTRY) {
                long teEnd = in.pos + sz;
                int trackNum = -1;
                int trackType = -1;
                String codecId = "";
                String name = "";
                String lang = "";
                while (in.pos < teEnd) {
                    long tid = readElementId(in);
                    if (tid < 0) break;
                    long tsz = readVintSize(in);
                    if (tsz < 0) break;
                    if (tid == ID_TRACK_NUMBER && tsz <= 4) {
                        trackNum = (int) readUnsignedInt(in, (int) tsz);
                    } else if (tid == ID_TRACK_TYPE && tsz <= 4) {
                        trackType = (int) readUnsignedInt(in, (int) tsz);
                    } else if (tid == ID_CODEC_ID && tsz < 128) {
                        codecId = readString(in, (int) tsz);
                    } else if (tid == ID_NAME && tsz < 256) {
                        name = readString(in, (int) tsz);
                    } else if ((tid == ID_LANGUAGE || tid == ID_LANGUAGE_BCP47) && tsz < 64) {
                        if (lang.isEmpty() || tid == ID_LANGUAGE_BCP47) lang = readString(in, (int) tsz);
                        else skipFully(in, tsz);
                    } else {
                        skipFully(in, tsz);
                    }
                }
                if (trackType == 2 && !codecId.isEmpty()) {
                    // Audio track
                    if (!probe.audioCodecs.contains(codecId)) probe.audioCodecs.add(codecId);
                } else if (trackType == 17 && trackNum > 0 && isSupportedTextSubtitle(codecId)) {
                    // Subtitle track (17 = Subtitle)
                    subIdx++;
                    String shortCodec = codecId.replace("S_TEXT/", "");
                    String display = !name.isEmpty()
                            ? name
                            : ("内挂字幕 " + subIdx + (!lang.isEmpty() ? " (" + lang + ")" : ""));
                    probe.subtitles.add(new SubTrack("mkv", trackNum, "", display + " [" + shortCodec + "]",
                            lang.isEmpty() ? "und" : lang, codecId));
                }
            } else {
                skipFully(in, sz);
            }
        }
    }

    private static boolean isSupportedTextSubtitle(String codecId) {
        if (codecId == null) return false;
        String c = codecId.toUpperCase(Locale.US);
        return c.equals("S_TEXT/UTF8") || c.equals("S_TEXT/ASS") || c.equals("S_TEXT/SSA")
                || c.equals("S_TEXT/WEBVTT") || c.equals("S_ASS") || c.equals("S_SSA");
    }

    /**
     * 从 MKV 文件中提取指定 trackNumber 的内挂字幕并转为 WebVTT 文本
     */
    public static String extractMkvTrackToVtt(File file, int targetTrack) throws IOException {
        MediaProbe probe = probe(file);
        long scale = probe.timecodeScale;
        boolean isAss = false;
        for (SubTrack st : probe.subtitles) {
            if ("mkv".equals(st.type) && st.trackNumber == targetTrack) {
                String c = st.codec.toUpperCase(Locale.US);
                isAss = c.contains("ASS") || c.contains("SSA");
                break;
            }
        }

        List<Cue> cues = new ArrayList<>();
        try (CountingInputStream in = new CountingInputStream(new BufferedInputStream(new FileInputStream(file), 131072))) {
            long fileLen = file.length();
            while (in.pos < fileLen) {
                long id = readElementId(in);
                if (id < 0) break;
                long size = readVintSize(in);
                if (size < 0) break;
                if (id == ID_SEGMENT) {
                    long segEnd = (size == Long.MAX_VALUE) ? fileLen : Math.min(fileLen, in.pos + size);
                    while (in.pos < segEnd) {
                        long cid = readElementId(in);
                        if (cid < 0) break;
                        long csize = readVintSize(in);
                        if (csize < 0) break;
                        if (cid == ID_CLUSTER) {
                            long clusterEnd = (csize == Long.MAX_VALUE) ? segEnd : Math.min(segEnd, in.pos + csize);
                            parseClusterForSubtitles(in, clusterEnd, targetTrack, scale, isAss, cues);
                        } else {
                            skipFully(in, csize);
                        }
                    }
                    break;
                } else {
                    skipFully(in, size);
                }
            }
        }

        Collections.sort(cues);
        for (int i = 0; i < cues.size(); i++) {
            Cue c = cues.get(i);
            if (c.endMs <= c.startMs) {
                long fallback = c.startMs + 3500L;
                if (i + 1 < cues.size() && cues.get(i + 1).startMs > c.startMs) {
                    fallback = Math.min(fallback, cues.get(i + 1).startMs - 50L);
                }
                c.endMs = Math.max(c.startMs + 500L, fallback);
            }
        }

        StringBuilder vtt = new StringBuilder("WEBVTT\n\n");
        for (Cue c : cues) {
            if (c.text == null || c.text.isEmpty()) continue;
            vtt.append(formatVttTime(c.startMs)).append(" --> ").append(formatVttTime(c.endMs)).append('\n');
            vtt.append(c.text).append("\n\n");
        }
        return vtt.toString();
    }

    private static void parseClusterForSubtitles(CountingInputStream in, long clusterEnd, int targetTrack,
                                                 long scale, boolean isAss, List<Cue> cues) throws IOException {
        long clusterTime = 0;
        while (in.pos < clusterEnd) {
            long id = readElementId(in);
            if (id < 0) break;
            long sz = readVintSize(in);
            if (sz < 0) break;
            if (id == ID_CLUSTER_TIMECODE && sz <= 8) {
                clusterTime = readUnsignedInt(in, (int) sz);
            } else if (id == ID_SIMPLE_BLOCK) {
                parseBlockPayload(in, sz, clusterTime, -1L, targetTrack, scale, isAss, cues);
            } else if (id == ID_BLOCK_GROUP) {
                long bgEnd = Math.min(clusterEnd, in.pos + sz);
                byte[] blockBytes = null;
                long durationTicks = -1L;
                while (in.pos < bgEnd) {
                    long bid = readElementId(in);
                    if (bid < 0) break;
                    long bsz = readVintSize(in);
                    if (bsz < 0) break;
                    if (bid == ID_BLOCK) {
                        // Peek track vint quickly
                        long bStart = in.pos;
                        int trk = (int) readVintSize(in);
                        long rem = bsz - (in.pos - bStart);
                        if (trk == targetTrack && rem > 3 && rem < 65536) {
                            blockBytes = readBytes(in, (int) rem);
                        } else {
                            skipFully(in, rem);
                        }
                    } else if (bid == ID_BLOCK_DURATION && bsz <= 8) {
                        durationTicks = readUnsignedInt(in, (int) bsz);
                    } else {
                        skipFully(in, bsz);
                    }
                }
                if (blockBytes != null && blockBytes.length >= 3) {
                    int relTime = (short) (((blockBytes[0] & 0xFF) << 8) | (blockBytes[1] & 0xFF));
                    long startMs = ((clusterTime + relTime) * scale) / 1000000L;
                    long endMs = durationTicks > 0 ? startMs + ((durationTicks * scale) / 1000000L) : -1L;
                    String raw = new String(blockBytes, 3, blockBytes.length - 3, StandardCharsets.UTF_8);
                    String cleaned = cleanSubtitleText(raw, isAss);
                    if (!cleaned.isEmpty()) cues.add(new Cue(Math.max(0, startMs), endMs, cleaned));
                }
            } else {
                skipFully(in, sz);
            }
        }
    }

    private static void parseBlockPayload(CountingInputStream in, long sz, long clusterTime, long durationTicks,
                                          int targetTrack, long scale, boolean isAss, List<Cue> cues) throws IOException {
        long startPos = in.pos;
        int trk = (int) readVintSize(in);
        long rem = sz - (in.pos - startPos);
        if (trk != targetTrack || rem < 3 || rem > 65536) {
            skipFully(in, rem);
            return;
        }
        byte[] rest = readBytes(in, (int) rem);
        int relTime = (short) (((rest[0] & 0xFF) << 8) | (rest[1] & 0xFF));
        long startMs = ((clusterTime + relTime) * scale) / 1000000L;
        long endMs = durationTicks > 0 ? startMs + ((durationTicks * scale) / 1000000L) : -1L;
        String raw = new String(rest, 3, rest.length - 3, StandardCharsets.UTF_8);
        String cleaned = cleanSubtitleText(raw, isAss);
        if (!cleaned.isEmpty()) cues.add(new Cue(Math.max(0, startMs), endMs, cleaned));
    }

    /**
     * 将外挂 .srt / .ass / .ssa / .vtt 文件转换为标准 WebVTT
     */
    public static String convertExternalSubtitleToVtt(File subFile) throws IOException {
        String nameLow = subFile.getName().toLowerCase(Locale.US);
        String raw = readTextSmart(subFile);
        if (nameLow.endsWith(".vtt")) {
            return raw.startsWith("WEBVTT") ? raw : ("WEBVTT\n\n" + raw);
        }
        if (nameLow.endsWith(".ass") || nameLow.endsWith(".ssa")) {
            return convertAssFileToVtt(raw);
        }
        // SRT -> WebVTT
        StringBuilder out = new StringBuilder("WEBVTT\n\n");
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.contains("-->")) {
                out.append(t.replace(',', '.')).append('\n');
            } else {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    private static String convertAssFileToVtt(String raw) {
        StringBuilder out = new StringBuilder("WEBVTT\n\n");
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String line : lines) {
            if (!line.startsWith("Dialogue:")) continue;
            String body = line.substring(9).trim();
            // Standard ASS Dialogue has 9 commas before Text
            String[] parts = body.split(",", 10);
            if (parts.length < 10) continue;
            long startMs = parseAssTime(parts[1].trim());
            long endMs = parseAssTime(parts[2].trim());
            String text = cleanAssFormatting(parts[9]);
            if (startMs >= 0 && endMs > startMs && !text.isEmpty()) {
                out.append(formatVttTime(startMs)).append(" --> ").append(formatVttTime(endMs)).append('\n');
                out.append(text).append("\n\n");
            }
        }
        return out.toString();
    }

    private static long parseAssTime(String s) {
        try {
            String[] hms = s.split(":");
            if (hms.length != 3) return -1;
            long h = Long.parseLong(hms[0]);
            long m = Long.parseLong(hms[1]);
            double sec = Double.parseDouble(hms[2]);
            return h * 3600000L + m * 60000L + Math.round(sec * 1000.0);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String cleanSubtitleText(String raw, boolean isAss) {
        if (raw == null) return "";
        String s = raw.trim();
        if (isAss) {
            // In MKV S_TEXT/ASS blocks, payload format is: ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text (8 commas)
            String[] parts = s.split(",", 9);
            if (parts.length == 9) s = parts[8];
            return cleanAssFormatting(s);
        }
        return s.replace("\r\n", "\n").replace('\r', '\n').trim();
    }

    private static String cleanAssFormatting(String s) {
        if (s == null) return "";
        // Remove {\...} override tags
        StringBuilder sb = new StringBuilder(s.length());
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{') { depth++; continue; }
            if (c == '}' && depth > 0) { depth--; continue; }
            if (depth == 0) sb.append(c);
        }
        return sb.toString()
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " ")
                .trim();
    }

    private static String formatVttTime(long ms) {
        if (ms < 0) ms = 0;
        long h = ms / 3600000L;
        long m = (ms % 3600000L) / 60000L;
        long s = (ms % 60000L) / 1000L;
        long rem = ms % 1000L;
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", h, m, s, rem);
    }

    private static String readTextSmart(File f) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0 && total < 4 * 1024 * 1024) {
                baos.write(buf, 0, n);
                total += n;
            }
        }
        byte[] data = baos.toByteArray();
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
            return new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
        }
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            return new String(data, 2, data.length - 2, StandardCharsets.UTF_16LE);
        }
        String utf8 = new String(data, StandardCharsets.UTF_8);
        if (!utf8.contains("\uFFFD")) return utf8;
        try {
            return new String(data, "GBK");
        } catch (Throwable ignored) {
            return utf8;
        }
    }

    // ---- Low-level EBML VINT reader ----
    private static final class CountingInputStream extends InputStream {
        private final InputStream in;
        long pos = 0;

        CountingInputStream(InputStream in) { this.in = in; }

        @Override public int read() throws IOException {
            int r = in.read();
            if (r >= 0) pos++;
            return r;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            int r = in.read(b, off, len);
            if (r > 0) pos += r;
            return r;
        }

        @Override public long skip(long n) throws IOException {
            long r = in.skip(n);
            if (r > 0) pos += r;
            return r;
        }

        @Override public void close() throws IOException { in.close(); }
    }

    private static long readElementId(CountingInputStream in) throws IOException {
        int b = in.read();
        if (b < 0) return -1;
        int mask = 0x80;
        int len = 1;
        while (len <= 4 && (b & mask) == 0) {
            mask >>= 1;
            len++;
        }
        if (len > 4) return -1;
        long val = b;
        for (int i = 1; i < len; i++) {
            int nb = in.read();
            if (nb < 0) return -1;
            val = (val << 8) | nb;
        }
        return val;
    }

    private static long readVintSize(CountingInputStream in) throws IOException {
        int b = in.read();
        if (b < 0) return -1;
        int mask = 0x80;
        int len = 1;
        while (len <= 8 && (b & mask) == 0) {
            mask >>= 1;
            len++;
        }
        if (len > 8) return -1;
        long val = b & (~mask);
        boolean allOnes = (val == (mask - 1));
        for (int i = 1; i < len; i++) {
            int nb = in.read();
            if (nb < 0) return -1;
            if (nb != 0xFF) allOnes = false;
            val = (val << 8) | nb;
        }
        return allOnes ? Long.MAX_VALUE : val;
    }

    private static long readUnsignedInt(CountingInputStream in, int len) throws IOException {
        long v = 0;
        for (int i = 0; i < len; i++) {
            int b = in.read();
            if (b < 0) break;
            v = (v << 8) | b;
        }
        return v;
    }

    private static String readString(CountingInputStream in, int len) throws IOException {
        byte[] buf = readBytes(in, len);
        int end = buf.length;
        while (end > 0 && buf[end - 1] == 0) end--;
        return new String(buf, 0, end, StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(CountingInputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r <= 0) break;
            off += r;
        }
        return buf;
    }

    private static void skipFully(CountingInputStream in, long n) throws IOException {
        long rem = n;
        while (rem > 0) {
            long s = in.skip(rem);
            if (s <= 0) {
                if (in.read() < 0) break;
                rem--;
            } else {
                rem -= s;
            }
        }
    }
}
