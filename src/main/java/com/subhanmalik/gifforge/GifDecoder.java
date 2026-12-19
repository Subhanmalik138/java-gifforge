package com.subhanmalik.gifforge;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses GIF87a/89a streams and composites animation frames onto the
 * logical screen, honouring per-frame offsets, transparency and disposal
 * modes 1 (keep), 2 (restore to background) and 3 (restore to previous).
 *
 * <p>Parsing is strict where ambiguity would hide corruption — bad block
 * introducers, truncated sub-blocks, palette indices outside the active
 * colour table and LZW errors all fail with the byte offset — and lenient
 * where the spec allows variation: unknown extensions are skipped, and
 * trailing bytes after the trailer are ignored.
 */
public final class GifDecoder {

    /** One composited frame: what a viewer would show at this step. */
    public record DecodedFrame(RasterImage image, int delayCs, int disposal,
                               int left, int top, int width, int height,
                               boolean interlaced, int transparentIndex) {
    }

    /**
     * @param loopCount NETSCAPE2.0 loop count (0 = forever), or -1 when the
     *                  file has no looping extension
     */
    public record GifFile(String version, int width, int height, int loopCount,
                          int backgroundIndex, List<DecodedFrame> frames,
                          List<String> comments) {
    }

    private GifDecoder() {
    }

    public static GifFile decode(byte[] data) throws GifFormatException {
        Cursor cursor = new Cursor(data);
        String version = cursor.ascii(6);
        if (!version.equals("GIF87a") && !version.equals("GIF89a")) {
            throw new GifFormatException("not a GIF file (header '" + version + "')", 0);
        }
        int width = cursor.u16();
        int height = cursor.u16();
        if (width <= 0 || height <= 0) {
            throw new GifFormatException("invalid logical screen " + width + "x" + height, 6);
        }
        int packed = cursor.u8();
        int backgroundIndex = cursor.u8();
        cursor.u8(); // aspect ratio
        int[] globalPalette = null;
        if ((packed & 0x80) != 0) {
            globalPalette = cursor.palette(1 << ((packed & 0x07) + 1));
        }

        int loopCount = -1;
        List<String> comments = new ArrayList<>();
        List<DecodedFrame> frames = new ArrayList<>();

        int[] canvas = new int[width * height];
        int backgroundRgb = globalPalette != null && backgroundIndex < globalPalette.length
                ? globalPalette[backgroundIndex] : 0;
        java.util.Arrays.fill(canvas, backgroundRgb);
        int[] beforePreviousFrame = null;
        int previousDisposal = 0;
        int[] previousRect = null;

        // Pending graphic control state, consumed by the next image.
        int delayCs = 0;
        int disposal = 0;
        int transparentIndex = -1;

        while (true) {
            int introducerOffset = cursor.pos();
            int introducer = cursor.u8OrEof();
            if (introducer < 0) {
                throw new GifFormatException("stream ended without trailer", introducerOffset);
            }
            if (introducer == 0x3B) {
                break;
            }
            if (introducer == 0x21) {
                int label = cursor.u8();
                switch (label) {
                    case 0xF9 -> {
                        int size = cursor.u8();
                        if (size != 4) {
                            throw new GifFormatException("graphic control block size " + size, introducerOffset);
                        }
                        int gcePacked = cursor.u8();
                        disposal = (gcePacked >> 2) & 0x07;
                        delayCs = cursor.u16();
                        int trans = cursor.u8();
                        transparentIndex = (gcePacked & 0x01) != 0 ? trans : -1;
                        cursor.expectTerminator(introducerOffset);
                    }
                    case 0xFF -> {
                        int size = cursor.u8();
                        String app = cursor.ascii(size);
                        byte[] sub = cursor.subBlocks();
                        if (app.equals("NETSCAPE2.0") && sub.length >= 3 && sub[0] == 1) {
                            loopCount = (sub[1] & 0xFF) | ((sub[2] & 0xFF) << 8);
                        }
                    }
                    case 0xFE -> comments.add(new String(cursor.subBlocks(),
                            java.nio.charset.StandardCharsets.ISO_8859_1));
                    case 0x01 -> {
                        cursor.skip(cursor.u8()); // plain text header
                        cursor.subBlocks();
                    }
                    default -> cursor.subBlocks(); // unknown extension: skip
                }
                continue;
            }
            if (introducer != 0x2C) {
                throw new GifFormatException(
                        "unknown block introducer 0x" + Integer.toHexString(introducer), introducerOffset);
            }

            // Apply the previous frame's disposal before drawing this one.
            if (previousRect != null) {
                if (previousDisposal == 2) {
                    fillRect(canvas, width, previousRect, backgroundRgb);
                } else if (previousDisposal == 3 && beforePreviousFrame != null) {
                    canvas = beforePreviousFrame.clone();
                }
            }
            if (disposal == 3) {
                beforePreviousFrame = canvas.clone();
            }

            int left = cursor.u16();
            int top = cursor.u16();
            int frameWidth = cursor.u16();
            int frameHeight = cursor.u16();
            int imagePacked = cursor.u8();
            boolean interlaced = (imagePacked & 0x40) != 0;
            int[] palette = globalPalette;
            if ((imagePacked & 0x80) != 0) {
                palette = cursor.palette(1 << ((imagePacked & 0x07) + 1));
            }
            if (palette == null) {
                throw new GifFormatException("image has no colour table", introducerOffset);
            }
            if (left + frameWidth > width || top + frameHeight > height) {
                throw new GifFormatException("frame rectangle " + frameWidth + "x" + frameHeight
                        + " at (" + left + "," + top + ") exceeds canvas " + width + "x" + height,
                        introducerOffset);
            }
            int minCodeSize = cursor.u8();
            byte[] compressed = cursor.subBlocks();
            int[] indices = LzwCodec.decode(compressed, minCodeSize, frameWidth * frameHeight);
            if (interlaced) {
                indices = GifEncoder.deinterlace(indices, frameWidth, frameHeight);
            }
            for (int y = 0; y < frameHeight; y++) {
                for (int x = 0; x < frameWidth; x++) {
                    int index = indices[y * frameWidth + x];
                    if (index == transparentIndex) {
                        continue;
                    }
                    if (index >= palette.length) {
                        throw new GifFormatException("palette index " + index
                                + " outside colour table of " + palette.length, introducerOffset);
                    }
                    canvas[(top + y) * width + (left + x)] = palette[index];
                }
            }
            frames.add(new DecodedFrame(new RasterImage(width, height, canvas),
                    delayCs, disposal, left, top, frameWidth, frameHeight,
                    interlaced, transparentIndex));
            previousDisposal = disposal;
            previousRect = new int[]{left, top, frameWidth, frameHeight};
            delayCs = 0;
            disposal = 0;
            transparentIndex = -1;
        }
        if (frames.isEmpty()) {
            throw new GifFormatException("GIF contains no image frames");
        }
        return new GifFile(version, width, height, loopCount, backgroundIndex,
                List.copyOf(frames), List.copyOf(comments));
    }

