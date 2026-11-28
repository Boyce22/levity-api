package dev.levity.modules.file.domain;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ImageSignatureTest {
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==");

    @Test
    void recognisesTheFourProductFormats() {
        assertEquals(Optional.of("image/png"), ImageSignature.detect(PNG));
        assertEquals(Optional.of("image/jpeg"), ImageSignature.detect(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0}));
        assertEquals(Optional.of("image/gif"), ImageSignature.detect("GIF89a....".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Optional.of("image/webp"), ImageSignature.detect("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void refusesContentThatOnlyClaimsToBeAnImage() {
        assertEquals(Optional.empty(), ImageSignature.detect("<html><script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)));
        assertEquals(Optional.empty(), ImageSignature.detect("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8)));
        assertEquals(Optional.empty(), ImageSignature.detect("RIFF\0\0\0\0WAVEfmt ".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Optional.empty(), ImageSignature.detect(new byte[] {(byte) 0x89, 'P'}));
        assertEquals(Optional.empty(), ImageSignature.detect(new byte[0]));
        assertEquals(Optional.empty(), ImageSignature.detect(null));
    }
}
