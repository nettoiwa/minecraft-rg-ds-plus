/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.io.File;

/** JNI bridge to native ARM64 Cortex-A55 / Mali-G52 renderer (librgds_render.so). */
public final class RgdsNative {
    private static final String DEFAULT_NATIVE =
        "aarch64".equals(System.getProperty("os.arch")) ? "true" : "false";
    public static final boolean REQUESTED = Boolean.parseBoolean(
        System.getProperty("rgds.render.native", DEFAULT_NATIVE));

    private static final boolean LOADED;
    private static int tileState = 0; // 0=uninitialized, 1=ready, -1=unavailable
    private static int glState = 0;   // 0=uninitialized, 1=ready, -1=unavailable

    static {
        boolean ok = false;
        if (REQUESTED) {
            try {
                String portDir = System.getProperty("rgds.port", "");
                if (!portDir.isEmpty()) {
                    File so = new File(new File(portDir, "libs"), "librgds_render.so");
                    if (so.isFile()) {
                        System.load(so.getAbsolutePath());
                        ok = true;
                    }
                }
                if (!ok) {
                    System.loadLibrary("rgds_render");
                    ok = true;
                }
            } catch (Throwable t) {
                System.err.println("[RGDS Render] Native library unavailable, using Java VBO fallback: " + t);
                ok = false;
            }
        }
        LOADED = ok;
    }

    private RgdsNative() {
    }

    public static boolean isLoaded() {
        return LOADED;
    }

    public static boolean ensureTileInit() {
        if (!LOADED) return false;
        if (tileState == 1) return true;
        if (tileState == -1) return false;
        boolean ok = false;
        try {
            ok = nativeInitTileOps();
        } catch (Throwable t) {
            System.err.println("[RGDS Render] Native tile ops init failed: " + t);
        }
        tileState = ok ? 1 : -1;
        return ok;
    }

    public static boolean ensureGlInit() {
        if (!LOADED) return false;
        if (glState == 1) return true;
        if (glState == -1) return false;
        boolean ok = false;
        try {
            ok = nativeInit();
        } catch (Throwable t) {
            System.err.println("[RGDS Render] Native GL init failed, falling back to Java VBO: " + t);
        }
        glState = ok ? 1 : -1;
        return ok;
    }

    public static native boolean nativeInitTileOps();

    public static native boolean nativeInit();

    public static native void nativeInvalidateFboDepth(boolean isDefaultFbo);

    public static native int nativeFogCullNeon(
        float[] chunkX, float[] chunkZ, byte[] outVis, int count,
        float camX, float camZ, float fogLimitSq);

    public static native int nativeCullChunksNeon(
        float[] planes24, float[] chunkX, float[] chunkY, float[] chunkZ,
        byte[] outVis, int count,
        float camX, float camY, float camZ, float fogLimitSq);

    public static native void nativePopulateNoiseArray(
        double[] noise, int[] perm512,
        double xCoord, double yCoord, double zCoord,
        double xOffset, double yOffset, double zOffset,
        int xSize, int ySize, int zSize,
        double xScale, double yScale, double zScale, double noiseScale);

    public static native int nativePackAndUploadChunk(
        int chunkId, int pass,
        int chunkX, int chunkY, int chunkZ,
        int[] raw, int vertexCount,
        boolean hasTex, boolean hasLight, boolean hasColor,
        int[] cutoutSpans, int spanCount);

    public static native void nativeReleaseChunk(int chunkId);

    public static native void nativeReleaseAll();

    public static native int nativeRenderPass(
        int pass, int[] visibleChunkIds, int count,
        float[] mv16, float[] proj16,
        double camX, double camY, double camZ,
        int fogMode, float fogStart, float fogEnd, float fogDensity,
        float fogR, float fogG, float fogB);

    public static native void nativeGetStats(long[] out3);
}