    private static void fillRect(int[] canvas, int canvasWidth, int[] rect, int rgb) {
        for (int y = rect[1]; y < rect[1] + rect[3]; y++) {
            for (int x = rect[0]; x < rect[0] + rect[2]; x++) {
                canvas[y * canvasWidth + x] = rgb;
            }
        }
    }

    private static final class Cursor {
        private final byte[] data;
        private int pos;

        Cursor(byte[] data) {
            this.data = data;
        }

        int pos() {
            return pos;
        }

        int u8OrEof() {
            return pos < data.length ? data[pos++] & 0xFF : -1;
        }

        int u8() throws GifFormatException {
            if (pos >= data.length) {
                throw new GifFormatException("unexpected end of stream", pos);
            }
            return data[pos++] & 0xFF;
        }

        int u16() throws GifFormatException {
            return u8() | (u8() << 8);
        }

        String ascii(int length) throws GifFormatException {
            if (pos + length > data.length) {
                throw new GifFormatException("unexpected end of stream", pos);
            }
            String text = new String(data, pos, length, java.nio.charset.StandardCharsets.US_ASCII);
            pos += length;
            return text;
        }

        void skip(int length) throws GifFormatException {
            if (pos + length > data.length) {
                throw new GifFormatException("unexpected end of stream", pos);
            }
            pos += length;
        }

        int[] palette(int entries) throws GifFormatException {
            int[] palette = new int[entries];
            for (int i = 0; i < entries; i++) {
                palette[i] = RasterImage.pack(u8(), u8(), u8());
            }
            return palette;
        }

        /** Reads length-prefixed sub-blocks up to the zero terminator. */
        byte[] subBlocks() throws GifFormatException {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            while (true) {
                int length = u8();
                if (length == 0) {
                    return out.toByteArray();
                }
                if (pos + length > data.length) {
                    throw new GifFormatException("sub-block overruns stream", pos);
                }
                out.write(data, pos, length);
                pos += length;
            }
        }

        void expectTerminator(int blockOffset) throws GifFormatException {
            if (u8() != 0) {
                throw new GifFormatException("block not terminated", blockOffset);
            }
        }
    }
}
