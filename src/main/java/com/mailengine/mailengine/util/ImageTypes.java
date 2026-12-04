package com.mailengine.mailengine.util;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;

/**
 * Recognises the image formats template images may be uploaded in, from the file's own first bytes.
 *
 * <p>The name and content type the client sends are never trusted: uploads land in a public bucket, and a file
 * labelled "image/png" could be an HTML page. SVG is deliberately not accepted, because it can carry script.
 */
public final class ImageTypes {

    public enum ImageType {
        PNG("image/png", ".png"),
        JPEG("image/jpeg", ".jpg"),
        GIF("image/gif", ".gif"),
        WEBP("image/webp", ".webp");

        private final String contentType;
        private final String extension;

        ImageType(String contentType, String extension) {
            this.contentType = contentType;
            this.extension = extension;
        }

        public String contentType() {
            return contentType;
        }

        public String extension() {
            return extension;
        }
    }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] GIF87 = "GIF87a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GIF89 = "GIF89a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] RIFF = "RIFF".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] WEBP = "WEBP".getBytes(StandardCharsets.US_ASCII);

    private ImageTypes() {
    }

    /** @return the image type the bytes start with, or empty if they are not a supported image */
    public static Optional<ImageType> detect(byte[] data) {
        if (data == null) return Optional.empty();
        if (startsWith(data, 0, PNG)) return Optional.of(ImageType.PNG);
        if (startsWith(data, 0, JPEG)) return Optional.of(ImageType.JPEG);
        if (startsWith(data, 0, GIF87) || startsWith(data, 0, GIF89)) return Optional.of(ImageType.GIF);
        if (startsWith(data, 0, RIFF) && startsWith(data, 8, WEBP)) return Optional.of(ImageType.WEBP);
        return Optional.empty();
    }

    private static boolean startsWith(byte[] data, int offset, byte[] prefix) {
        return data.length >= offset + prefix.length
                && Arrays.equals(data, offset, offset + prefix.length, prefix, 0, prefix.length);
    }
}
