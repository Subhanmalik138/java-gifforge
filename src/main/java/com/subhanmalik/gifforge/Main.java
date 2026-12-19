package com.subhanmalik.gifforge;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * GifForge CLI.
 *
 * <pre>
 *   gifforge encode  in.ppm out.gif [--dither] [--interlace]
 *   gifforge animate --out anim.gif [--delay cs] [--loop n] [--dither]
 *                    [--transparent RRGGBB] frame1.ppm frame2.ppm ...
 *   gifforge decode  in.gif out.ppm [--frame n]
 *   gifforge info    in.gif [--json]
 *   gifforge check   in.gif          (exit 0 valid, 1 invalid)
 *   gifforge demo    [out.gif]       (bouncing-ball animation)
 * </pre>
 *
 * Exit codes: 0 success, 1 format/IO failure, 2 usage error.
 */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            usage(err);
            return 2;
        }
        try {
            return switch (args[0]) {
                case "encode" -> encode(args, out);
                case "animate" -> animate(args, out);
                case "decode" -> decode(args, out);
                case "info" -> info(args, out);
                case "check" -> check(args, out, err);
                case "demo" -> demo(args, out);
                case "--help", "-h", "help" -> {
                    usage(out);
                    yield 0;
                }
                default -> {
                    err.println("unknown command: " + args[0]);
                    usage(err);
                    yield 2;
                }
            };
        } catch (UsageException e) {
            err.println(e.getMessage());
            usage(err);
            return 2;
        } catch (GifFormatException | IOException e) {
            err.println("error: " + e.getMessage());
            return 1;
        }
    }

    private static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }

    private static void usage(PrintStream stream) {
        stream.println("GifForge — GIF89a encoder/decoder");
        stream.println("  encode  in.ppm out.gif [--dither] [--interlace]");
        stream.println("  animate --out anim.gif [--delay cs] [--loop n] [--dither]");
        stream.println("          [--transparent RRGGBB] frame1.ppm frame2.ppm ...");
        stream.println("  decode  in.gif out.ppm [--frame n]");
        stream.println("  info    in.gif [--json]");
        stream.println("  check   in.gif");
        stream.println("  demo    [out.gif]");
    }

    private static int encode(String[] args, PrintStream out) throws IOException {
        List<String> positional = new ArrayList<>();
        boolean dither = false;
        boolean interlace = false;
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--dither" -> dither = true;
                case "--interlace" -> interlace = true;
                default -> positional.add(args[i]);
            }
        }
        if (positional.size() != 2) {
            throw new UsageException("encode needs in.ppm and out.gif");
        }
        RasterImage image = Ppm.read(Files.readAllBytes(Path.of(positional.get(0))));
        Quantizer.Quantized quantized = Quantizer.quantize(image, dither);
        byte[] gif = GifEncoder.encodeStill(quantized, image.width(), image.height(), interlace);
        Files.write(Path.of(positional.get(1)), gif);
        out.printf("wrote %s: %dx%d, %d palette colours (%s), %d bytes%n",
                positional.get(1), image.width(), image.height(), quantized.palette().length,
                quantized.exact() ? "exact" : "median-cut" + (dither ? " + dither" : ""),
                gif.length);
        return 0;
    }

    private static int animate(String[] args, PrintStream out) throws IOException {
        String output = null;
        int delayCs = 10;
        int loop = 0;
        boolean dither = false;
        int transparentRgb = -1;
        List<String> frames = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--out" -> output = value(args, ++i, "--out");
                case "--delay" -> delayCs = parseInt(value(args, ++i, "--delay"), "--delay");
                case "--loop" -> loop = parseInt(value(args, ++i, "--loop"), "--loop");
                case "--dither" -> dither = true;
                case "--transparent" -> transparentRgb = parseHexColor(value(args, ++i, "--transparent"));
                default -> frames.add(args[i]);
            }
        }
        if (output == null || frames.isEmpty()) {
            throw new UsageException("animate needs --out anim.gif and at least one frame");
        }
        List<RasterImage> images = new ArrayList<>();
        for (String frame : frames) {
            images.add(Ppm.read(Files.readAllBytes(Path.of(frame))));
        }
        byte[] gif = GifEncoder.encodeAnimation(images, delayCs, loop, dither, transparentRgb);
        Files.write(Path.of(output), gif);
        out.printf("wrote %s: %d frames, %dx%d, delay %dcs, loop %s, %d bytes%n",
                output, images.size(), images.get(0).width(), images.get(0).height(),
                delayCs, loop == 0 ? "forever" : String.valueOf(loop), gif.length);
        return 0;
    }

    private static int decode(String[] args, PrintStream out)
            throws IOException, GifFormatException {
        List<String> positional = new ArrayList<>();
        int frame = 0;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--frame")) {
                frame = parseInt(value(args, ++i, "--frame"), "--frame");
            } else {
                positional.add(args[i]);
            }
        }
        if (positional.size() != 2) {
            throw new UsageException("decode needs in.gif and out.ppm");
        }
        GifDecoder.GifFile gif = GifDecoder.decode(Files.readAllBytes(Path.of(positional.get(0))));
        if (frame < 0 || frame >= gif.frames().size()) {
            throw new UsageException("frame " + frame + " out of range 0.."
                    + (gif.frames().size() - 1));
        }
        Files.write(Path.of(positional.get(1)), Ppm.write(gif.frames().get(frame).image()));
        out.printf("wrote %s: frame %d of %d, %dx%d%n",
                positional.get(1), frame, gif.frames().size(), gif.width(), gif.height());
        return 0;
    }

    private static int info(String[] args, PrintStream out)
            throws IOException, GifFormatException {
        List<String> positional = new ArrayList<>();
        boolean json = false;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--json")) {
                json = true;
            } else {
                positional.add(args[i]);
            }
        }
        if (positional.size() != 1) {
            throw new UsageException("info needs in.gif");
        }
        byte[] data = Files.readAllBytes(Path.of(positional.get(0)));
        GifDecoder.GifFile gif = GifDecoder.decode(data);
        int totalDelay = gif.frames().stream().mapToInt(GifDecoder.DecodedFrame::delayCs).sum();
        if (json) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"version\":\"").append(gif.version()).append('"');
            sb.append(",\"width\":").append(gif.width());
            sb.append(",\"height\":").append(gif.height());
            sb.append(",\"frames\":").append(gif.frames().size());
            sb.append(",\"loopCount\":").append(gif.loopCount());
            sb.append(",\"totalDelayCs\":").append(totalDelay);
            sb.append(",\"bytes\":").append(data.length);
            sb.append(",\"delaysCs\":[");
            for (int i = 0; i < gif.frames().size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(gif.frames().get(i).delayCs());
            }
            sb.append("]}");
            out.println(sb);
        } else {
            out.printf("%s %dx%d, %d frame(s), loop %s, total delay %dcs, %d bytes%n",
                    gif.version(), gif.width(), gif.height(), gif.frames().size(),
                    gif.loopCount() < 0 ? "none" : gif.loopCount() == 0
                            ? "forever" : String.valueOf(gif.loopCount()),
                    totalDelay, data.length);
            for (int i = 0; i < gif.frames().size(); i++) {
                GifDecoder.DecodedFrame f = gif.frames().get(i);
                out.printf("  frame %d: %dx%d at (%d,%d), delay %dcs, disposal %d%s%s%n",
                        i, f.width(), f.height(), f.left(), f.top(), f.delayCs(), f.disposal(),
                        f.interlaced() ? ", interlaced" : "",
                        f.transparentIndex() >= 0 ? ", transparent index " + f.transparentIndex() : "");
            }
        }
        return 0;
    }

    private static int check(String[] args, PrintStream out, PrintStream err) throws IOException {
        if (args.length != 2) {
            throw new UsageException("check needs in.gif");
        }
        try {
            GifDecoder.GifFile gif = GifDecoder.decode(Files.readAllBytes(Path.of(args[1])));
            out.printf("OK: %s %dx%d, %d frame(s)%n",
                    gif.version(), gif.width(), gif.height(), gif.frames().size());
            return 0;
        } catch (GifFormatException e) {
            err.println("INVALID: " + e.getMessage());
            return 1;
        }
    }

    private static int demo(String[] args, PrintStream out) throws IOException {
        String output = args.length > 1 ? args[1] : "demo.gif";
        List<RasterImage> frames = new ArrayList<>();
        int size = 96;
        int frameCount = 24;
        for (int f = 0; f < frameCount; f++) {
            int[] pixels = new int[size * size];
            double phase = f * 2 * Math.PI / frameCount;
            double cx = size / 2.0 + Math.cos(phase) * 28;
            double cy = size / 2.0 + Math.sin(phase * 2) * 22;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    int r = 16 + x * 40 / size;
                    int g = 20 + y * 50 / size;
                    int b = 60 + (x + y) * 60 / (2 * size);
                    double dist = Math.hypot(x - cx, y - cy);
                    if (dist < 13) {
                        double shade = 1.0 - dist / 13.0;
                        r = (int) (120 + 135 * shade);
                        g = (int) (40 + 90 * shade);
                        b = (int) (30 + 40 * shade);
                    }
                    pixels[y * size + x] = RasterImage.pack(r, g, b);
                }
            }
            frames.add(new RasterImage(size, size, pixels));
        }
        byte[] gif = GifEncoder.encodeAnimation(frames, 6, 0, true, -1);
        Files.write(Path.of(output), gif);
        out.printf("wrote %s: %d frames, %dx%d, loops forever, %d bytes%n",
                output, frameCount, size, size, gif.length);
        return 0;
    }

    private static String value(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new UsageException(flag + " needs a value");
        }
        return args[index];
    }

    private static int parseInt(String text, String flag) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new UsageException(flag + " needs an integer, got '" + text + "'");
        }
    }

    private static int parseHexColor(String text) {
        String hex = text.startsWith("#") ? text.substring(1) : text;
        try {
            if (hex.length() != 6) {
                throw new NumberFormatException();
            }
            return Integer.parseInt(hex, 16);
        } catch (NumberFormatException e) {
            throw new UsageException("--transparent needs RRGGBB, got '" + text + "'");
        }
    }
}
