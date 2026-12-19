package com.subhanmalik.gifforge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reduces a true-colour image to at most 256 palette colours.
 *
 * <p>Images that already fit are exact: the palette is their colour set,
 * ordered by frequency so index 0 is the dominant colour. Larger images go
 * through median-cut — repeatedly split the colour box with the widest
 * channel range at its population-weighted median — which spends palette
 * entries where the pixels actually are instead of on a uniform grid.
 * Mapping back is nearest-colour with an exact-colour cache, optionally
 * with Floyd–Steinberg error diffusion so gradients band less.
 */
public final class Quantizer {
    public static final int MAX_COLORS = 256;

    /** Palette (packed RGB) plus one palette index per pixel, row-major. */
    public record Quantized(int[] palette, int[] indices, boolean exact) {
    }

    private Quantizer() {
    }

    public static Quantized quantize(RasterImage image, boolean dither) {
        return quantize(image, dither, -1);
    }

    /**
     * @param reservedRgb a colour that must appear in the palette (used for
     *                    transparency), or -1 for none. When the palette is
     *                    already full the nearest existing entry stands in.
     */
    public static Quantized quantize(RasterImage image, boolean dither, int reservedRgb) {
        Map<Integer, Integer> histogram = new HashMap<>();
        for (int pixel : image.pixels()) {
            histogram.merge(pixel, 1, Integer::sum);
        }
        int budget = reservedRgb >= 0 && !histogram.containsKey(reservedRgb)
                ? MAX_COLORS - 1 : MAX_COLORS;
        boolean exact = histogram.size() <= budget;
        int[] palette = exact ? exactPalette(histogram) : medianCutPalette(histogram, budget);
        if (reservedRgb >= 0 && indexOf(palette, reservedRgb) < 0) {
            if (palette.length < MAX_COLORS) {
                int[] grown = new int[palette.length + 1];
                System.arraycopy(palette, 0, grown, 0, palette.length);
                grown[palette.length] = reservedRgb;
                palette = grown;
            }
            // Full palette: leave it; callers use nearestIndex for the slot.
        }
        int[] indices = dither && !exact
                ? mapWithDithering(image, palette)
                : mapNearest(image, palette);
        return new Quantized(palette, indices, exact);
    }

    public static int indexOf(int[] palette, int rgb) {
        for (int i = 0; i < palette.length; i++) {
            if (palette[i] == rgb) {
                return i;
            }
        }
        return -1;
    }

    /** Nearest palette entry by squared RGB distance; ties keep the lower index. */
    public static int nearestIndex(int[] palette, int rgb) {
        int best = 0;
        long bestDistance = Long.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            long d = distanceSquared(palette[i], rgb);
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return best;
    }

    static long distanceSquared(int a, int b) {
        long dr = RasterImage.red(a) - RasterImage.red(b);
        long dg = RasterImage.green(a) - RasterImage.green(b);
        long db = RasterImage.blue(a) - RasterImage.blue(b);
        return dr * dr + dg * dg + db * db;
    }

