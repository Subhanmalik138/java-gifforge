package com.subhanmalik.gifforge;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Writes GIF89a streams: header, logical screen descriptor, optional
 * NETSCAPE2.0 looping extension, and per frame a graphic control extension
 * (delay, disposal, transparency), image descriptor, colour table and
 * LZW-compressed index data in 255-byte sub-blocks.
 *
 * <p>Single images carry their palette as the global colour table.
 * Animations give each frame a local colour table instead, because frames
 * rarely share an optimal 256 colours and forcing one shared palette is
 * where naive encoders lose most of their quality.
 */
public final class GifEncoder {

    /**
     * One frame to write. {@code indices} are palette indices for this
     * frame's own rectangle ({@code width}x{@code height} at
     * {@code left},{@code top} on the canvas).
     *
     * @param delayCs         frame delay in hundredths of a second
     * @param disposal        0 unspecified, 1 keep, 2 restore to background,
     *                        3 restore to previous
     * @param transparentIndex palette index treated as transparent, or -1
     */
    public record Frame(int[] indices, int[] palette, int left, int top,
                        int width, int height, int delayCs, int disposal,
                        int transparentIndex, boolean interlace) {
        public Frame {
            if (width <= 0 || height <= 0 || indices.length != width * height) {
                throw new IllegalArgumentException("frame indices do not match " + width + "x" + height);
            }
            if (palette.length < 1 || palette.length > 256) {
                throw new IllegalArgumentException("palette must hold 1..256 colours: " + palette.length);
            }
            if (delayCs < 0 || delayCs > 0xFFFF) {
                throw new IllegalArgumentException("delay out of range: " + delayCs);
            }
            if (disposal < 0 || disposal > 3) {
                throw new IllegalArgumentException("disposal must be 0..3: " + disposal);
            }
            if (transparentIndex < -1 || transparentIndex >= palette.length) {
                throw new IllegalArgumentException("transparent index out of range: " + transparentIndex);
            }
        }
    }

    private GifEncoder() {
    }

