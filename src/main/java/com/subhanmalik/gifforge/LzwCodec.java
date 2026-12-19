package com.subhanmalik.gifforge;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * GIF-variant LZW: variable-width codes packed LSB-first, a clear code that
 * resets the dictionary, and an end-of-information code. Unlike textbook
 * LZW the code width grows as the dictionary fills (up to 12 bits / 4096
 * entries), and the encoder emits a fresh clear code instead of freezing
 * the dictionary when it fills.
 *
 * <p>The subtle part is width growth timing: the decoder's dictionary lags
 * the encoder's by one entry, because it can only add an entry after
 * reading the <em>next</em> code. The encoder therefore simulates the
 * decoder's dictionary size and emits every code at the width the decoder
 * will use to read it. Getting this wrong by one entry produces files that
 * decode fine in the encoder's own decoder but corrupt in real viewers, so
 * the test suite cross-checks the output structure and round-trips large
 * random inputs that force several dictionary resets.
 */
public final class LzwCodec {
    private static final int MAX_CODES = 4096;
    private static final int MAX_WIDTH = 12;

    private LzwCodec() {
    }

    /**
     * Compresses palette indices. {@code minCodeSize} is the GIF "LZW
     * minimum code size" (2..8): literal codes are {@code 0..(1<<minCodeSize)-1},
     * the clear code is {@code 1<<minCodeSize} and EOI follows it.
     * Returns the raw code stream bytes (not yet split into sub-blocks).
     */
    public static byte[] encode(int[] indices, int minCodeSize) {
        if (minCodeSize < 2 || minCodeSize > 8) {
            throw new IllegalArgumentException("minCodeSize must be 2..8: " + minCodeSize);
        }
        int literalLimit = 1 << minCodeSize;
        for (int index : indices) {
            if (index < 0 || index >= literalLimit) {
                throw new IllegalArgumentException(
                        "index " + index + " does not fit minCodeSize " + minCodeSize);
            }
        }
        BitWriter writer = new BitWriter();
        int clear = literalLimit;
        int eoi = clear + 1;

        // Decoder simulation: width the decoder will read the next code at,
        // and the next dictionary slot it will fill.
        int decoderNext = eoi + 1;
        int decoderWidth = minCodeSize + 1;
        boolean firstAfterClear = true;

        writer.write(clear, decoderWidth);

        Map<Long, Integer> dictionary = new HashMap<>();
        int nextCode = eoi + 1;

        if (indices.length == 0) {
            writer.write(eoi, decoderWidth);
            return writer.toByteArray();
        }

        int prefix = indices[0];
        for (int i = 1; i < indices.length; i++) {
            int k = indices[i];
            long key = ((long) prefix << 8) | k;
            Integer extended = dictionary.get(key);
            if (extended != null) {
                prefix = extended;
                continue;
            }
            // Emit the prefix, then teach the dictionary prefix+k.
            writer.write(prefix, decoderWidth);
            if (firstAfterClear) {
                firstAfterClear = false;
            } else {
                decoderNext++;
                if (decoderNext == (1 << decoderWidth) && decoderWidth < MAX_WIDTH) {
                    decoderWidth++;
                }
            }
            if (nextCode < MAX_CODES) {
                dictionary.put(key, nextCode++);
            } else {
                // Dictionary full: reset rather than freeze, so compression
                // recovers immediately on changing imagery.
                writer.write(clear, decoderWidth);
                dictionary.clear();
                nextCode = eoi + 1;
                decoderNext = eoi + 1;
                decoderWidth = minCodeSize + 1;
                firstAfterClear = true;
            }
            prefix = k;
        }
        writer.write(prefix, decoderWidth);
        if (!firstAfterClear) {
            decoderNext++;
            if (decoderNext == (1 << decoderWidth) && decoderWidth < MAX_WIDTH) {
                decoderWidth++;
            }
        }
        writer.write(eoi, decoderWidth);
        return writer.toByteArray();
    }