    private static int[] exactPalette(Map<Integer, Integer> histogram) {
        return histogram.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<Integer, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparingInt(Map.Entry::getKey))
                .mapToInt(Map.Entry::getKey)
                .toArray();
    }

    private record ColorCount(int rgb, int count) {
    }

    private static final class Box {
        final List<ColorCount> colors;
        final long population;
        final int[] min = {255, 255, 255};
        final int[] max = {0, 0, 0};

        Box(List<ColorCount> colors) {
            this.colors = colors;
            long pop = 0;
            for (ColorCount c : colors) {
                pop += c.count();
                for (int channel = 0; channel < 3; channel++) {
                    int v = channelValue(c.rgb(), channel);
                    min[channel] = Math.min(min[channel], v);
                    max[channel] = Math.max(max[channel], v);
                }
            }
            this.population = pop;
        }

        int widestChannel() {
            int best = 0;
            for (int channel = 1; channel < 3; channel++) {
                if (max[channel] - min[channel] > max[best] - min[best]) {
                    best = channel;
                }
            }
            return best;
        }

        int widestRange() {
            int channel = widestChannel();
            return max[channel] - min[channel];
        }

        boolean splittable() {
            return colors.size() > 1 && widestRange() > 0;
        }

        int averageColor() {
            long r = 0;
            long g = 0;
            long b = 0;
            for (ColorCount c : colors) {
                r += (long) RasterImage.red(c.rgb()) * c.count();
                g += (long) RasterImage.green(c.rgb()) * c.count();
                b += (long) RasterImage.blue(c.rgb()) * c.count();
            }
            return RasterImage.pack(
                    (int) Math.round((double) r / population),
                    (int) Math.round((double) g / population),
                    (int) Math.round((double) b / population));
        }
    }

    private static int channelValue(int rgb, int channel) {
        return switch (channel) {
            case 0 -> RasterImage.red(rgb);
            case 1 -> RasterImage.green(rgb);
            default -> RasterImage.blue(rgb);
        };
    }

    private static int[] medianCutPalette(Map<Integer, Integer> histogram, int budget) {
        List<ColorCount> all = new ArrayList<>(histogram.size());
        histogram.forEach((rgb, count) -> all.add(new ColorCount(rgb, count)));
        List<Box> boxes = new ArrayList<>();
        boxes.add(new Box(all));
        while (boxes.size() < budget) {
            // Split the box whose widest range, weighted by population, is
            // largest: a wide but nearly-empty box matters less than a
            // moderately wide box holding half the image.
            Box target = null;
            long bestScore = -1;
            for (Box box : boxes) {
                if (!box.splittable()) {
                    continue;
                }
                long score = (long) box.widestRange() * box.population;
                if (score > bestScore) {
                    bestScore = score;
                    target = box;
                }
            }
            if (target == null) {
                break;
            }
            boxes.remove(target);
            int channel = target.widestChannel();
            List<ColorCount> sorted = new ArrayList<>(target.colors);
            sorted.sort(Comparator
                    .comparingInt((ColorCount c) -> channelValue(c.rgb(), channel))
                    .thenComparingInt(ColorCount::rgb));
            long half = target.population / 2;
            long seen = 0;
            int split = sorted.size() - 1;
            for (int i = 0; i < sorted.size(); i++) {
                seen += sorted.get(i).count();
                if (seen >= half) {
                    split = Math.max(1, Math.min(i + 1, sorted.size() - 1));
                    break;
                }
            }
            boxes.add(new Box(sorted.subList(0, split)));
            boxes.add(new Box(sorted.subList(split, sorted.size())));
        }
        int[] palette = new int[boxes.size()];
        for (int i = 0; i < boxes.size(); i++) {
            palette[i] = boxes.get(i).averageColor();
        }
        return palette;
    }

    private static int[] mapNearest(RasterImage image, int[] palette) {
        int[] pixels = image.pixels();
        int[] indices = new int[pixels.length];
        Map<Integer, Integer> cache = new HashMap<>();
        for (int i = 0; i < pixels.length; i++) {
            indices[i] = cache.computeIfAbsent(pixels[i], rgb -> nearestIndex(palette, rgb));
        }
        return indices;
    }

    private static int[] mapWithDithering(RasterImage image, int[] palette) {
        int w = image.width();
        int h = image.height();
        int[] pixels = image.pixels();
        // Float working buffer so diffused error is not rounded away.
        float[] work = new float[pixels.length * 3];
        for (int i = 0; i < pixels.length; i++) {
            work[i * 3] = RasterImage.red(pixels[i]);
            work[i * 3 + 1] = RasterImage.green(pixels[i]);
            work[i * 3 + 2] = RasterImage.blue(pixels[i]);
        }
        int[] indices = new int[pixels.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                int clamped = RasterImage.pack(
                        clamp(Math.round(work[i * 3])),
                        clamp(Math.round(work[i * 3 + 1])),
                        clamp(Math.round(work[i * 3 + 2])));
                int index = nearestIndex(palette, clamped);
                indices[i] = index;
                float er = work[i * 3] - RasterImage.red(palette[index]);
                float eg = work[i * 3 + 1] - RasterImage.green(palette[index]);
                float eb = work[i * 3 + 2] - RasterImage.blue(palette[index]);
                diffuse(work, w, h, x + 1, y, er, eg, eb, 7f / 16f);
                diffuse(work, w, h, x - 1, y + 1, er, eg, eb, 3f / 16f);
                diffuse(work, w, h, x, y + 1, er, eg, eb, 5f / 16f);
                diffuse(work, w, h, x + 1, y + 1, er, eg, eb, 1f / 16f);
            }
        }
        return indices;
    }

    private static void diffuse(float[] work, int w, int h, int x, int y,
                                float er, float eg, float eb, float factor) {
        if (x < 0 || x >= w || y < 0 || y >= h) {
            return;
        }
        int i = (y * w + x) * 3;
        work[i] += er * factor;
        work[i + 1] += eg * factor;
        work[i + 2] += eb * factor;
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