    /** Encodes one still image (global colour table, no looping block). */
    public static byte[] encodeStill(Quantizer.Quantized quantized, int width, int height,
                                     boolean interlace) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeHeader(out, width, height, quantized.palette());
        writeFrame(out, new Frame(quantized.indices(), quantized.palette(), 0, 0,
                width, height, 0, 0, -1, interlace), true);
        out.write(0x3B);
        return out.toByteArray();
    }

    /**
     * Encodes an animation. {@code loopCount} 0 loops forever; omit the
     * looping extension entirely with -1 (plays once).
     */
    public static byte[] encodeAnimation(List<Frame> frames, int canvasWidth, int canvasHeight,
                                         int loopCount) {
        if (frames.isEmpty()) {
            throw new IllegalArgumentException("animation needs at least one frame");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeHeader(out, canvasWidth, canvasHeight, null);
        if (loopCount >= 0) {
            if (loopCount > 0xFFFF) {
                throw new IllegalArgumentException("loop count out of range: " + loopCount);
            }
            out.writeBytes(new byte[]{0x21, (byte) 0xFF, 0x0B});
            out.writeBytes("NETSCAPE2.0".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.write(0x03);
            out.write(0x01);
            writeShort(out, loopCount);
            out.write(0x00);
        }
        for (Frame frame : frames) {
            writeFrame(out, frame, false);
        }
        out.write(0x3B);
        return out.toByteArray();
    }

    /**
     * Quantizes each raster (per-frame palette, optional dithering) and
     * encodes an animation on a canvas the size of the first frame.
     * {@code transparentRgb} pixels become transparent when >= 0.
     */
    public static byte[] encodeAnimation(List<RasterImage> images, int delayCs, int loopCount,
                                         boolean dither, int transparentRgb) {
        if (images.isEmpty()) {
            throw new IllegalArgumentException("animation needs at least one frame");
        }
        int canvasWidth = images.get(0).width();
        int canvasHeight = images.get(0).height();
        List<Frame> frames = new java.util.ArrayList<>();
        for (RasterImage image : images) {
            if (image.width() != canvasWidth || image.height() != canvasHeight) {
                throw new IllegalArgumentException("all frames must match the canvas size "
                        + canvasWidth + "x" + canvasHeight);
            }
            Quantizer.Quantized quantized = Quantizer.quantize(image, dither, transparentRgb);
            int transparentIndex = transparentRgb >= 0
                    ? Math.max(0, Quantizer.indexOf(quantized.palette(), transparentRgb))
                    : -1;
            if (transparentRgb >= 0 && Quantizer.indexOf(quantized.palette(), transparentRgb) < 0) {
                transparentIndex = Quantizer.nearestIndex(quantized.palette(), transparentRgb);
            }
            // Full-canvas frames: disposal 1 (keep) so transparent pixels
            // of the next frame composite over this one, as overlay-style
            // animations expect. Callers wanting restore-to-background can
            // build Frame records directly.
            int disposal = 1;
            frames.add(new Frame(quantized.indices(), quantized.palette(), 0, 0,
                    canvasWidth, canvasHeight, delayCs, disposal, transparentIndex, false));
        }
        return encodeAnimation(frames, canvasWidth, canvasHeight, loopCount);
    }

    private static void writeHeader(ByteArrayOutputStream out, int width, int height, int[] globalPalette) {
        out.writeBytes("GIF89a".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        writeShort(out, width);
        writeShort(out, height);
        if (globalPalette != null) {
            int tableSize = tableSizeFor(globalPalette.length);
            // GCT present, 8-bit colour resolution, GCT size field.
            out.write(0x80 | 0x70 | (log2(tableSize) - 1));
            out.write(0); // background colour index
            out.write(0); // pixel aspect ratio
            writePalette(out, globalPalette, tableSize);
        } else {
            out.write(0x70);
            out.write(0);
            out.write(0);
        }
    }

    private static void writeFrame(ByteArrayOutputStream out, Frame frame, boolean useGlobalPalette) {
        // Graphic control extension.
        out.write(0x21);
        out.write(0xF9);
        out.write(0x04);
        int packed = (frame.disposal() << 2) | (frame.transparentIndex() >= 0 ? 1 : 0);
        out.write(packed);
        writeShort(out, frame.delayCs());
        out.write(Math.max(0, frame.transparentIndex()));
        out.write(0x00);

        // Image descriptor.
        out.write(0x2C);
        writeShort(out, frame.left());
        writeShort(out, frame.top());
        writeShort(out, frame.width());
        writeShort(out, frame.height());
        if (useGlobalPalette) {
            out.write(frame.interlace() ? 0x40 : 0x00);
        } else {
            int tableSize = tableSizeFor(frame.palette().length);
            out.write(0x80 | (frame.interlace() ? 0x40 : 0x00) | (log2(tableSize) - 1));
            writePalette(out, frame.palette(), tableSize);
        }

        int minCodeSize = Math.max(2, log2(tableSizeFor(frame.palette().length)));
        out.write(minCodeSize);
        int[] ordered = frame.interlace()
                ? interlaceOrder(frame.indices(), frame.width(), frame.height())
                : frame.indices();
        byte[] compressed = LzwCodec.encode(ordered, minCodeSize);
        int offset = 0;
        while (offset < compressed.length) {
            int chunk = Math.min(255, compressed.length - offset);
            out.write(chunk);
            out.write(compressed, offset, chunk);
            offset += chunk;
        }
        out.write(0x00); // block terminator
    }

    /** Rows in GIF interlace pass order: 0,8,16.. 4,12.. 2,6,10.. 1,3,5.. */
    static int[] interlaceOrder(int[] indices, int width, int height) {
        int[] ordered = new int[indices.length];
        int pos = 0;
        int[][] passes = {{0, 8}, {4, 8}, {2, 4}, {1, 2}};
        for (int[] pass : passes) {
            for (int y = pass[0]; y < height; y += pass[1]) {
                System.arraycopy(indices, y * width, ordered, pos, width);
                pos += width;
            }
        }
        return ordered;
    }

    /** Inverse of {@link #interlaceOrder}: stream rows back to image rows. */
    static int[] deinterlace(int[] streamed, int width, int height) {
        int[] indices = new int[streamed.length];
        int pos = 0;
        int[][] passes = {{0, 8}, {4, 8}, {2, 4}, {1, 2}};
        for (int[] pass : passes) {
            for (int y = pass[0]; y < height; y += pass[1]) {
                System.arraycopy(streamed, pos, indices, y * width, width);
                pos += width;
            }
        }
        return indices;
    }

    private static void writePalette(ByteArrayOutputStream out, int[] palette, int tableSize) {
        for (int i = 0; i < tableSize; i++) {
            int rgb = i < palette.length ? palette[i] : 0;
            out.write(RasterImage.red(rgb));
            out.write(RasterImage.green(rgb));
            out.write(RasterImage.blue(rgb));
        }
    }

    static int tableSizeFor(int paletteLength) {
        int size = 2;
        while (size < paletteLength) {
            size <<= 1;
        }
        return size;
    }

    private static int log2(int powerOfTwo) {
        return Integer.numberOfTrailingZeros(powerOfTwo);
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
    }
}
