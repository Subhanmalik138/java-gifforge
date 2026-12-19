# GifForge — GIF89a Encoder & Decoder CLI

A zero-dependency Java 17 implementation of the GIF89a format, written from
the spec: median-cut colour quantization with optional Floyd–Steinberg
dithering, GIF-variant LZW compression, interlacing, transparency, frame
delays, disposal modes and NETSCAPE2.0 looping — plus a strict decoder that
composites animation frames the way a viewer would.

PPM (Netpbm) is the interchange format for pixels, so the whole pipeline
works without an image library: PPM in, GIF out, and back.

## Why

GIF looks trivial until you write one. The palette is capped at 256 colours,
so encoding is really a quantization problem. The LZW variant grows its code
width as the dictionary fills, and the decoder's dictionary lags the
encoder's by one entry — get the width-growth timing wrong by a single entry
and your files decode in your own decoder but corrupt in real viewers.
Animation adds compositing rules (offsets, transparency, three disposal
modes) that most hand-rolled parsers quietly ignore. GifForge implements all
of it and verifies interop against Pillow in both directions during
development.

## Design decisions

- **Median-cut over uniform palettes.** Images with ≤256 colours encode
  exactly (palette ordered by frequency). Larger images split the colour box
  with the widest population-weighted channel range at its weighted median,
  spending palette entries where the pixels are. Dithering is opt-in error
  diffusion; it raises per-pixel error but preserves local average tone.
- **The encoder simulates the decoder.** Code width is chosen from a
  simulation of the decoder's dictionary size, not the encoder's, which is
  the only way the width transitions line up. When the 4096-entry dictionary
  fills, the encoder emits a clear code and resets instead of freezing, so
  compression recovers immediately on changing imagery.
- **Per-frame local colour tables for animation.** Frames rarely share an
  optimal 256 colours; forcing one global palette is where naive encoders
  lose most of their quality. Stills use a global table.
- **Strict decoding with offsets.** Bad block introducers, truncated
  sub-blocks, out-of-table palette indices and LZW errors fail with the byte
  offset. Unknown extensions are skipped, as the spec allows.

## Usage

```bash
./build.sh                     # compiles to out/gifforge.jar

# Still image (add --dither for gradients, --interlace for progressive rows)
java -jar out/gifforge.jar encode examples/gradient.ppm gradient.gif --dither

# Animation from PPM frames
java -jar out/gifforge.jar animate --out anim.gif --delay 10 --loop 0 \
    frame1.ppm frame2.ppm frame3.ppm
java -jar out/gifforge.jar animate --out overlay.gif --transparent FF00FF \
    frame1.ppm frame2.ppm

# Inspect, validate (CI-friendly exit codes), extract a composited frame
java -jar out/gifforge.jar info anim.gif
java -jar out/gifforge.jar info anim.gif --json
java -jar out/gifforge.jar check anim.gif        # exit 0 valid, 1 invalid
java -jar out/gifforge.jar decode anim.gif frame.ppm --frame 2

# Bouncing-ball demo animation
java -jar out/gifforge.jar demo demo.gif
```

Exit codes: `0` success, `1` format/IO failure, `2` usage error.

## Library use

The codec is usable without the CLI:

```java
Quantizer.Quantized q = Quantizer.quantize(image, /* dither */ true);
byte[] gif = GifEncoder.encodeStill(q, image.width(), image.height(), false);

GifDecoder.GifFile decoded = GifDecoder.decode(gif);
RasterImage firstFrame = decoded.frames().get(0).image();
```

Key types: `RasterImage` (packed `0xRRGGBB` pixels), `Quantizer`,
`LzwCodec`, `GifEncoder`, `GifDecoder`, `Ppm`.

## Tests

```bash
./build.sh test
```

34 JUnit tests: LZW round-trips including the KwKwK case, width growth and
dictionary-full resets on 120k incompressible indices; quantization
exactness, palette cap and error bounds; interlace, transparency and
disposal-mode compositing; decoder strictness (bad magic, truncation,
unknown blocks, comment extensions); PPM P3/P6, comments, maxval scaling and
16-bit samples; and the CLI end to end.

## Tech stack

Java 17, no runtime dependencies. JUnit 5 (console standalone) for tests,
fetched by `build.sh` if not already present.

## License

MIT
