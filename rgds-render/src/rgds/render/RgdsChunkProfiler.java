/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Thread-safe nanosecond profiler for the chunk I/O, worldgen, lighting, networking,
 * server tick, and geometry meshing pipeline. Active ONLY when RgdsBenchmark is running
 * (zero overhead in normal gameplay).
 */
public final class RgdsChunkProfiler {
    public static final int IO_READ       = 0;  // RegionFile.getChunkDataInputStream
    public static final int NBT_READ      = 1;  // CompressedStreamTools.read(DataInputStream) (inflate + NBT)
    public static final int NBT_CHUNK     = 2;  // AnvilChunkLoader.readChunkFromNBT
    public static final int IO_SAVE       = 3;  // AnvilChunkLoader.saveChunk / writeNextIO
    public static final int GEN_CHUNK     = 4;  // ChunkProviderGenerate.provideChunk
    public static final int GEN_NOISE     = 5;  // ChunkProviderGenerate.func_147424_a (noise+terrain)
    public static final int GEN_BIOME     = 6;  // ChunkProviderGenerate.replaceBlocksForBiome
    public static final int GEN_POP       = 7;  // ChunkProviderGenerate.populate
    public static final int LIGHT_SKY     = 8;  // Chunk.generateSkylightMap
    public static final int LIGHT_UPD     = 9;  // World.updateLightByType
    public static final int LIGHT_RELIGHT = 10; // Chunk.relightBlock + enqueueRelightChecks
    public static final int SRV_TICK      = 11; // MinecraftServer.tick
    public static final int SRV_LOAD      = 12; // ChunkProviderServer.loadChunk
    public static final int SRV_UNLOAD    = 13; // ChunkProviderServer.unloadQueuedChunks
    public static final int PKT_BULK      = 14; // S26PacketMapChunkBulk / S21PacketChunkData ctor (incl. Deflater)
    public static final int CLI_FILL      = 15; // Chunk.fillChunk (client chunk receive)
    public static final int MESH_TOTAL    = 16; // WorldRenderer.updateRenderer
    public static final int MESH_CACHE    = 17; // new ChunkCache inside updateRenderer
    public static final int MESH_TESS     = 18; // Tessellator.draw inside updateRenderer
    public static final int MESH_GLLIST   = 19; // GL11.glEndList inside updateRenderer
    public static final int NUM_PHASES    = 20;

    private static final String[] NAMES = {
        "ioRead", "nbtRead", "nbtChunk", "ioSave",
        "genChunk", "genNoise", "genBiome", "genPop",
        "lightSky", "lightUpd", "lightRelight",
        "srvTick", "srvLoad", "srvUnload", "pktBulk",
        "cliFill", "meshTotal", "meshCache", "meshTess", "meshGlList"
    };

