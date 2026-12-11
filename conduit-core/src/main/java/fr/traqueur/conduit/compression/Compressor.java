package fr.traqueur.conduit.compression;

import java.io.IOException;

/**
 * Abstraction for data compression strategies (Gzip, LZ4, None, etc.).
 *
 * <p>A failure may also be thrown as an unchecked exception: Conduit handles both the same
 * way (a failed send, or a refused packet on reception).</p>
 *
 * @author Traqueur
 */
public interface Compressor {
    
    /**
     * Compresses data.
     * 
     * @param data the raw data to compress
     * @return compressed data
     * @throws IOException if compression fails
     */
    byte[] compress(byte[] data) throws IOException;
    
    /**
     * Decompresses data.
     * 
     * @param data the compressed data
     * @return decompressed data
     * @throws IOException if decompression fails
     */
    byte[] decompress(byte[] data) throws IOException;
    
    /**
     * Gets the compressor type identifier.
     * 
     * @return compressor type (e.g., "gzip", "none")
     */
    String type();
}