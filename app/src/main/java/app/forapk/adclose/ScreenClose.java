package app.forapk.adclose;

/** Matches short close labels inside a distinct, compact button. */
final class ScreenClose {
    private static final int COLUMNS = 32;
    private static final int ROWS = 12;
    private static final int SAME_BACKGROUND = 24;
    private static final int TEXT_CONTRAST = 105;
    private static final double MIN_SIMILARITY = .72;

    // Normalized silhouettes rendered with regular sans-serif fonts.
    // Each group includes Close, CLOSE, Dismiss, Skip ad and Skip.
    private static final String[] LABELS = {
            "000004380000047c000004c278f1c4034d932401841a340184321401fce214010582140305023482cd9b246e78f1c43c",
            "f8e1c09c092360b6091620a3081420810834108178e4108109841081090410810a0420810a1620a3093361b6f8e1cf9c",
            "002000800000000f00000011630d8e1194ab4aa110a940a131a902a163290ea1842908918429109194a90a9963090e07",
            "8000108c80000092a1010081d282d2839002528e83845198904453a0924252a1d7c2d49e200140040000400000004000",
            "003010f8000011863800100267331006c331907cc330f1c0c330f300c3311303673211ce130000300300000003000000",
            "000002180000027e0000024230f0c20348912201841a120184121201fcf2120104821203058212020c81226678f1e23c",
            "f9c1c01c792361b6083621830834318108241181f8e41181098411810b0411810a0431810b062182f9b36fb6f9e1cf1c",
            "004000000040000f0000001966048e11314b6a11114920113149221167492e1184492811884928118449280f67400607",
            "8000084e8000004ba0000041f3c1c94192024946838248c8824248d092424950d3434b4f208000060000000000000000",
            "00100c3c00000c4710000c036f118c03c3106c3ec3103ce0c3103cc0c3104cc067118cf71b00001c0300000003000000",
            "000002000000027c0000020630e0c20378b1f2038c12120184321201fc62120105821203058212020983320670f1e27c",
            "f1c3c0bc1a6660a6182420821824208118682081f8c83081198830811b0820811a0420811a0420831b266186f1e3cf9c",
            "004000070040000f00000011e64dae11a14b6a11114322112340221146402c1184402811884028118540280d67402607",
            "800008448000004b80000041d3c3c9418a0249c68b8248cc8a4248c88a424948f3c3ca4f000040000000400000004000",
            "00180438000004460000040377188403c318641ec1183c70c1186cc0c318c4c07f19847f010000000100000001000000",
    };
    private static final int[][] TEMPLATES = new int[LABELS.length][ROWS];

    static {
        for (int i = 0; i < LABELS.length; i++) {
            for (int row = 0; row < ROWS; row++) {
                TEMPLATES[i][row] = Integer.parseUnsignedInt(
                        LABELS[i].substring(row * 8, row * 8 + 8), 16);
            }
        }
    }

    static final class Match {
        final int x;
        final int y;
        final double similarity;

        Match(int x, int y, double similarity) {
            this.x = x;
            this.y = y;
            this.similarity = similarity;
        }
    }

    private final byte[] luminance;
    private final int width;
    private final int height;
    private final float scale;

    private ScreenClose(int[] pixels, int width, int height) {
        this.width = width;
        this.height = height;
        scale = Math.min(width, height) / 360f;
        int rows = rowsToRead(height);
        luminance = new byte[width * rows];
        for (int i = 0; i < luminance.length; i++) {
            int color = pixels[i];
            int red = (color >>> 16) & 255;
            int green = (color >>> 8) & 255;
            int blue = color & 255;
            luminance[i] = (byte) ((red * 54 + green * 183 + blue * 19) >> 8);
        }
    }

    static int rowsToRead(int height) {
        return Math.round(height * .24f);
    }

    static Match find(int[] pixels, int width, int height) {
        ScreenClose image = new ScreenClose(pixels, width, height);
        Match left = image.scan(0, width / 3);
        Match right = image.scan(width - width / 3, width);
        if (left == null) return right;
        if (right == null) return left;
        if (Math.abs(left.similarity - right.similarity) < .04) return null;
        return left.similarity > right.similarity ? left : right;
    }