    private static final AtomicLongArray TOTAL_NS = new AtomicLongArray(NUM_PHASES);
    private static final AtomicLongArray MAX_NS   = new AtomicLongArray(NUM_PHASES);
    private static final AtomicIntegerArray COUNT = new AtomicIntegerArray(NUM_PHASES);
    private static final AtomicIntegerArray GT50  = new AtomicIntegerArray(NUM_PHASES);

    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[NUM_PHASES];
        }
    };

    // Per-frame client-side counters for spike attribution
    private static volatile int frameCliFillCount = 0;
    private static volatile long frameCliFillNs = 0L;
    private static volatile int frameMeshCount = 0;
    private static volatile long frameMeshMaxNs = 0L;
    private static volatile long frameMeshTessNs = 0L;
    private static volatile long frameMeshGlListNs = 0L;
    private static volatile long frameSrvMaxNs = 0L;

    private static volatile boolean recording = false;

    private RgdsChunkProfiler() {
    }

    public static void setRecording(boolean active) {
        recording = active;
    }

    public static void reset() {
        for (int i = 0; i < NUM_PHASES; i++) {
            TOTAL_NS.set(i, 0L);
            MAX_NS.set(i, 0L);
            COUNT.set(i, 0);
            GT50.set(i, 0);
        }
        resetFrame();
    }

    public static void resetFrame() {
        frameCliFillCount = 0;
        frameCliFillNs = 0L;
        frameMeshCount = 0;
        frameMeshMaxNs = 0L;
        frameMeshTessNs = 0L;
        frameMeshGlListNs = 0L;
        frameSrvMaxNs = 0L;
    }

    public static long enter(int id) {
        if (!recording) return 0L;
        int[] d = DEPTH.get();
        d[id]++;
        return System.nanoTime();
    }

    public static void exit(int id, long startNs) {
        if (startNs == 0L) return;
        long dt = System.nanoTime() - startNs;
        int[] d = DEPTH.get();
        int prev = d[id];
        if (prev > 0) d[id] = prev - 1;
        // Avoid double-counting recursive calls (e.g. loadChunk inside populate) in totalNs
        if (prev <= 1) {
            TOTAL_NS.addAndGet(id, dt);
        }
        COUNT.incrementAndGet(id);
        if (dt >= 50_000_000L) {
            GT50.incrementAndGet(id);
        }
        long curMax;
        while (dt > (curMax = MAX_NS.get(id))) {
            if (MAX_NS.compareAndSet(id, curMax, dt)) break;
        }
        if (id == CLI_FILL) {
            frameCliFillCount++;
            frameCliFillNs += dt;
        } else if (id == MESH_TOTAL) {
            frameMeshCount++;
            if (dt > frameMeshMaxNs) frameMeshMaxNs = dt;
        } else if (id == MESH_TESS) {
            frameMeshTessNs += dt;
        } else if (id == MESH_GLLIST) {
            frameMeshGlListNs += dt;
        } else if (id == SRV_TICK) {
            if (dt > frameSrvMaxNs) frameSrvMaxNs = dt;
        }
    }

    public static int getFrameCliFillCount() { return frameCliFillCount; }
    public static double getFrameCliFillMs() { return frameCliFillNs / 1e6; }
    public static int getFrameMeshCount() { return frameMeshCount; }
    public static double getFrameMeshMaxMs() { return frameMeshMaxNs / 1e6; }
    public static double getFrameMeshTessMs() { return frameMeshTessNs / 1e6; }
    public static double getFrameMeshGlListMs() { return frameMeshGlListNs / 1e6; }
    public static double getFrameSrvMaxMs() { return frameSrvMaxNs / 1e6; }

    public static int getCount(int id) { return COUNT.get(id); }
    public static double getTotalMs(int id) { return TOTAL_NS.get(id) / 1e6; }
    public static double getMaxMs(int id) { return MAX_NS.get(id) / 1e6; }
    public static int getGt50(int id) { return GT50.get(id); }

    public static String formatSummary(double measureSec) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("cprof[");
        boolean first = true;
        for (int i = 0; i < NUM_PHASES; i++) {
            int c = COUNT.get(i);
            if (c == 0) continue;
            if (!first) sb.append(' ');
            first = false;
            double tot = TOTAL_NS.get(i) / 1e6;
            double avg = tot / c;
            double max = MAX_NS.get(i) / 1e6;
            int g50 = GT50.get(i);
            if (g50 > 0) {
                sb.append(String.format(Locale.US, "%s=%d(%.0fms,avg=%.2f,max=%.1f,>50=%d)",
                    NAMES[i], c, tot, avg, max, g50));
            } else {
                sb.append(String.format(Locale.US, "%s=%d(%.0fms,avg=%.2f,max=%.1f)",
                    NAMES[i], c, tot, avg, max));
            }
        }
        if (measureSec > 0.0) {
            double loadRate = COUNT.get(SRV_LOAD) / measureSec;
            double genRate = COUNT.get(GEN_CHUNK) / measureSec;
            double popRate = COUNT.get(GEN_POP) / measureSec;
            double meshRate = COUNT.get(MESH_TOTAL) / measureSec;
            double meshCpuMs = Math.max(0.0,
                (TOTAL_NS.get(MESH_TOTAL) - TOTAL_NS.get(MESH_CACHE)
                 - TOTAL_NS.get(MESH_TESS) - TOTAL_NS.get(MESH_GLLIST)) / 1e6);
            sb.append(String.format(Locale.US,
                " | rates: load=%.2f/s gen=%.2f/s pop=%.2f/s mesh=%.2f/s meshCpu=%.0fms",
                loadRate, genRate, popRate, meshRate, meshCpuMs));
        }
        sb.append(']');
        return sb.toString();
    }
}
