package com.mailengine.mailengine.util;

import com.mailengine.mailengine.util.ImageTypes.ImageType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class ImageTypesTest {

    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D};

    @Test
    void supportedImagesAreRecognisedByTheirFirstBytes() {
        assertThat(ImageTypes.detect(PNG)).contains(ImageType.PNG);
        assertThat(ImageTypes.detect(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0})).contains(ImageType.JPEG);
        assertThat(ImageTypes.detect(ascii("GIF89a...."))).contains(ImageType.GIF);
        assertThat(ImageTypes.detect(ascii("GIF87a...."))).contains(ImageType.GIF);
        assertThat(ImageTypes.detect(ascii("RIFF\0\0\0\0WEBPVP8 "))).contains(ImageType.WEBP);
    }

    @Test
    void anythingElseIsRefused() {
        assertThat(ImageTypes.detect(ascii("<svg xmlns=\"http://www.w3.org/2000/svg\"><script>x</script></svg>"))).isEmpty();
        assertThat(ImageTypes.detect(ascii("<?xml version=\"1.0\"?><svg/>"))).isEmpty();
        assertThat(ImageTypes.detect(ascii("<!DOCTYPE html><html>"))).isEmpty();
        assertThat(ImageTypes.detect(ascii("RIFF\0\0\0\0WAVEfmt "))).as("a RIFF that isn't WebP").isEmpty();
        assertThat(ImageTypes.detect(new byte[0])).isEmpty();
        assertThat(ImageTypes.detect(new byte[]{(byte) 0x89, 'P'})).as("too short").isEmpty();
        assertThat(ImageTypes.detect(null)).isEmpty();
    }

    @Test
    void typesCarryWhatS3ServesThemAs() {
        assertThat(ImageType.PNG.contentType()).isEqualTo("image/png");
        assertThat(ImageType.JPEG.extension()).isEqualTo(".jpg");
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }
}
