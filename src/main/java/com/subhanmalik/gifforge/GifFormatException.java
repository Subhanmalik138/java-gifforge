package com.subhanmalik.gifforge;

/** A malformed GIF stream. The message carries the byte offset when known. */
public final class GifFormatException extends Exception {
    public GifFormatException(String message) {
        super(message);
    }

    public GifFormatException(String message, int offset) {
        super(message + " (at byte offset " + offset + ")");
    }
}
