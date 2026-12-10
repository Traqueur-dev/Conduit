package fr.traqueur.conduit.compression;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GzipCompressorTest {

    @Test
    @DisplayName("Round trip")
    void roundTrip() throws Exception {
        GzipCompressor gzip = new GzipCompressor();
        byte[] data = "hello ".repeat(1000).getBytes(StandardCharsets.UTF_8);
        assertThat(gzip.decompress(gzip.compress(data))).isEqualTo(data);
    }

    @Test
    @DisplayName("A payload that expands past the limit is refused, not decompressed")
    void zipBombIsRefused() throws Exception {
        byte[] bomb = new GzipCompressor().compress(new byte[1024 * 1024]); // 1 MiB of zeros, ~1 KiB compressed
        assertThat(bomb.length).isLessThan(10_000);

        assertThatThrownBy(() -> new GzipCompressor(64 * 1024).decompress(bomb))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds");
    }
}
