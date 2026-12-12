package com.liteferry.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import java.nio.charset.StandardCharsets;

public class QrCodeGenerator {
    private static final int[] DATA_CW_M = {0, 16, 28, 44, 64, 86, 108};
    private static final int[] EC_CW_M = {0, 10, 16, 26, 18, 24, 16};
    private static final int[] NUM_BLOCKS_M = {0, 1, 1, 1, 2, 2, 4};
    private static final int[][] ALIGN_POS = {
            {}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}
    };

    public static boolean[][] encodeMatrix(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        for (int v = 1; v <= 6; v++) {
            if (4 + 8 + data.length * 8 <= DATA_CW_M[v] * 8) {
                version = v;
                break;
            }
        }
        if (version == -1) throw new IllegalArgumentException("二维码内容过长");

        int totalDataBytes = DATA_CW_M[version];
        byte[] dataCodewords = new byte[totalDataBytes];
        int bitPos = 0;
        bitPos = appendBits(dataCodewords, bitPos, 0b0100, 4);
        bitPos = appendBits(dataCodewords, bitPos, data.length, 8);
        for (byte b : data) bitPos = appendBits(dataCodewords, bitPos, b & 0xFF, 8);
        int totalBits = totalDataBytes * 8;
        bitPos = appendBits(dataCodewords, bitPos, 0, Math.min(4, totalBits - bitPos));
        while (bitPos % 8 != 0) bitPos++;
        int padIdx = 0;
        int[] padBytes = {0xEC, 0x11};
        while (bitPos < totalBits) {
            bitPos = appendBits(dataCodewords, bitPos, padBytes[padIdx & 1], 8);
            padIdx++;
        }

        int numBlocks = NUM_BLOCKS_M[version];
        int ecLen = EC_CW_M[version];
        int blockDataLen = totalDataBytes / numBlocks;
        byte[][] dataBlocks = new byte[numBlocks][blockDataLen];
        byte[][] ecBlocks = new byte[numBlocks][ecLen];
        int[] rsGen = rsGeneratorPoly(ecLen);

        for (int b = 0; b < numBlocks; b++) {
            System.arraycopy(dataCodewords, b * blockDataLen, dataBlocks[b], 0, blockDataLen);
            ecBlocks[b] = rsComputeRemainder(dataBlocks[b], rsGen);
        }

        byte[] finalCodewords = new byte[totalDataBytes + numBlocks * ecLen];
        int pos = 0;
        for (int i = 0; i < blockDataLen; i++)
            for (int b = 0; b < numBlocks; b++) finalCodewords[pos++] = dataBlocks[b][i];
        for (int i = 0; i < ecLen; i++)
            for (int b = 0; b < numBlocks; b++) finalCodewords[pos++] = ecBlocks[b][i];

        int size = version * 4 + 17;
        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunc = new boolean[size][size];

        drawFinder(modules, isFunc, 0, 0);
        drawFinder(modules, isFunc, size - 7, 0);
        drawFinder(modules, isFunc, 0, size - 7);

        for (int i = 8; i < size - 8; i++) {
            setFunc(modules, isFunc, i, 6, i % 2 == 0);
            setFunc(modules, isFunc, 6, i, i % 2 == 0);
        }
        int[] align = ALIGN_POS[version];
        for (int r : align) {
            for (int c : align) {
                if (isFunc[r][c]) continue;
                for (int dy = -2; dy <= 2; dy++)
                    for (int dx = -2; dx <= 2; dx++)
                        setFunc(modules, isFunc, c + dx, r + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
        for (int i = 0; i <= 8; i++) if (i != 6) { isFunc[8][i] = true; isFunc[i][8] = true; }
        for (int i = 0; i < 8; i++) {
            isFunc[8][size - 1 - i] = true;
            if (i < 7) isFunc[size - 1 - i][8] = true;
        }
        setFunc(modules, isFunc, 8, size - 8, true);

        int bitIdx = 0, totalCodeBits = finalCodewords.length * 8;
        boolean upward = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                int y = upward ? (size - 1 - vert) : vert;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!isFunc[y][x]) {
                        boolean bit = false;
                        if (bitIdx < totalCodeBits) {
                            bit = (((finalCodewords[bitIdx >>> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        modules[y][x] = bit;
                    }
                }
            }
            upward = !upward;
        }

        int bestMask = 0, bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            applyMask(modules, isFunc, mask);
            drawFormatBits(modules, mask);
            int p = penaltyScore(modules);
            if (p < bestPenalty) { bestPenalty = p; bestMask = mask; }
            applyMask(modules, isFunc, mask);
        }
        applyMask(modules, isFunc, bestMask);
        drawFormatBits(modules, bestMask);
        return modules;
    }

    public static Bitmap toBitmap(String text, int sizePx) {
        boolean[][] matrix = encodeMatrix(text);
        int n = matrix.length, quiet = 4, total = n + quiet * 2;
        int scale = Math.max(1, sizePx / total);
        int imgSize = total * scale;
        int[] pixels = new int[imgSize * imgSize];
        for (int i = 0; i < pixels.length; i++) pixels[i] = Color.WHITE;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (matrix[y][x]) {
                    int px = (x + quiet) * scale, py = (y + quiet) * scale;
                    for (int dy = 0; dy < scale; dy++) {
                        int rowOffset = (py + dy) * imgSize + px;
                        for (int dx = 0; dx < scale; dx++) pixels[rowOffset + dx] = Color.BLACK;
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize);
        return bmp;
    }

    private static int appendBits(byte[] buf, int bitPos, int val, int len) {
        for (int i = len - 1; i >= 0; i--) {
            if (((val >>> i) & 1) != 0) buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            bitPos++;
        }
        return bitPos;
    }

    private static void setFunc(boolean[][] m, boolean[][] f, int x, int y, boolean dark) {
        if (y >= 0 && y < m.length && x >= 0 && x < m.length) { m[y][x] = dark; f[y][x] = true; }
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int ox, int oy) {
        for (int dy = -1; dy <= 7; dy++) {
            for (int dx = -1; dx <= 7; dx++) {
                int x = ox + dx, y = oy + dy;
                if (x < 0 || x >= m.length || y < 0 || y >= m.length) continue;
                boolean dark = dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6 &&
                        (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx >= 2 && dx <= 4 && dy >= 2 && dy <= 4));
                setFunc(m, f, x, y, dark);
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] f, int mask) {
        int size = m.length;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (f[y][x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = (x * y) % 2 + (x * y) % 3 == 0; break;
                    case 6: invert = ((x * y) % 2 + (x * y) % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + (x * y) % 3) % 2 == 0; break;
                }
                if (invert) m[y][x] = !m[y][x];
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int mask) {
        int data = (0b00 << 3) | mask, rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412, size = m.length;
        for (int i = 0; i <= 5; i++) m[8][i] = ((bits >>> (14 - i)) & 1) != 0;
        m[8][7] = ((bits >>> 8) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[7][8] = ((bits >>> 6) & 1) != 0;
        for (int i = 9; i < 15; i++) m[14 - i][8] = ((bits >>> (14 - i)) & 1) != 0;
        for (int i = 0; i < 8; i++) m[8][size - 1 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) m[size - 15 + i][8] = ((bits >>> i) & 1) != 0;
        m[size - 8][8] = true;
    }

    private static int penaltyScore(boolean[][] m) {
        int n = m.length, score = 0;
        for (int y = 0; y < n; y++) {
            int run = 1;
            for (int x = 1; x < n; x++) {
                if (m[y][x] == m[y][x - 1]) { run++; if (run == 5) score += 3; else if (run > 5) score += 1; }
                else run = 1;
            }
        }
        for (int x = 0; x < n; x++) {
            int run = 1;
            for (int y = 1; y < n; y++) {
                if (m[y][x] == m[y - 1][x]) { run++; if (run == 5) score += 3; else if (run > 5) score += 1; }
                else run = 1;
            }
        }
        for (int y = 0; y < n - 1; y++)
            for (int x = 0; x < n - 1; x++)
                if (m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x] && m[y][x] == m[y + 1][x + 1]) score += 3;
        return score;
    }

    private static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static int[] rsGeneratorPoly(int degree) {
        int[] poly = new int[degree];
        poly[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                poly[j] = gfMul(poly[j], root);
                if (j + 1 < degree) poly[j] ^= poly[j + 1];
            }
            root = gfMul(root, 0x02);
        }
        return poly;
    }

    private static byte[] rsComputeRemainder(byte[] data, int[] gen) {
        int degree = gen.length;
        int[] rem = new int[degree];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, degree - 1);
            rem[degree - 1] = 0;
            for (int j = 0; j < degree; j++) rem[j] ^= gfMul(gen[j], factor);
        }
        byte[] out = new byte[degree];
        for (int i = 0; i < degree; i++) out[i] = (byte) rem[i];
        return out;
    }
}
