package net.iotku.subdonic.subsonic;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CoverArtSniffTests {
    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    @Test
    void acceptsRasterFormats() {
        assertEquals("image/jpeg", SubsonicService.sniffImageType(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0)));
        assertEquals("image/png", SubsonicService.sniffImageType(bytes(0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)));
        assertEquals("image/gif", SubsonicService.sniffImageType("GIF89a".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("image/webp", SubsonicService.sniffImageType("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    void rejectsSvgHtmlAndGarbage() {
        assertNull(SubsonicService.sniffImageType("<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8)));
        assertNull(SubsonicService.sniffImageType("<html><script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)));
        assertNull(SubsonicService.sniffImageType(new byte[0]));
        assertNull(SubsonicService.sniffImageType(bytes(0xFF, 0xD8))); // truncated
    }
}
