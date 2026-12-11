package fr.traqueur.conduit.compression;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Gzip compression. Decompression stops at a size limit, so that a small hostile payload cannot
 * expand into gigabytes (a "zip bomb").
 *
 * @author Traqueur
 */
public class GzipCompressor implements Compressor {

    /** The default limit on a decompressed payload: 16 MiB. */
    public static final int DEFAULT_MAX_DECOMPRESSED_BYTES = 16 * 1024 * 1024;

    private final int maxDecompressedBytes;

    /**
     * A compressor with the {@linkplain #DEFAULT_MAX_DECOMPRESSED_BYTES default limit}.
     */
    public GzipCompressor() {
        this(DEFAULT_MAX_DECOMPRESSED_BYTES);
    }

    /**
     * Creates a compressor that refuses to decompress beyond a limit.
     *
     * @param maxDecompressedBytes the largest decompressed payload accepted
     * @throws IllegalArgumentException if the limit is not positive
     */
    public GzipCompressor(int maxDecompressedBytes) {
        if (maxDecompressedBytes <= 0) {
            throw new IllegalArgumentException("maxDecompressedBytes must be positive");
        }
        this.maxDecompressedBytes = maxDecompressedBytes;
    }

    @Override
    public byte[] compress(byte[] data) throws IOException {
        try (ByteArrayOutputStream byteStream = new ByteArrayOutputStream(data.length);
             GZIPOutputStream gzipStream = new GZIPOutputStream(byteStream)) {
            gzipStream.write(data);
            gzipStream.finish();
            return byteStream.toByteArray();
        }
    }

    /**
     * @throws IOException if the data is not gzip, or decompresses past the limit
     */
    @Override
    public byte[] decompress(byte[] data) throws IOException {
        try (GZIPInputStream gzipStream = new GZIPInputStream(new ByteArrayInputStream(data));
             ByteArrayOutputStream outStream = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int len;
            while ((len = gzipStream.read(buffer)) > 0) {
                total += len;
                if (total > maxDecompressedBytes) {
                    throw new IOException("Decompressed payload exceeds " + maxDecompressedBytes + " bytes");
                }
                outStream.write(buffer, 0, len);
            }
            return outStream.toByteArray();
        }
    }

    @Override
    public String type() {
        return "gzip";
    }
}
