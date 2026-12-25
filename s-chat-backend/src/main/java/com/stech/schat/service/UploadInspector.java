package com.stech.schat.service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/** Checks that an upload's real bytes match the type the client claimed, and that images are not decompression bombs. */
final class UploadInspector {
    private static final int MAX_SIDE = 12_000;
    private static final long MAX_PIXELS = 40_000_000L;

    private UploadInspector() {}

    static void verify(String type, byte[] b) {
        if (b == null || !signatureMatches(type, b)) {
            throw new IllegalArgumentException("The file content doesn't match its type");
        }
        if (type.equals("image/jpeg") || type.equals("image/png") || type.equals("image/gif")) checkDimensions(b);
    }

    static boolean signatureMatches(String type, byte[] b) {
        return switch (type) {
            case "image/jpeg" -> starts(b, 0xFF, 0xD8, 0xFF);
            case "image/png" -> starts(b, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A);
            case "image/gif" -> ascii(b, 0, "GIF87a") || ascii(b, 0, "GIF89a");
            case "image/webp" -> ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP");
            case "application/pdf" -> ascii(b, 0, "%PDF-");
            case "application/zip", "application/x-zip-compressed",
                 "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                 "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                 "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> starts(b, 'P', 'K', 3, 4);
            case "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint" ->
                    starts(b, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1);
            case "video/mp4", "audio/mp4", "audio/x-m4a" -> ascii(b, 4, "ftyp");
            case "video/quicktime" -> ascii(b, 4, "ftyp") || ascii(b, 4, "moov") || ascii(b, 4, "mdat") || ascii(b, 4, "wide");
            case "video/webm", "audio/webm" -> starts(b, 0x1A, 0x45, 0xDF, 0xA3);
            case "audio/ogg" -> ascii(b, 0, "OggS");
            case "audio/mpeg" -> ascii(b, 0, "ID3") || (b.length > 1 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0);
            case "text/plain", "text/csv" -> noNul(b);
            default -> false;
        };
    }

    private static void checkDimensions(byte[] b) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
            Iterator<ImageReader> it = in == null ? null : ImageIO.getImageReaders(in);
            if (it == null || !it.hasNext()) throw new IllegalArgumentException("The uploaded image is invalid or corrupted");
            ImageReader reader = it.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0); // reads the header only, no pixel decode
                if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE || (long) w * h > MAX_PIXELS) {
                    throw new IllegalArgumentException("Image dimensions are too large");
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("The uploaded file could not be validated", e);
        }
    }

    private static boolean starts(byte[] b, int... sig) {
        if (b.length < sig.length) return false;
        for (int i = 0; i < sig.length; i++) if ((b[i] & 0xFF) != sig[i]) return false;
        return true;
    }

    private static boolean ascii(byte[] b, int off, String s) {
        byte[] t = s.getBytes(StandardCharsets.US_ASCII);
        if (b.length < off + t.length) return false;
        for (int i = 0; i < t.length; i++) if (b[off + i] != t[i]) return false;
        return true;
    }

    private static boolean noNul(byte[] b) {
        for (int i = 0; i < Math.min(b.length, 8192); i++) if (b[i] == 0) return false;
        return true;
    }
}