    private Match scan(int from, int to) {
        Match best = null;
        int minWidth = Math.round(30 * scale);
        int maxWidth = Math.round(112 * scale);
        int edge = Math.max(2, Math.round(2 * scale));
        int step = Math.max(1, Math.round(1.5f * scale));
        int limit = Math.min(Math.round(height * .19f), luminance.length / width - 1);
        for (int y = edge; y < limit; y += step) {
            int x = from;
            while (x < to) {
                int left = x;
                int fill = pixel(x++, y);
                while (x < to && Math.abs(pixel(x, y) - fill) <= SAME_BACKGROUND) x++;
                int size = x - left;
                if (size < minWidth || size > maxWidth || left - edge < 0 || x + edge >= width
                        || Math.abs(pixel(left - edge, y) - fill) < 38
                        || Math.abs(pixel(x + edge, y) - fill) < 38) continue;
                Match match = inspect(left, x, y, fill);
                if (match != null && (best == null || match.similarity > best.similarity)) best = match;
            }
        }
        return best;
    }

    private Match inspect(int left, int right, int row, int fill) {
        int width = right - left;
        int marker = left + width / 7;
        int top = row;
        int bottom = row + 1;
        int minHeight = Math.round(14 * scale);
        int maxHeight = Math.round(38 * scale);
        int limit = luminance.length / this.width;
        while (top > 0 && row - top <= maxHeight && Math.abs(pixel(marker, top - 1) - fill) < 42) top--;
        while (bottom < limit && bottom - row <= maxHeight
                && Math.abs(pixel(marker, bottom) - fill) < 42) bottom++;
        int height = bottom - top;
        if (height < minHeight || height > maxHeight || width < height * 1.35f
                || width > height * 5.5f) return null;

        int x1 = left + width / 7;
        int x2 = right - width / 7;
        int y1 = top + height / 7;
        int y2 = bottom - height / 7;
        int inkLeft = x2;
        int inkRight = x1;
        int inkTop = y2;
        int inkBottom = y1;
        for (int y = y1; y < y2; y++) {
            for (int x = x1; x < x2; x++) {
                if (!isInk(x, y, fill)) continue;
                inkLeft = Math.min(inkLeft, x);
                inkRight = Math.max(inkRight, x + 1);
                inkTop = Math.min(inkTop, y);
                inkBottom = Math.max(inkBottom, y + 1);
            }
        }

        int inkWidth = inkRight - inkLeft;
        int inkHeight = inkBottom - inkTop;
        if (inkWidth < width * .31 || inkHeight < height * .26 || inkHeight > height * .62
                || inkWidth < inkHeight * 2 || inkWidth > inkHeight * 8
                || Math.abs(inkTop + inkBottom - top - bottom) > height * .25
                || Math.abs(inkLeft + inkRight - left - right) > width * .23) return null;
        int[] label = normalize(inkLeft, inkTop, inkWidth, inkHeight, fill);
        double similarity = 0;
        for (int[] template : TEMPLATES) {
            int matchingInk = 0;
            int totalInk = 0;
            for (int y = 0; y < ROWS; y++) {
                matchingInk += Integer.bitCount(label[y] & template[y]);
                totalInk += Integer.bitCount(label[y]) + Integer.bitCount(template[y]);
            }
            similarity = Math.max(similarity, 2.0 * matchingInk / totalInk);
        }
        return similarity >= MIN_SIMILARITY
                ? new Match((inkLeft + inkRight) / 2, (inkTop + inkBottom) / 2, similarity) : null;
    }

    private int[] normalize(int left, int top, int boxWidth, int boxHeight, int fill) {
        int[] rows = new int[ROWS];
        for (int y = 0; y < ROWS; y++) {
            for (int x = 0; x < COLUMNS; x++) {
                int dark = 0;
                for (int subY = 1; subY <= 3; subY += 2) {
                    for (int subX = 1; subX <= 3; subX += 2) {
                        int sampleX = left + ((x * 4 + subX) * boxWidth) / (COLUMNS * 4);
                        int sampleY = top + ((y * 4 + subY) * boxHeight) / (ROWS * 4);
                        if (isInk(sampleX, sampleY, fill)) dark++;
                    }
                }
                if (dark >= 2) rows[y] |= 1 << x;
            }
        }
        return rows;
    }

    private boolean isInk(int x, int y, int background) {
        int value = pixel(x, y);
        return background >= 128 ? background - value > TEXT_CONTRAST : value - background > TEXT_CONTRAST;
    }

    private int pixel(int x, int y) {
        return luminance[y * width + x] & 255;
    }
}
