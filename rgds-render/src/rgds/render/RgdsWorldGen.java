/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * Chunk generation, Anvil I/O, and singleplayer packet compression optimizations for RK3568:
 *  - Native ARM64 Perlin noise (NoiseGeneratorImproved.func_76308_a -> librgds_render.so)
 *  - Reusable Block[65536] and byte[65536] buffers in ChunkProviderGenerate (-400MB GC churn)
 *  - Fast zlib Deflater.BEST_SPEED (level 1) in RegionFile saves + 1ms ThreadedFileIOBase sleep
 *  - ChunkProviderServer unload cap (6 chunks/tick instead of 100 -> eliminates 3-6.7s unload stalls)
 *  - Lazy Deflater compression in S26PacketMapChunkBulk / S21PacketChunkData (0ms in singleplayer)
 */
public final class RgdsWorldGen {
    public static final boolean NATIVE_NOISE = Boolean.parseBoolean(
        System.getProperty("rgds.chunk.nativeNoise", "true"));
    public static final boolean REUSE_GEN_BUFFERS = Boolean.parseBoolean(
        System.getProperty("rgds.chunk.reuseGenBuffers", "true"));
    public static final boolean FAST_IO = Boolean.parseBoolean(
        System.getProperty("rgds.chunk.fastIo", "true"));
    public static final boolean LAZY_PACKET_COMPRESS = Boolean.parseBoolean(
        System.getProperty("rgds.chunk.lazyPacketCompress", "false"));
    public static final int UNLOAD_PER_TICK = Math.max(1, Integer.getInteger("rgds.chunk.unloadPerTick", 6));
    public static final long IO_SLEEP_MS = Math.max(0L, Long.getLong("rgds.chunk.ioSleepMs", 1L));

    private static Class<?> blockClass;
    private static final ThreadLocal<Object[]> BLOCK_BUF = new ThreadLocal<Object[]>();
    private static final ThreadLocal<byte[]> META_BUF = new ThreadLocal<byte[]>();

    // Lazy compression reflection handles (invoked ONLY on real network/LAN sends, never in singleplayer!)
    private static boolean pktReady = false;
    private static Field fS21Compressed, fS21Raw, fS21Size;
    private static Field fS26Compressed, fS26RawArr, fS26Size;

    private RgdsWorldGen() {
    }

    public static Object[] borrowBlockBuffer() {
        Object[] buf = BLOCK_BUF.get();
        if (buf == null) {
            try {
                if (blockClass == null) {
                    blockClass = Class.forName("net.minecraft.block.Block");
                }
                buf = (Object[]) Array.newInstance(blockClass, 65536);
                BLOCK_BUF.set(buf);
            } catch (ClassNotFoundException e) {
                throw new RuntimeException(e);
            }
        } else {
            Arrays.fill(buf, null);
        }
        return buf;
    }

    public static byte[] borrowMetaBuffer() {
        byte[] buf = META_BUF.get();
        if (buf == null) {
            buf = new byte[65536];
            META_BUF.set(buf);
        } else {
            Arrays.fill(buf, (byte) 0);
        }
        return buf;
    }

    /**
     * Fast zlib level-1 Deflater stream for RegionFile.getChunkDataOutputStream (100% standard Anvil zlib).
     * Properly releases native z_stream via def.end() on close() to prevent off-heap memory leaks.
     */
    public static DataOutputStream createFastDeflateStream(OutputStream rawChunkBuf) {
        final Deflater def = new Deflater(Deflater.BEST_SPEED);
        DeflaterOutputStream dos = new DeflaterOutputStream(rawChunkBuf, def, 4096) {
            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    def.end();
                }
            }
        };
        return new DataOutputStream(dos);
    }

    /** Called by ASM in NoiseGeneratorImproved.func_76308_a when native noise is enabled. */
    public static boolean populateNoiseNative(
            double[] noise, int[] perm512,
            double xCoord, double yCoord, double zCoord,
            double xOffset, double yOffset, double zOffset,
            int xSize, int ySize, int zSize,
            double xScale, double yScale, double zScale, double noiseScale) {
        if (!NATIVE_NOISE || !RgdsNative.isLoaded() || perm512 == null || perm512.length < 512) {
            return false;
        }
        RgdsNative.nativePopulateNoiseArray(
            noise, perm512, xCoord, yCoord, zCoord,
            xOffset, yOffset, zOffset, xSize, ySize, zSize,
            xScale, yScale, zScale, noiseScale);
        return true;
    }

    /** Ensures S21PacketChunkData.field_149281_e is compressed before network writePacketData (LAN/MP). */
    public static void ensureS21Compressed(Object packet) {
        if (!LAZY_PACKET_COMPRESS) return;
        ensurePktHandles();
        try {
            if (fS21Compressed.get(packet) != null) return;
            byte[] raw = (byte[]) fS21Raw.get(packet);
            if (raw == null) return;
            Deflater def = new Deflater(Deflater.BEST_SPEED);
            try {
                def.setInput(raw, 0, raw.length);
                def.finish();
                byte[] out = new byte[Math.max(128, raw.length + 64)];
                int len = def.deflate(out);
                fS21Compressed.set(packet, out);
                fS21Size.setInt(packet, len);
            } finally {
                def.end();
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    /** Ensures S26PacketMapChunkBulk.field_149263_e is compressed before network writePacketData (LAN/MP). */
    public static void ensureS26Compressed(Object packet) {
        if (!LAZY_PACKET_COMPRESS) return;
        ensurePktHandles();
        try {
            if (fS26Compressed.get(packet) != null) return;
            byte[][] chunks = (byte[][]) fS26RawArr.get(packet);
            if (chunks == null) return;
            int total = 0;
            for (int i = 0; i < chunks.length; i++) {
                if (chunks[i] != null) total += chunks[i].length;
            }
            byte[] combined = new byte[total];
            int pos = 0;
            for (int i = 0; i < chunks.length; i++) {
                if (chunks[i] != null) {
                    System.arraycopy(chunks[i], 0, combined, pos, chunks[i].length);
                    pos += chunks[i].length;
                }
            }
            Deflater def = new Deflater(Deflater.BEST_SPEED);
            try {
                def.setInput(combined, 0, total);
                def.finish();
                byte[] out = new byte[Math.max(256, total + 128)];
                int len = def.deflate(out);
                fS26Compressed.set(packet, out);
                fS26Size.setInt(packet, len);
            } finally {
                def.end();
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static void ensurePktHandles() {
        if (pktReady) return;
        try {
            Class<?> s21 = Class.forName("net.minecraft.network.play.server.S21PacketChunkData");
            fS21Compressed = ChunkVboManager.declField(s21, "field_149281_e");
            fS21Raw = ChunkVboManager.declField(s21, "field_149278_f");
            fS21Size = ChunkVboManager.declField(s21, "field_149285_h");

            Class<?> s26 = Class.forName("net.minecraft.network.play.server.S26PacketMapChunkBulk");
            fS26Compressed = ChunkVboManager.declField(s26, "field_149263_e");
            fS26RawArr = ChunkVboManager.declField(s26, "field_149260_f");
            fS26Size = ChunkVboManager.declField(s26, "field_149261_g");
            pktReady = true;
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }
}