    /**
     * Decompresses a raw code stream back to exactly {@code expectedCount}
     * indices. Strict: a code beyond the dictionary, a missing EOI, or a
     * pixel count mismatch is a format error, not a silent truncation.
     */
    public static int[] decode(byte[] data, int minCodeSize, int expectedCount)
            throws GifFormatException {
        if (minCodeSize < 2 || minCodeSize > 8) {
            throw new GifFormatException("invalid LZW minimum code size " + minCodeSize);
        }
        int clear = 1 << minCodeSize;
        int eoi = clear + 1;
        BitReader reader = new BitReader(data);
        int[] out = new int[expectedCount];
        int outPos = 0;

        List<int[]> dictionary = freshDictionary(clear, eoi);
        int width = minCodeSize + 1;
        int[] previous = null;
        boolean sawEoi = false;

        while (true) {
            int code = reader.read(width);
            if (code < 0) {
                break;
            }
            if (code == clear) {
                dictionary = freshDictionary(clear, eoi);
                width = minCodeSize + 1;
                previous = null;
                continue;
            }
            if (code == eoi) {
                sawEoi = true;
                break;
            }
            int[] entry;
            if (previous == null) {
                if (code >= clear) {
                    throw new GifFormatException(
                            "first code after clear is not a literal: " + code);
                }
                entry = dictionary.get(code);
            } else if (code < dictionary.size()) {
                entry = dictionary.get(code);
            } else if (code == dictionary.size()) {
                // KwKwK: the code refers to the entry being defined now,
                // which is previous + first(previous).
                entry = append(previous, previous[0]);
            } else {
                throw new GifFormatException(
                        "LZW code " + code + " beyond dictionary size " + dictionary.size());
            }
            if (outPos + entry.length > expectedCount) {
                throw new GifFormatException(
                        "LZW stream produces more than " + expectedCount + " pixels");
            }
            System.arraycopy(entry, 0, out, outPos, entry.length);
            outPos += entry.length;
            if (previous != null && dictionary.size() < MAX_CODES) {
                dictionary.add(append(previous, entry[0]));
                if (dictionary.size() == (1 << width) && width < MAX_WIDTH) {
                    width++;
                }
            }
            previous = entry;
        }
        if (!sawEoi) {
            throw new GifFormatException("LZW stream ended without end-of-information code");
        }
        if (outPos != expectedCount) {
            throw new GifFormatException(
                    "LZW stream produced " + outPos + " pixels, expected " + expectedCount);
        }
        return out;
    }

    private static List<int[]> freshDictionary(int clear, int eoi) {
        List<int[]> dictionary = new ArrayList<>(MAX_CODES);
        for (int i = 0; i < clear; i++) {
            dictionary.add(new int[]{i});
        }
        dictionary.add(null); // clear code slot
        dictionary.add(null); // eoi slot
        return dictionary;
    }

    private static int[] append(int[] base, int value) {
        int[] result = new int[base.length + 1];
        System.arraycopy(base, 0, result, 0, base.length);
        result[base.length] = value;
        return result;
    }

    /** LSB-first bit packer, as GIF requires. */
    static final class BitWriter {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private int accumulator;
        private int bits;

        void write(int code, int width) {
            accumulator |= code << bits;
            bits += width;
            while (bits >= 8) {
                bytes.write(accumulator & 0xFF);
                accumulator >>>= 8;
                bits -= 8;
            }
        }

        byte[] toByteArray() {
            if (bits > 0) {
                bytes.write(accumulator & 0xFF);
                accumulator = 0;
                bits = 0;
            }
            return bytes.toByteArray();
        }
    }

    static final class BitReader {
        private final byte[] data;
        private int bytePos;
        private int accumulator;
        private int bits;

        BitReader(byte[] data) {
            this.data = data;
        }

        /** Next code, or -1 when the stream is exhausted. */
        int read(int width) {
            while (bits < width) {
                if (bytePos >= data.length) {
                    return -1;
                }
                accumulator |= (data[bytePos++] & 0xFF) << bits;
                bits += 8;
            }
            int code = accumulator & ((1 << width) - 1);
            accumulator >>>= width;
            bits -= width;
            return code;
        }
    }
}
