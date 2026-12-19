package com.subhanmalik.gifforge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GifForgeTest {

    // ---------- LZW ----------

    @Test
    void lzwRoundTripsSimplePattern() throws Exception {
        int[] indices = {0, 1, 2, 3, 0, 1, 2, 3, 0, 0, 1, 1, 2, 2, 3, 3};
        assertArrayEquals(indices, LzwCodec.decode(LzwCodec.encode(indices, 2), 2, indices.length));
    }

    @Test
    void lzwHandlesKwKwKRun() throws Exception {
        // A run of one symbol forces the decoder's KwKwK case repeatedly.
        int[] indices = new int[500];
        Arrays.fill(indices, 1);
        assertArrayEquals(indices, LzwCodec.decode(LzwCodec.encode(indices, 2), 2, indices.length));
    }

    @Test
    void lzwRoundTripsRandomDataAcrossWidthGrowth() throws Exception {
        Random random = new Random(42);
        int[] indices = new int[20_000];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = random.nextInt(256);
        }
        byte[] encoded = LzwCodec.encode(indices, 8);
        assertArrayEquals(indices, LzwCodec.decode(encoded, 8, indices.length));
    }

    @Test
    void lzwResetsDictionaryWhenFull() throws Exception {
        // Incompressible data fills all 4096 dictionary slots several times;
        // the encoder must emit clear codes and keep going.
        Random random = new Random(7);
        int[] indices = new int[120_000];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = random.nextInt(256);
        }
        assertArrayEquals(indices,
                LzwCodec.decode(LzwCodec.encode(indices, 8), 8, indices.length));
    }

    @Test
    void lzwCompressesRepetitiveData() {
        int[] indices = new int[10_000];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = (i / 10) % 4;
        }
        byte[] encoded = LzwCodec.encode(indices, 2);
        assertTrue(encoded.length < indices.length / 4,
                "expected real compression, got " + encoded.length + " bytes");
    }

    @Test
    void lzwRejectsIndexBeyondMinCodeSize() {
        assertThrows(IllegalArgumentException.class,
                () -> LzwCodec.encode(new int[]{0, 4}, 2));
    }

    @Test
    void lzwRejectsTruncatedStream() {
        byte[] encoded = LzwCodec.encode(new int[]{0, 1, 2, 3, 0, 1, 2, 3}, 2);
        byte[] truncated = Arrays.copyOf(encoded, encoded.length - 1);
        assertThrows(GifFormatException.class, () -> LzwCodec.decode(truncated, 2, 8));
    }

    @Test
    void lzwRejectsWrongPixelCount() {
        byte[] encoded = LzwCodec.encode(new int[]{0, 1, 2, 3}, 2);
        assertThrows(GifFormatException.class, () -> LzwCodec.decode(encoded, 2, 5));
        assertThrows(GifFormatException.class, () -> LzwCodec.decode(encoded, 2, 3));
    }

    @Test
    void lzwEmptyInput() throws Exception {
        assertArrayEquals(new int[0], LzwCodec.decode(LzwCodec.encode(new int[0], 2), 2, 0));
    }

    // ---------- Quantizer ----------

    @Test
    void quantizerIsExactUnder256Colors() {
        RasterImage image = gradient(16, 16, 4);
        Quantizer.Quantized quantized = Quantizer.quantize(image, false);
        assertTrue(quantized.exact());
        assertEquals(16, quantized.palette().length);
        for (int i = 0; i < image.pixels().length; i++) {
            assertEquals(image.pixels()[i], quantized.palette()[quantized.indices()[i]]);
        }
    }

    @Test
    void quantizerOrdersPaletteByFrequency() {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0xFF0000);
        pixels[0] = 0x00FF00;
        Quantizer.Quantized quantized = Quantizer.quantize(new RasterImage(10, 10, pixels), false);
        assertEquals(0xFF0000, quantized.palette()[0]);
    }

    @Test
    void medianCutCapsPaletteAndStaysClose() {
        RasterImage image = photoLike(128, 128);
        Quantizer.Quantized quantized = Quantizer.quantize(image, false);
        assertFalse(quantized.exact());
        assertTrue(quantized.palette().length <= 256);
        double meanError = meanChannelError(image, quantized);
        assertTrue(meanError < 12.0, "mean channel error too high: " + meanError);
    }

    @Test
    void ditheringPreservesLocalAverageTone() {
        // Per-pixel error rises with dithering, but 8x8 block averages —
        // what the eye actually sees at a distance — should track the
        // original at least as closely as plain nearest-colour mapping.
        RasterImage image = photoLike(128, 128);
        double plain = blockAverageError(image, Quantizer.quantize(image, false));
        double dithered = blockAverageError(image, Quantizer.quantize(image, true));
        assertTrue(dithered <= plain + 1.0,
                "dithered block error " + dithered + " vs plain " + plain);
    }

    private static double blockAverageError(RasterImage image, Quantizer.Quantized quantized) {
        int block = 8;
        double total = 0;
        int blocks = 0;
        for (int by = 0; by < image.height(); by += block) {
            for (int bx = 0; bx < image.width(); bx += block) {
                double[] original = new double[3];
                double[] mapped = new double[3];
                int count = 0;
                for (int y = by; y < Math.min(by + block, image.height()); y++) {
                    for (int x = bx; x < Math.min(bx + block, image.width()); x++) {
                        int i = y * image.width() + x;
                        int o = image.pixels()[i];
                        int m = quantized.palette()[quantized.indices()[i]];
                        original[0] += RasterImage.red(o);
                        original[1] += RasterImage.green(o);
                        original[2] += RasterImage.blue(o);
                        mapped[0] += RasterImage.red(m);
                        mapped[1] += RasterImage.green(m);
                        mapped[2] += RasterImage.blue(m);
                        count++;
                    }
                }
                for (int c = 0; c < 3; c++) {
                    total += Math.abs(original[c] / count - mapped[c] / count);
                }
                blocks++;
            }
        }
        return total / blocks / 3.0;
    }

    @Test
    void quantizerReservesTransparentColor() {
        RasterImage image = photoLike(64, 64);
        Quantizer.Quantized quantized = Quantizer.quantize(image, false, 0xFF00FF);
        assertTrue(Quantizer.indexOf(quantized.palette(), 0xFF00FF) >= 0);
        assertTrue(quantized.palette().length <= 256);
    }

    // ---------- Still encode/decode ----------

    @Test
    void stillRoundTripsPixelExact() throws Exception {
        RasterImage image = gradient(40, 30, 8);
        byte[] gif = GifEncoder.encodeStill(Quantizer.quantize(image, false), 40, 30, false);
        assertEquals("GIF89a", new String(gif, 0, 6, StandardCharsets.US_ASCII));
        assertEquals(0x3B, gif[gif.length - 1] & 0xFF);
        GifDecoder.GifFile decoded = GifDecoder.decode(gif);
        assertEquals(1, decoded.frames().size());
        assertEquals(-1, decoded.loopCount());
        assertEquals(image, decoded.frames().get(0).image());
    }

    @Test
    void interlacedStillRoundTrips() throws Exception {
        RasterImage image = gradient(37, 41, 16);
        byte[] gif = GifEncoder.encodeStill(Quantizer.quantize(image, false), 37, 41, true);
        GifDecoder.GifFile decoded = GifDecoder.decode(gif);
        assertTrue(decoded.frames().get(0).interlaced());
        assertEquals(image, decoded.frames().get(0).image());
    }

    @Test
    void quantizedStillDecodesCloseToOriginal() throws Exception {
        RasterImage image = photoLike(96, 96);
        Quantizer.Quantized quantized = Quantizer.quantize(image, true);
        byte[] gif = GifEncoder.encodeStill(quantized, 96, 96, false);
        RasterImage decoded = GifDecoder.decode(gif).frames().get(0).image();
        long totalError = 0;
        for (int i = 0; i < image.pixels().length; i++) {
            totalError += Math.abs(RasterImage.red(image.pixels()[i])
                    - RasterImage.red(decoded.pixels()[i]));
        }
        double meanRedError = (double) totalError / image.pixels().length;
        assertTrue(meanRedError < 16.0, "mean red error " + meanRedError);
    }

    @Test
    void singleColorImageRoundTrips() throws Exception {
        RasterImage image = RasterImage.filled(5, 5, 0x123456);
        byte[] gif = GifEncoder.encodeStill(Quantizer.quantize(image, false), 5, 5, false);
        assertEquals(image, GifDecoder.decode(gif).frames().get(0).image());
    }

    // ---------- Animation ----------

    @Test
    void animationPreservesDelaysAndLoop() throws Exception {
        List<RasterImage> frames = List.of(
                RasterImage.filled(8, 8, 0xFF0000),
                RasterImage.filled(8, 8, 0x00FF00),
                RasterImage.filled(8, 8, 0x0000FF));
        byte[] gif = GifEncoder.encodeAnimation(frames, 25, 3, false, -1);
        GifDecoder.GifFile decoded = GifDecoder.decode(gif);
        assertEquals(3, decoded.frames().size());
        assertEquals(3, decoded.loopCount());
        for (GifDecoder.DecodedFrame frame : decoded.frames()) {
            assertEquals(25, frame.delayCs());
        }
        assertEquals(0xFF0000, decoded.frames().get(0).image().pixel(0, 0));
        assertEquals(0x00FF00, decoded.frames().get(1).image().pixel(0, 0));
        assertEquals(0x0000FF, decoded.frames().get(2).image().pixel(0, 0));
    }

    @Test
    void transparentPixelsShowPreviousFrame() throws Exception {
        int[] first = new int[16];
        Arrays.fill(first, 0xFF0000);
        int[] second = new int[16];
        Arrays.fill(second, 0xFF00FF); // transparent colour
        second[0] = 0x0000FF;
        List<RasterImage> frames = List.of(
                new RasterImage(4, 4, first), new RasterImage(4, 4, second));
        byte[] gif = GifEncoder.encodeAnimation(frames, 10, 0, false, 0xFF00FF);
        GifDecoder.GifFile decoded = GifDecoder.decode(gif);
        assertEquals(0x0000FF, decoded.frames().get(1).image().pixel(0, 0));
        assertEquals(0xFF0000, decoded.frames().get(1).image().pixel(1, 0));
    }

    @Test
    void disposalTwoRestoresBackground() throws Exception {
        // Frame 1 red with disposal 2, frame 2 a single blue pixel via a
        // small offset rectangle: the rest must be background, not red.
        GifEncoder.Frame red = new GifEncoder.Frame(
                filledIndices(4, 4, 0), new int[]{0xFF0000, 0x0000FF},
                0, 0, 4, 4, 10, 2, -1, false);
        GifEncoder.Frame dot = new GifEncoder.Frame(
                new int[]{1}, new int[]{0xFF0000, 0x0000FF},
                1, 1, 1, 1, 10, 1, -1, false);
        byte[] gif = GifEncoder.encodeAnimation(List.of(red, dot), 4, 4, 0);
        GifDecoder.GifFile decoded = GifDecoder.decode(gif);
        assertEquals(0xFF0000, decoded.frames().get(0).image().pixel(0, 0));
        assertEquals(0x0000FF, decoded.frames().get(1).image().pixel(1, 1));
        assertEquals(0x000000, decoded.frames().get(1).image().pixel(0, 0));
    }

    @Test
    void disposalThreeRestoresPrevious() throws Exception {
        GifEncoder.Frame red = new GifEncoder.Frame(
                filledIndices(4, 4, 0), new int[]{0xFF0000, 0x00FF00, 0x0000FF},
                0, 0, 4, 4, 10, 1, -1, false);
        GifEncoder.Frame green = new GifEncoder.Frame(
                filledIndices(4, 4, 1), new int[]{0xFF0000, 0x00FF00, 0x0000FF},
                0, 0, 4, 4, 10, 3, -1, false);
        GifEncoder.Frame dot = new GifEncoder.Frame(
                new int[]{2}, new int[]{0xFF0000, 0x00FF00, 0x0000FF},
                0, 0, 1, 1, 10, 1, -1, false);
        byte[] gif = GifEncoder.encodeAnimation(List.of(red, green, dot), 4, 4, 0);
        GifDecoder.GifFile decoded = GifDecoder.decode(gif);
        assertEquals(0x00FF00, decoded.frames().get(1).image().pixel(2, 2));
        // Green frame disposed via restore-to-previous: red shows again.
        assertEquals(0x0000FF, decoded.frames().get(2).image().pixel(0, 0));
        assertEquals(0xFF0000, decoded.frames().get(2).image().pixel(2, 2));
    }

    @Test
    void animationRejectsMismatchedFrameSizes() {
        List<RasterImage> frames = List.of(
                RasterImage.filled(8, 8, 0), RasterImage.filled(4, 4, 0));
        assertThrows(IllegalArgumentException.class,
                () -> GifEncoder.encodeAnimation(frames, 10, 0, false, -1));
    }

    // ---------- Decoder strictness ----------

    @Test
    void decoderRejectsBadMagic() {
        assertThrows(GifFormatException.class,
                () -> GifDecoder.decode("NOTGIF......".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void decoderRejectsTruncatedStream() throws Exception {
        RasterImage image = gradient(20, 20, 4);
        byte[] gif = GifEncoder.encodeStill(Quantizer.quantize(image, false), 20, 20, false);
        byte[] truncated = Arrays.copyOf(gif, gif.length - 5);
        assertThrows(GifFormatException.class, () -> GifDecoder.decode(truncated));
    }

    @Test
    void decoderRejectsUnknownBlockIntroducer() throws Exception {
        RasterImage image = gradient(8, 8, 2);
        byte[] gif = GifEncoder.encodeStill(Quantizer.quantize(image, false), 8, 8, false);
        // Corrupt the trailer into an unknown introducer.
        gif[gif.length - 1] = 0x7F;
        assertThrows(GifFormatException.class, () -> GifDecoder.decode(gif));
    }

    @Test
    void decoderSkipsCommentExtension() throws Exception {
        RasterImage image = gradient(8, 8, 2);
        byte[] gif = GifEncoder.encodeStill(Quantizer.quantize(image, false), 8, 8, false);
        // Splice a comment extension in before the trailer.
        byte[] comment = {0x21, (byte) 0xFE, 0x05, 'h', 'e', 'l', 'l', 'o', 0x00};
        byte[] spliced = new byte[gif.length + comment.length];
        System.arraycopy(gif, 0, spliced, 0, gif.length - 1);
        System.arraycopy(comment, 0, spliced, gif.length - 1, comment.length);
        spliced[spliced.length - 1] = 0x3B;
        GifDecoder.GifFile decoded = GifDecoder.decode(spliced);
        assertEquals(List.of("hello"), decoded.comments());
        assertEquals(image, decoded.frames().get(0).image());
    }

    // ---------- PPM ----------

    @Test
    void ppmBinaryRoundTrip() throws Exception {
        RasterImage image = photoLike(31, 17);
        assertEquals(image, Ppm.read(Ppm.write(image)));
    }

    @Test
    void ppmAsciiWithCommentsAndMaxvalScaling() throws Exception {
        String ppm = "P3\n# a comment\n2 1\n15\n15 0 0   0 7 15\n";
        RasterImage image = Ppm.read(ppm.getBytes(StandardCharsets.US_ASCII));
        assertEquals(0xFF0000, image.pixel(0, 0));
        assertEquals(RasterImage.pack(0, 119, 255), image.pixel(1, 0));
    }

    @Test
    void ppmSixteenBitSamples() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("P6\n1 1\n65535\n".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0x80, 0x00, 0x00, 0x00});
        RasterImage image = Ppm.read(out.toByteArray());
        assertEquals(RasterImage.pack(255, 128, 0), image.pixel(0, 0));
    }

    @Test
    void ppmRejectsTruncatedRaster() {
        byte[] ppm = "P6\n4 4\n255\nabc".getBytes(StandardCharsets.US_ASCII);
        assertThrows(IOException.class, () -> Ppm.read(ppm));
    }

    // ---------- CLI ----------

    @Test
    void cliEncodeInfoCheckDecode(@TempDir Path dir) throws Exception {
        Path ppm = dir.resolve("in.ppm");
        Path gif = dir.resolve("out.gif");
        Path back = dir.resolve("back.ppm");
        RasterImage image = gradient(24, 18, 8);
        Files.write(ppm, Ppm.write(image));

        assertEquals(0, runCli("encode", ppm.toString(), gif.toString()).exit());
        CliResult info = runCli("info", gif.toString(), "--json");
        assertEquals(0, info.exit());
        assertTrue(info.stdout().contains("\"frames\":1"), info.stdout());
        assertTrue(info.stdout().contains("\"width\":24"), info.stdout());
        assertEquals(0, runCli("check", gif.toString()).exit());
        assertEquals(0, runCli("decode", gif.toString(), back.toString()).exit());
        assertEquals(image, Ppm.read(Files.readAllBytes(back)));
    }

    @Test
    void cliAnimateAndDemo(@TempDir Path dir) throws Exception {
        Path f1 = dir.resolve("f1.ppm");
        Path f2 = dir.resolve("f2.ppm");
        Path anim = dir.resolve("anim.gif");
        Files.write(f1, Ppm.write(RasterImage.filled(10, 10, 0xFF0000)));
        Files.write(f2, Ppm.write(RasterImage.filled(10, 10, 0x0000FF)));
        assertEquals(0, runCli("animate", "--out", anim.toString(),
                "--delay", "20", "--loop", "0", f1.toString(), f2.toString()).exit());
        GifDecoder.GifFile decoded = GifDecoder.decode(Files.readAllBytes(anim));
        assertEquals(2, decoded.frames().size());
        assertEquals(0, decoded.loopCount());

        Path demo = dir.resolve("demo.gif");
        assertEquals(0, runCli("demo", demo.toString()).exit());
        GifDecoder.GifFile demoGif = GifDecoder.decode(Files.readAllBytes(demo));
        assertEquals(24, demoGif.frames().size());
        assertEquals(96, demoGif.width());
    }

    @Test
    void cliCheckFailsOnGarbage(@TempDir Path dir) throws Exception {
        Path garbage = dir.resolve("garbage.gif");
        Files.write(garbage, "hello world, not a gif".getBytes(StandardCharsets.US_ASCII));
        assertEquals(1, runCli("check", garbage.toString()).exit());
        assertEquals(2, runCli("frobnicate").exit());
        assertEquals(2, runCli().exit());
    }

    // ---------- helpers ----------

    private record CliResult(int exit, String stdout) {
    }

    private static CliResult runCli(String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = Main.run(args,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new CliResult(exit, stdout.toString(StandardCharsets.UTF_8));
    }

    private static int[] filledIndices(int w, int h, int value) {
        int[] indices = new int[w * h];
        Arrays.fill(indices, value);
        return indices;
    }

    /** Image with at most levels^2 distinct colours. */
    private static RasterImage gradient(int w, int h, int levels) {
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = (x % levels) * 255 / (levels - 1);
                int g = (y % levels) * 255 / (levels - 1);
                pixels[y * w + x] = RasterImage.pack(r, g, 128);
            }
        }
        return new RasterImage(w, h, pixels);
    }

    /** Smooth multi-hue image with far more than 256 colours. */
    private static RasterImage photoLike(int w, int h) {
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = (int) (127 + 127 * Math.sin(x * 0.11));
                int g = (int) (127 + 127 * Math.cos(y * 0.09 + x * 0.02));
                int b = (x * 255 / w + y * 255 / h) / 2;
                pixels[y * w + x] = RasterImage.pack(r, g, b);
            }
        }
        return new RasterImage(w, h, pixels);
    }

    private static double meanChannelError(RasterImage image, Quantizer.Quantized quantized) {
        long total = 0;
        List<Integer> errors = new ArrayList<>();
        for (int i = 0; i < image.pixels().length; i++) {
            int mapped = quantized.palette()[quantized.indices()[i]];
            int original = image.pixels()[i];
            int e = Math.abs(RasterImage.red(original) - RasterImage.red(mapped))
                    + Math.abs(RasterImage.green(original) - RasterImage.green(mapped))
                    + Math.abs(RasterImage.blue(original) - RasterImage.blue(mapped));
            errors.add(e);
            total += e;
        }
        return (double) total / errors.size() / 3.0;
    }
}
