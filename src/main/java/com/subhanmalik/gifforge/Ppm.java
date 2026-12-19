package com.subhanmalik.gifforge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * PPM (Netpbm) reader/writer — the lossless interchange format for getting
 * pixels into and out of the GIF codec without an image library. Reads P6
 * (binary) and P3 (ASCII), honours {@code #} comments, and scales any
 * maxval up to 65535 down to 8-bit channels.
 */
public final class Ppm {
    private Ppm() {
    }

    public static RasterImage read(byte[] data) throws IOException {
        Tokenizer tokenizer = new Tokenizer(data);
        String magic = tokenizer.nextToken();
        boolean binary;
        if (magic.equals("P6")) {
            binary = true;
        } else if (magic.equals("P3")) {
            binary = false;
        } else {
            throw new IOException("not a PPM file (magic '" + magic + "')");
        }
        int width = tokenizer.nextInt("width");
        int height = tokenizer.nextInt("height");
        int maxval = tokenizer.nextInt("maxval");
        if (width <= 0 || height <= 0 || width > 100_000 || height > 100_000) {
            throw new IOException("invalid PPM dimensions " + width + "x" + height);
        }
        if (maxval <= 0 || maxval > 65535) {
            throw new IOException("invalid PPM maxval " + maxval);
        }
        int[] pixels = new int[width * height];
        if (binary) {
            tokenizer.skipSingleWhitespace();
            int bytesPerSample = maxval > 255 ? 2 : 1;
            int needed = pixels.length * 3 * bytesPerSample;
            if (tokenizer.remaining() < needed) {
                throw new IOException("truncated PPM raster: need " + needed
                        + " bytes, have " + tokenizer.remaining());
            }
            for (int i = 0; i < pixels.length; i++) {
                int r = scale(tokenizer.nextSample(bytesPerSample), maxval);
                int g = scale(tokenizer.nextSample(bytesPerSample), maxval);
                int b = scale(tokenizer.nextSample(bytesPerSample), maxval);
                pixels[i] = RasterImage.pack(r, g, b);
            }
        } else {
            for (int i = 0; i < pixels.length; i++) {
                int r = scale(tokenizer.nextInt("red sample"), maxval);
                int g = scale(tokenizer.nextInt("green sample"), maxval);
                int b = scale(tokenizer.nextInt("blue sample"), maxval);
                pixels[i] = RasterImage.pack(r, g, b);
            }
        }
        return new RasterImage(width, height, pixels);
    }

    public static byte[] write(RasterImage image) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(("P6\n" + image.width() + " " + image.height() + "\n255\n")
                .getBytes(StandardCharsets.US_ASCII));
        for (int pixel : image.pixels()) {
            out.write(RasterImage.red(pixel));
            out.write(RasterImage.green(pixel));
            out.write(RasterImage.blue(pixel));
        }
        return out.toByteArray();
    }

    private static int scale(int sample, int maxval) throws IOException {
        if (sample < 0 || sample > maxval) {
            throw new IOException("PPM sample " + sample + " exceeds maxval " + maxval);
        }
        return (int) Math.round(sample * 255.0 / maxval);
    }

    private static final class Tokenizer {
        private final byte[] data;
        private int pos;

        Tokenizer(byte[] data) {
            this.data = data;
        }

        int remaining() {
            return data.length - pos;
        }

        String nextToken() throws IOException {
            skipWhitespaceAndComments();
            int start = pos;
            while (pos < data.length && !isWhitespace(data[pos]) && data[pos] != '#') {
                pos++;
            }
            if (start == pos) {
                throw new IOException("unexpected end of PPM header");
            }
            return new String(data, start, pos - start, StandardCharsets.US_ASCII);
        }

        int nextInt(String what) throws IOException {
            String token = nextToken();
            try {
                return Integer.parseInt(token);
            } catch (NumberFormatException e) {
                throw new IOException("invalid PPM " + what + ": '" + token + "'");
            }
        }

        /** After the maxval token exactly one whitespace byte precedes the raster. */
        void skipSingleWhitespace() throws IOException {
            if (pos < data.length && isWhitespace(data[pos])) {
                pos++;
            } else {
                throw new IOException("missing whitespace before PPM raster");
            }
        }

        int nextSample(int bytes) {
            if (bytes == 1) {
                return data[pos++] & 0xFF;
            }
            int value = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return value;
        }

        private void skipWhitespaceAndComments() {
            while (pos < data.length) {
                if (isWhitespace(data[pos])) {
                    pos++;
                } else if (data[pos] == '#') {
                    while (pos < data.length && data[pos] != '\n') {
                        pos++;
                    }
                } else {
                    return;
                }
            }
        }

        private static boolean isWhitespace(byte b) {
            return b == ' ' || b == '\t' || b == '\n' || b == '\r';
        }
    }
}
