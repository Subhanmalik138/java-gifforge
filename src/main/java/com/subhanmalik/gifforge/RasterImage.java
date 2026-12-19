package com.subhanmalik.gifforge;

import java.util.Arrays;
import java.util.Objects;

/**
 * An immutable true-colour raster: {@code width * height} pixels packed as
 * {@code 0xRRGGBB} ints in row-major order. This is the interchange type
 * between the PPM reader, the quantizer and the GIF codec, so none of those
 * stages need to know about each other's file formats.
 */
public final class RasterImage {
    private final int width;
    private final int height;
    private final int[] rgb;

    public RasterImage(int width, int height, int[] rgb) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("dimensions must be positive: " + width + "x" + height);
        }
        Objects.requireNonNull(rgb, "rgb");
        if (rgb.length != width * height) {
            throw new IllegalArgumentException(
                    "pixel count " + rgb.length + " does not match " + width + "x" + height);
        }
        this.width = width;
        this.height = height;
        this.rgb = new int[rgb.length];
        for (int i = 0; i < rgb.length; i++) {
            this.rgb[i] = rgb[i] & 0xFF_FFFF;
        }
    }

    public static RasterImage filled(int width, int height, int rgb) {
        int[] pixels = new int[width * height];
        Arrays.fill(pixels, rgb & 0xFF_FFFF);
        return new RasterImage(width, height, pixels);
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int pixel(int x, int y) {
        if (x < 0 || x >= width || y < 0 || y >= height) {
            throw new IndexOutOfBoundsException("(" + x + "," + y + ") outside " + width + "x" + height);
        }
        return rgb[y * width + x];
    }

    /** Defensive copy of the packed pixels, row-major. */
    public int[] pixels() {
        return rgb.clone();
    }

    public static int red(int rgb) {
        return (rgb >> 16) & 0xFF;
    }

    public static int green(int rgb) {
        return (rgb >> 8) & 0xFF;
    }

    public static int blue(int rgb) {
        return rgb & 0xFF;
    }

    public static int pack(int r, int g, int b) {
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RasterImage that
                && width == that.width && height == that.height && Arrays.equals(rgb, that.rgb);
    }

    @Override
    public int hashCode() {
        return Objects.hash(width, height, Arrays.hashCode(rgb));
    }
}
