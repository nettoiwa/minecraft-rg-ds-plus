/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;

/**
 * Replaces GL display lists in WorldRenderer with static GPU VBOs + shared EBO.
 * On Anbernic RG DS Plus (aarch64), dispatches to native ARM64 NEON + Mali-G52 renderer
 * (16B packed vertices, Early-Z opaque/cutout split, region slab VBO arenas, vertex-stage fog).
 */
public final class ChunkVboManager {
    public static final boolean VBO_ENABLED = Boolean.parseBoolean(System.getProperty("rgds.render.vbo", "false"));
    public static final boolean FOG_CULL = Boolean.parseBoolean(System.getProperty("rgds.render.fogCull", "true"));
    public static final boolean DIRECT_SWAP = Boolean.parseBoolean(System.getProperty("rgds.render.directSwap", "true"));

    private static final int STRIDE = 28; // Java fallback 28B vertex: x, y, z, u, v, rgba, lightmap
    private static final int INTS_PER_VERT = 7;
    private static final int MAX_QUADS_PER_DRAW = 16384;

    private static int sharedEbo = 0;
    private static boolean capturing = false;
    private static int[] stagingInts = new int[65536];
    private static int[] nativeRawInts = new int[65536];
    private static int capturedVerts = 0;
    private static boolean nativeHasTex, nativeHasLight, nativeHasColor;
    private static ByteBuffer directBytes = ByteBuffer.allocateDirect(512 * 1024).order(ByteOrder.nativeOrder());
    private static IntBuffer directInts = directBytes.asIntBuffer();

    // Native cutout tracking (even index = startVert, odd index = endVert)
    private static int[] cutoutSpans = new int[256];
    private static int cutoutSpanCount = 0;
    private static boolean inCutoutBlock = false;
    private static int cutoutBlockStart = 0;
    private static int nextChunkId = 1;

    // Reusable buffers for nativeRenderPass (zero per-frame allocations)
    private static int[] visChunkIds = new int[2048];
    private static final ByteBuffer matrixDirect = ByteBuffer.allocateDirect(16 * 4 * 3).order(ByteOrder.nativeOrder());
    private static final FloatBuffer mvBuf = ((ByteBuffer) matrixDirect.duplicate().position(0).limit(64)).asFloatBuffer();
    private static final FloatBuffer projBuf = ((ByteBuffer) matrixDirect.duplicate().position(64).limit(128)).asFloatBuffer();
    private static final FloatBuffer fogColBuf = ((ByteBuffer) matrixDirect.duplicate().position(128).limit(192)).asFloatBuffer();
    private static final float[] mvArr = new float[16];
    private static final float[] projArr = new float[16];
    private static final long[] nativeStats = new long[3];

    private static final Map<Integer, Integer> vboSizes = new HashMap<Integer, Integer>(1024);
    private static long totalVboBytes = 0L;

    // Telemetry per frame (used by RgdsBenchmark)
    private static int frameDrawCalls = 0;
    private static int frameChunksDrawn = 0;
    private static int lastFrameDrawCalls = 0;
    private static int lastFrameChunksDrawn = 0;
    private static int frameRebuilds = 0;
    private static int lastFrameRebuilds = 0;

    // Reusable buffers for NEON frustum & fog culling (zero per-frame allocations)
    private static IRgdsChunk[] cullChunks = new IRgdsChunk[4096];
    private static float[] cullX = new float[4096];
    private static float[] cullY = new float[4096];
    private static float[] cullZ = new float[4096];
    private static byte[] cullVis = new byte[4096];
    private static final float[] frustumPlanes24 = new float[24];

    // Direct-swap FBO bypass state (active only in-game when no GUI screen is open)
    private static boolean skipMcFbo = false;
    private static int mcDisplayW = 1024, mcDisplayH = 768;

    // Cached reflection handles (resolved once on first chunk draw / frame)
    private static boolean handlesReady = false;
    private static Object mcInstance;
    private static Field fRenderViewEntity, fEntityRenderer, fGameSettings, fRenderGlobal;
    private static Field fCurrentScreen, fWorld, fDisplayW, fDisplayH;
    private static Field fRenderDist, fAdvancedOpengl;
    private static Field fLastX, fLastY, fLastZ, fPosX, fPosY, fPosZ;
    private static Field fSortedRenderers, fWorldRenderers, fOcclusionEnabled;
    private static Field fRendLoaded, fRendClipped, fRendOccluded, fRendRendered, fRendSkipped;
    private static Class<?> cFrustrum;
    private static Field fFrustrumHelper, fFrustrumX, fFrustrumY, fFrustrumZ, fClipPlanes;
    private static Method mEnableLightmap, mDisableLightmap;
    private static Method mFbBind, mFbUnbind, mFbRender, mBindFboHelper;

    private ChunkVboManager() {
    }

    public static void beginFrame() {
        lastFrameDrawCalls = frameDrawCalls;
        lastFrameChunksDrawn = frameChunksDrawn;
        lastFrameRebuilds = frameRebuilds;
        frameDrawCalls = 0;
        frameChunksDrawn = 0;
        frameRebuilds = 0;
    }

    public static int getLastFrameDrawCalls() {
        return lastFrameDrawCalls;
    }

    public static int getLastFrameChunksDrawn() {
        return lastFrameChunksDrawn;
    }

    public static int getLastFrameRebuilds() {
        return lastFrameRebuilds;
    }

    public static void recordRebuild() {
        frameRebuilds++;
    }

    public static int getLiveVboCount() {
        if (!VBO_ENABLED) return 0;
        if (RgdsNative.isLoaded()) {
            RgdsNative.nativeGetStats(nativeStats);
            return (int) nativeStats[0];
        }
        return vboSizes.size();
    }

    public static long getTotalVboBytes() {
        if (!VBO_ENABLED) return 0L;
        if (RgdsNative.isLoaded()) {
            RgdsNative.nativeGetStats(nativeStats);
            return nativeStats[1];
        }
        return totalVboBytes;
    }

    public static void beginFrameMc(Object mc) {
        if (!DIRECT_SWAP) {
            skipMcFbo = false;
            return;
        }
        ensureHandles();
        try {
            skipMcFbo = fCurrentScreen.get(mc) == null && fWorld.get(mc) != null;
            if (skipMcFbo) {
                mcDisplayW = fDisplayW.getInt(mc);
                mcDisplayH = fDisplayH.getInt(mc);
            }
        } catch (Throwable t) {
            skipMcFbo = false;
        }
    }

    public static void bindMcFbo(Object fb, boolean setViewport) {
        ensureHandles();
        if (skipMcFbo) {
            if (setViewport) {
                try {
                    mBindFboHelper.invoke(null, 36160 /* GL_FRAMEBUFFER */, 0);
                } catch (Throwable ignored) {
                }
                GL11.glViewport(0, 0, mcDisplayW, mcDisplayH);
            }
            return;
        }
        try {
            mFbBind.invoke(fb, Boolean.valueOf(setViewport));
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static void unbindMcFbo(Object fb) {
        ensureHandles();
        if (skipMcFbo) {
            return;
        }
        if (RgdsNative.ensureTileInit()) {
            RgdsNative.nativeInvalidateFboDepth(false);
        }
        try {
            mFbUnbind.invoke(fb);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static void renderMcFbo(Object fb, int w, int h) {
        if (skipMcFbo) {
            return;
        }
        ensureHandles();
        try {
            mFbRender.invoke(fb, Integer.valueOf(w), Integer.valueOf(h));
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static void beforeSwap() {
        if (skipMcFbo && RgdsNative.ensureTileInit()) {
            RgdsNative.nativeInvalidateFboDepth(true);
        }
    }

    private static void ensureCullCap(int n) {
        if (cullChunks.length >= n) return;
        int cap = Math.max(n, cullChunks.length * 2);
        cullChunks = new IRgdsChunk[cap];
        cullX = new float[cap];
        cullY = new float[cap];
        cullZ = new float[cap];
        cullVis = new byte[cap];
    }

    /**
     * Post-frustum horizontal fog-sphere culling (used after FastCraft's visibility BFS).
     * Eliminates corner chunk Display List calls completely hidden beyond GL_FOG_END.
     */
    public static void cullByFogPost() {
        if (!FOG_CULL) return;
        ensureHandles();
        try {
            Object rg = fRenderGlobal.get(mcInstance);
            Object view = fRenderViewEntity.get(mcInstance);
            if (rg == null || view == null) return;
            Object[] all = (Object[]) fWorldRenderers.get(rg);
            if (all == null || all.length == 0) return;

            int renderDistChunks = fRenderDist.getInt(fGameSettings.get(mcInstance));
            float fogLimit = renderDistChunks * 16.0F + 12.0F;
            float fogLimitSq = fogLimit * fogLimit;
            float camX = (float) fPosX.getDouble(view);
            float camZ = (float) fPosZ.getDouble(view);

            ensureCullCap(all.length);
            int count = 0;
            for (int i = 0; i < all.length; i++) {
                IRgdsChunk wr = (IRgdsChunk) all[i];
                if (wr != null && wr.rgdsInFrustum()) {
                    cullChunks[count] = wr;
                    cullX[count] = (float) wr.rgdsPosXPlus();
                    cullZ[count] = (float) wr.rgdsPosZPlus();
                    count++;
                }
            }
            if (count == 0) return;

            if (RgdsNative.isLoaded()) {
                RgdsNative.nativeFogCullNeon(cullX, cullZ, cullVis, count, camX, camZ, fogLimitSq);
                for (int i = 0; i < count; i++) {
                    if (cullVis[i] == 0) {
                        cullChunks[i].rgdsSetInFrustum(false);
                    }
                    cullChunks[i] = null;
                }
            } else {
                for (int i = 0; i < count; i++) {
                    float dx = cullX[i] - camX;
                    float dz = cullZ[i] - camZ;
                    if (dx * dx + dz * dz > fogLimitSq) {
                        cullChunks[i].rgdsSetInFrustum(false);
                    }
                    cullChunks[i] = null;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Full ARM64 NEON 6-plane p-vertex frustum + horizontal fog-sphere culling replacing
     * vanilla RenderGlobal.clipRenderersByFrustum when FastCraft is absent.
     */
    public static boolean clipRenderersNeon(Object rg, Object camera) {
        if (!FOG_CULL || rg == null || camera == null) return false;
        ensureHandles();
        if (!cFrustrum.isInstance(camera)) return false;
        try {
            Object[] all = (Object[]) fWorldRenderers.get(rg);
            if (all == null || all.length == 0) return true;
            Object helper = fFrustrumHelper.get(camera);
            if (helper == null) return false;
            float[][] planes = (float[][]) fClipPlanes.get(helper);
            if (planes == null || planes.length < 6) return false;
            for (int p = 0; p < 6; p++) {
                float[] pl = planes[p];
                frustumPlanes24[p * 4]     = pl[0];
                frustumPlanes24[p * 4 + 1] = pl[1];
                frustumPlanes24[p * 4 + 2] = pl[2];
                frustumPlanes24[p * 4 + 3] = pl[3];
            }
            float camX = (float) fFrustrumX.getDouble(camera);
            float camY = (float) fFrustrumY.getDouble(camera);
            float camZ = (float) fFrustrumZ.getDouble(camera);
            int renderDistChunks = fRenderDist.getInt(fGameSettings.get(mcInstance));
            float fogLimit = renderDistChunks * 16.0F + 12.0F;
            float fogLimitSq = fogLimit * fogLimit;

            ensureCullCap(all.length);
            int count = 0;
            for (int i = 0; i < all.length; i++) {
                IRgdsChunk wr = (IRgdsChunk) all[i];
                if (wr == null) continue;
                if (wr.rgdsSkipPass(0) && wr.rgdsSkipPass(1)) {
                    wr.rgdsSetInFrustum(false);
                    continue;
                }
                cullChunks[count] = wr;
                cullX[count] = (float) wr.rgdsPosX();
                cullY[count] = (float) wr.rgdsPosY();
                cullZ[count] = (float) wr.rgdsPosZ();
                count++;
            }
            if (count == 0) return true;

            if (RgdsNative.isLoaded()) {
                RgdsNative.nativeCullChunksNeon(
                    frustumPlanes24, cullX, cullY, cullZ, cullVis, count,
                    camX, camY, camZ, fogLimitSq);
                for (int i = 0; i < count; i++) {
                    cullChunks[i].rgdsSetInFrustum(cullVis[i] != 0);
                    cullChunks[i] = null;
                }
            } else {
                for (int i = 0; i < count; i++) {
                    float x0 = cullX[i] - camX;
                    float y0 = cullY[i] - camY;
                    float z0 = cullZ[i] - camZ;
                    float dx = x0 + 8.0F;
                    float dz = z0 + 8.0F;
                    boolean vis = (dx * dx + dz * dz <= fogLimitSq);
                    if (vis) {
                        float minX = x0 - 1.0F, maxX = x0 + 17.0F;
                        float minY = y0 - 1.0F, maxY = y0 + 17.0F;
                        float minZ = z0 - 1.0F, maxZ = z0 + 17.0F;
                        for (int p = 0; p < 6; p++) {
                            int b = p * 4;
                            float a = frustumPlanes24[b];
                            float bv = frustumPlanes24[b + 1];
                            float c = frustumPlanes24[b + 2];
                            float d = frustumPlanes24[b + 3];
                            float px = a >= 0.0F ? maxX : minX;
                            float py = bv >= 0.0F ? maxY : minY;
                            float pz = c >= 0.0F ? maxZ : minZ;
                            if (a * px + bv * py + c * pz + d <= 0.0F) {
                                vis = false;
                                break;
                            }
                        }
                    }
                    cullChunks[i].rgdsSetInFrustum(vis);
                    cullChunks[i] = null;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isCapturing() {
        return capturing || RgdsMeshBuilder.isCapturing();
    }

    public static void beginPass() {
        capturing = true;
        capturedVerts = 0;
        cutoutSpanCount = 0;
        inCutoutBlock = false;
        cutoutBlockStart = 0;
        nativeHasTex = false;
        nativeHasLight = false;
        nativeHasColor = false;
    }

    public static void onBlockOpaque(boolean isOpaque) {
        if (!capturing) return;
        boolean cutout = !isOpaque;
        if (cutout == inCutoutBlock) return;
        if (cutout) {
            cutoutBlockStart = capturedVerts;
            inCutoutBlock = true;
        } else {
            if (capturedVerts > cutoutBlockStart) {
                pushCutoutSpan(cutoutBlockStart, capturedVerts);
            }
            inCutoutBlock = false;
        }
    }

    private static void pushCutoutSpan(int startVert, int endVert) {
        if (cutoutSpanCount + 2 > cutoutSpans.length) {
            cutoutSpans = Arrays.copyOf(cutoutSpans, cutoutSpans.length * 2);
        }
        cutoutSpans[cutoutSpanCount++] = startVert;
        cutoutSpans[cutoutSpanCount++] = endVert;
    }

    private static int getOrAssignChunkId(IRgdsChunk chunk) {
        int id = chunk.rgdsGetChunkId();
        if (id <= 0) {
            id = nextChunkId++;
            chunk.rgdsSetChunkId(id);
        }
        return id;
    }

    public static boolean shouldSkipOcclusionList() {
        ensureHandles();
        try {
            if (fAdvancedOpengl != null && fGameSettings != null && mcInstance != null) {
                return !fAdvancedOpengl.getBoolean(fGameSettings.get(mcInstance));
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    public static int appendVertices(int[] raw, int vertexCount, int drawMode,
                                     boolean hasTex, boolean hasLight, boolean hasColor) {
        if (RgdsMeshBuilder.isCapturing()) {
            return RgdsMeshBuilder.appendRawVertices(raw, vertexCount, drawMode, hasTex, hasLight, hasColor);
        }
        if (vertexCount <= 0) {
            return 0;
        }
        if (drawMode != GL11.GL_QUADS) {
            return vertexCount * 32;
        }
        int quadVerts = vertexCount & ~3;
        if (quadVerts <= 0) {
            return 0;
        }
        if (RgdsNative.ensureGlInit()) {
            int needInts = (capturedVerts + quadVerts) * 8;
            if (nativeRawInts.length < needInts) {
                int newCap = Math.max(needInts, nativeRawInts.length * 2);
                nativeRawInts = Arrays.copyOf(nativeRawInts, newCap);
            }
            System.arraycopy(raw, 0, nativeRawInts, capturedVerts * 8, quadVerts * 8);
            nativeHasTex |= hasTex;
            nativeHasLight |= hasLight;
            nativeHasColor |= hasColor;
            capturedVerts += quadVerts;
            return vertexCount * 32;
        }
        int needed = (capturedVerts + quadVerts) * INTS_PER_VERT;
        if (stagingInts.length < needed) {
            int newCap = Math.max(needed, stagingInts.length * 2);
            int[] next = new int[newCap];
            if (capturedVerts > 0) {
                System.arraycopy(stagingInts, 0, next, 0, capturedVerts * INTS_PER_VERT);
            }
            stagingInts = next;
        }
        int dst = capturedVerts * INTS_PER_VERT;
        int src = 0;
        int end = quadVerts * 8;
        if (hasColor && hasLight) {
            while (src < end) {
                stagingInts[dst] = raw[src];
                stagingInts[dst + 1] = raw[src + 1];
                stagingInts[dst + 2] = raw[src + 2];
                stagingInts[dst + 3] = raw[src + 3];
                stagingInts[dst + 4] = raw[src + 4];
                stagingInts[dst + 5] = raw[src + 5];
                stagingInts[dst + 6] = raw[src + 7];
                src += 8;
                dst += 7;
            }
        } else {
            while (src < end) {
                stagingInts[dst] = raw[src];
                stagingInts[dst + 1] = raw[src + 1];
                stagingInts[dst + 2] = raw[src + 2];
                stagingInts[dst + 3] = hasTex ? raw[src + 3] : 0;
                stagingInts[dst + 4] = hasTex ? raw[src + 4] : 0;
                stagingInts[dst + 5] = hasColor ? raw[src + 5] : 0xFFFFFFFF;
                stagingInts[dst + 6] = hasLight ? raw[src + 7] : 0x00F000F0;
                src += 8;
                dst += 7;
            }
        }
        capturedVerts += quadVerts;
        return vertexCount * 32;
    }

    public static void endPass(IRgdsChunk chunk, int pass) {
        capturing = false;
        int verts = capturedVerts;
        capturedVerts = 0;
        if (inCutoutBlock) {
            if (verts > cutoutBlockStart) {
                pushCutoutSpan(cutoutBlockStart, verts);
            }
            inCutoutBlock = false;
        }
        if (RgdsNative.ensureGlInit()) {
            int cid = getOrAssignChunkId(chunk);
            int quads = RgdsNative.nativePackAndUploadChunk(
                cid, pass, chunk.rgdsPosX(), chunk.rgdsPosY(), chunk.rgdsPosZ(),
                nativeRawInts, verts, nativeHasTex, nativeHasLight, nativeHasColor,
                cutoutSpans, pass == 0 ? cutoutSpanCount : 0);
            chunk.rgdsSetPass(pass, quads > 0 ? cid : 0, quads);
            cutoutSpanCount = 0;
            return;
        }
        int quads = verts >>> 2;
        int oldVbo = chunk.rgdsGetVbo(pass);
        if (quads <= 0) {
            if (oldVbo != 0) {
                deleteVbo(oldVbo);
                chunk.rgdsSetPass(pass, 0, 0);
            }
            return;
        }
        int totalInts = verts * INTS_PER_VERT;
        int totalBytes = totalInts * 4;
        if (directBytes.capacity() < totalBytes) {
            int newCap = Math.max(totalBytes, directBytes.capacity() * 2);
            directBytes = ByteBuffer.allocateDirect(newCap).order(ByteOrder.nativeOrder());
            directInts = directBytes.asIntBuffer();
        }
        directInts.clear();
        directInts.put(stagingInts, 0, totalInts);
        directBytes.position(0);
        directBytes.limit(totalBytes);

        int vbo = oldVbo != 0 ? oldVbo : GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, directBytes, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        trackVboSize(vbo, totalBytes);
        chunk.rgdsSetPass(pass, vbo, quads);
    }

    public static void clearSkipped(IRgdsChunk chunk) {
        if (RgdsNative.isLoaded() && RgdsNative.ensureGlInit()) {
            if (chunk.rgdsSkipPass(0) && chunk.rgdsGetQuads(0) > 0) {
                RgdsNative.nativePackAndUploadChunk(
                    getOrAssignChunkId(chunk), 0, chunk.rgdsPosX(), chunk.rgdsPosY(), chunk.rgdsPosZ(),
                    null, 0, false, false, false, null, 0);
                chunk.rgdsSetPass(0, 0, 0);
            }
            if (chunk.rgdsSkipPass(1) && chunk.rgdsGetQuads(1) > 0) {
                RgdsNative.nativePackAndUploadChunk(
                    getOrAssignChunkId(chunk), 1, chunk.rgdsPosX(), chunk.rgdsPosY(), chunk.rgdsPosZ(),
                    null, 0, false, false, false, null, 0);
                chunk.rgdsSetPass(1, 0, 0);
            }
            return;
        }
        if (chunk.rgdsSkipPass(0) && chunk.rgdsGetVbo(0) != 0) {
            deleteVbo(chunk.rgdsGetVbo(0));
            chunk.rgdsSetPass(0, 0, 0);
        }
        if (chunk.rgdsSkipPass(1) && chunk.rgdsGetVbo(1) != 0) {
            deleteVbo(chunk.rgdsGetVbo(1));
            chunk.rgdsSetPass(1, 0, 0);
        }
    }

    public static void releaseChunk(IRgdsChunk chunk) {
        if (RgdsNative.isLoaded() && RgdsNative.ensureGlInit()) {
            int cid = chunk.rgdsGetChunkId();
            if (cid > 0) {
                RgdsNative.nativeReleaseChunk(cid);
            }
            chunk.rgdsSetPass(0, 0, 0);
            chunk.rgdsSetPass(1, 0, 0);
            return;
        }
        int v0 = chunk.rgdsGetVbo(0);
        if (v0 != 0) {
            deleteVbo(v0);
            chunk.rgdsSetPass(0, 0, 0);
        }
        int v1 = chunk.rgdsGetVbo(1);
        if (v1 != 0) {
            deleteVbo(v1);
            chunk.rgdsSetPass(1, 0, 0);
        }
    }

    public static void releaseAll() {
        RgdsMeshBuilder.reset();
        capturing = false;
        capturedVerts = 0;
        cutoutSpanCount = 0;
        inCutoutBlock = false;
        if (RgdsNative.isLoaded() && RgdsNative.ensureGlInit()) {
            RgdsNative.nativeReleaseAll();
        }
        if (!vboSizes.isEmpty()) {
            for (Integer id : vboSizes.keySet()) {
                if (id != null && id.intValue() != 0) {
                    try {
                        GL15.glDeleteBuffers(id.intValue());
                    } catch (Throwable ignored) {
                    }
                }
            }
            vboSizes.clear();
            totalVboBytes = 0L;
        }
        if (sharedEbo != 0) {
            try {
                GL15.glDeleteBuffers(sharedEbo);
            } catch (Throwable ignored) {
            }
            sharedEbo = 0;
        }
    }

    private static void deleteVbo(int vbo) {
        Integer prev = vboSizes.remove(vbo);
        if (prev != null) {
            totalVboBytes -= prev.intValue();
        }
        GL15.glDeleteBuffers(vbo);
    }

    private static void trackVboSize(int vbo, int bytes) {
        Integer prev = vboSizes.put(vbo, bytes);
        if (prev != null) {
            totalVboBytes -= prev.intValue();
        }
        totalVboBytes += bytes;
    }

    private static void ensureSharedEbo() {
        if (sharedEbo != 0) {
            return;
        }
        ByteBuffer buf = ByteBuffer.allocateDirect(MAX_QUADS_PER_DRAW * 6 * 2).order(ByteOrder.nativeOrder());
        ShortBuffer sb = buf.asShortBuffer();
        for (int q = 0; q < MAX_QUADS_PER_DRAW; q++) {
            int base = q * 4;
            sb.put((short) base);
            sb.put((short) (base + 1));
            sb.put((short) (base + 2));
            sb.put((short) base);
            sb.put((short) (base + 2));
            sb.put((short) (base + 3));
        }
        buf.position(0);
        buf.limit(MAX_QUADS_PER_DRAW * 6 * 2);
        sharedEbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, sharedEbo);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
    }

    public static int renderSorted(Object rg, int start, int limit, int pass, double partialTicks) {
        ensureHandles();
        Object[] sorted;
        Object viewEntity;
        Object entityRenderer;
        boolean occEnabled;
        int renderDistChunks;
        try {
            sorted = (Object[]) fSortedRenderers.get(rg);
            if (sorted == null) return 0;
            viewEntity = fRenderViewEntity.get(mcInstance);
            if (viewEntity == null) return 0;
            entityRenderer = fEntityRenderer.get(mcInstance);
            occEnabled = fOcclusionEnabled.getBoolean(rg);
            renderDistChunks = fRenderDist.getInt(fGameSettings.get(mcInstance));
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }

        double camX, camY, camZ;
        try {
            double lx = fLastX.getDouble(viewEntity);
            double ly = fLastY.getDouble(viewEntity);
            double lz = fLastZ.getDouble(viewEntity);
            camX = lx + (fPosX.getDouble(viewEntity) - lx) * partialTicks;
            camY = ly + (fPosY.getDouble(viewEntity) - ly) * partialTicks;
            camZ = lz + (fPosZ.getDouble(viewEntity) - lz) * partialTicks;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }

        int first = start;
        int last = limit;
        int step = 1;
        if (pass == 1) {
            first = sorted.length - 1 - start;
            last = sorted.length - 1 - limit;
            step = -1;
        }

        double fogLimit = renderDistChunks * 16.0 + 20.0;
        double fogLimitSq = fogLimit * fogLimit;

        int loaded = 0, skipped = 0, clipped = 0, occluded = 0, rendered = 0;
        boolean useNative = RgdsNative.isLoaded() && RgdsNative.ensureGlInit();
        boolean glReady = false;
        int visCount = 0;

        try {
            for (int i = first; i != last; i += step) {
                IRgdsChunk wr = (IRgdsChunk) sorted[i];
                if (wr == null) continue;

                boolean skipPass = wr.rgdsSkipPass(pass);
                boolean inFrustum = wr.rgdsInFrustum();

                if (pass == 0) {
                    loaded++;
                    if (skipPass) {
                        skipped++;
                    } else if (!inFrustum) {
                        clipped++;
                    } else {
                        rendered++;
                    }
                }

                if (skipPass || !inFrustum) {
                    continue;
                }
                if (FOG_CULL) {
                    double dx = wr.rgdsPosXPlus() - camX;
                    double dz = wr.rgdsPosZPlus() - camZ;
                    if (dx * dx + dz * dz > fogLimitSq) {
                        continue;
                    }
                }

                int quads = wr.rgdsGetQuads(pass);
                if (quads <= 0) {
                    continue;
                }

                if (useNative) {
                    int cid = wr.rgdsGetChunkId();
                    if (cid > 0) {
                        if (visCount >= visChunkIds.length) {
                            visChunkIds = Arrays.copyOf(visChunkIds, visChunkIds.length * 2);
                        }
                        visChunkIds[visCount++] = cid;
                        frameChunksDrawn++;
                    }
                    continue;
                }

                int vbo = wr.rgdsGetVbo(pass);
                if (vbo <= 0) {
                    continue;
                }

                if (!glReady) {
                    glReady = true;
                    ensureSharedEbo();
                    mEnableLightmap.invoke(entityRenderer, partialTicks);
                    GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, sharedEbo);
                    GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
                    GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
                    GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                    GL13.glClientActiveTexture(GL13.GL_TEXTURE1);
                    GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                    GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
                }

                float tx = (float) (wr.rgdsPosX() - camX);
                float ty = (float) (wr.rgdsPosY() - camY);
                float tz = (float) (wr.rgdsPosZ() - camZ);

                GL11.glPushMatrix();
                GL11.glTranslatef(tx, ty, tz);

                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
                if (quads <= MAX_QUADS_PER_DRAW) {
                    GL11.glVertexPointer(3, GL11.GL_FLOAT, STRIDE, 0L);
                    GL11.glTexCoordPointer(2, GL11.GL_FLOAT, STRIDE, 12L);
                    GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, STRIDE, 20L);
                    GL13.glClientActiveTexture(GL13.GL_TEXTURE1);
                    GL11.glTexCoordPointer(2, GL11.GL_SHORT, STRIDE, 24L);
                    GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
                    GL11.glDrawElements(GL11.GL_TRIANGLES, quads * 6, GL11.GL_UNSIGNED_SHORT, 0L);
                    frameDrawCalls++;
                } else {
                    for (int q = 0; q < quads; q += MAX_QUADS_PER_DRAW) {
                        int batch = Math.min(MAX_QUADS_PER_DRAW, quads - q);
                        long off = (long) q * 4L * STRIDE;
                        GL11.glVertexPointer(3, GL11.GL_FLOAT, STRIDE, off);
                        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, STRIDE, off + 12L);
                        GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, STRIDE, off + 20L);
                        GL13.glClientActiveTexture(GL13.GL_TEXTURE1);
                        GL11.glTexCoordPointer(2, GL11.GL_SHORT, STRIDE, off + 24L);
                        GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
                        GL11.glDrawElements(GL11.GL_TRIANGLES, batch * 6, GL11.GL_UNSIGNED_SHORT, 0L);
                        frameDrawCalls++;
                    }
                }
                GL11.glPopMatrix();
                frameChunksDrawn++;
            }

            if (useNative && visCount > 0) {
                mvBuf.clear();
                GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, mvBuf);
                mvBuf.get(mvArr);
                projBuf.clear();
                GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projBuf);
                projBuf.get(projArr);

                int fogMode = 0;
                float fogStart = 0.0f, fogEnd = 96.0f, fogDens = 0.01f;
                float fogR = 0.75f, fogG = 0.85f, fogB = 1.0f;
                if (GL11.glIsEnabled(GL11.GL_FOG)) {
                    int m = GlStateCache.getLiveFogMode();
                    if (m == GL11.GL_LINEAR) fogMode = 1;
                    else if (m == GL11.GL_EXP) fogMode = 2;
                    else if (m == GL11.GL_EXP2) fogMode = 3;
                    fogStart = GlStateCache.getLiveFogStart();
                    fogEnd = GlStateCache.getLiveFogEnd();
                    fogDens = GlStateCache.getLiveFogDensity();
                    fogColBuf.clear();
                    GL11.glGetFloat(GL11.GL_FOG_COLOR, fogColBuf);
                    fogR = fogColBuf.get(0);
                    fogG = fogColBuf.get(1);
                    fogB = fogColBuf.get(2);
                }

                mEnableLightmap.invoke(entityRenderer, partialTicks);
                int draws = RgdsNative.nativeRenderPass(
                    pass, visChunkIds, visCount, mvArr, projArr,
                    camX, camY, camZ, fogMode, fogStart, fogEnd, fogDens, fogR, fogG, fogB);
                frameDrawCalls += draws;
                mDisableLightmap.invoke(entityRenderer, partialTicks);
            } else if (glReady) {
                GL13.glClientActiveTexture(GL13.GL_TEXTURE1);
                GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
                GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
                GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
                mDisableLightmap.invoke(entityRenderer, partialTicks);
            }

            if (pass == 0) {
                fRendLoaded.setInt(rg, fRendLoaded.getInt(rg) + loaded);
                fRendSkipped.setInt(rg, fRendSkipped.getInt(rg) + skipped);
                fRendClipped.setInt(rg, fRendClipped.getInt(rg) + clipped);
                fRendOccluded.setInt(rg, fRendOccluded.getInt(rg) + occluded);
                fRendRendered.setInt(rg, fRendRendered.getInt(rg) + rendered);
            }
            return pass == 0 ? rendered : countVisible(sorted, first, last, step, pass);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static int countVisible(Object[] sorted, int first, int last, int step, int pass) {
        int c = 0;
        for (int i = first; i != last; i += step) {
            IRgdsChunk wr = (IRgdsChunk) sorted[i];
            if (wr != null && !wr.rgdsSkipPass(pass) && wr.rgdsInFrustum() && wr.rgdsGetQuads(pass) > 0) {
                c++;
            }
        }
        return c;
    }

    static Field declField(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> k = cls; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(cls.getName() + "." + name);
    }

    static Method declMethod(Class<?> cls, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> k = cls; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(cls.getName() + "." + name);
    }

    private static void ensureHandles() {
        if (handlesReady) {
            return;
        }
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            mcInstance = declMethod(mcClass, "func_71410_x").invoke(null);
            fRenderViewEntity = declField(mcClass, "field_71451_h");
            fEntityRenderer = declField(mcClass, "field_71460_t");
            fGameSettings = declField(mcClass, "field_71474_y");
            fRenderGlobal = declField(mcClass, "field_71438_f");
            fCurrentScreen = declField(mcClass, "field_71462_r");
            fWorld = declField(mcClass, "field_71441_e");
            fDisplayW = declField(mcClass, "field_71443_c");
            fDisplayH = declField(mcClass, "field_71440_d");

            Class<?> fbClass = Class.forName("net.minecraft.client.shader.Framebuffer");
            mFbBind = declMethod(fbClass, "func_147610_a", boolean.class);
            mFbUnbind = declMethod(fbClass, "func_147609_e");
            mFbRender = declMethod(fbClass, "func_147615_c", int.class, int.class);
            Class<?> oghClass = Class.forName("net.minecraft.client.renderer.OpenGlHelper");
            mBindFboHelper = declMethod(oghClass, "func_153171_g", int.class, int.class);

            Class<?> gsClass = fGameSettings.getType();
            fRenderDist = declField(gsClass, "field_151451_c");
            fAdvancedOpengl = declField(gsClass, "field_74349_h");

            Class<?> erClass = fEntityRenderer.getType();
            mEnableLightmap = declMethod(erClass, "func_78463_b", double.class);
            mDisableLightmap = declMethod(erClass, "func_78483_a", double.class);

            Class<?> entClass = Class.forName("net.minecraft.entity.Entity");
            fLastX = declField(entClass, "field_70142_S");
            fLastY = declField(entClass, "field_70137_T");
            fLastZ = declField(entClass, "field_70136_U");
            fPosX = declField(entClass, "field_70165_t");
            fPosY = declField(entClass, "field_70163_u");
            fPosZ = declField(entClass, "field_70161_v");

            Class<?> rgClass = Class.forName("net.minecraft.client.renderer.RenderGlobal");
            fSortedRenderers = declField(rgClass, "field_72768_k");
            fWorldRenderers = declField(rgClass, "field_72765_l");
            fOcclusionEnabled = declField(rgClass, "field_72774_t");
            fRendLoaded = declField(rgClass, "field_72751_K");
            fRendClipped = declField(rgClass, "field_72744_L");
            fRendOccluded = declField(rgClass, "field_72745_M");
            fRendRendered = declField(rgClass, "field_72746_N");
            fRendSkipped = declField(rgClass, "field_72747_O");

            cFrustrum = Class.forName("net.minecraft.client.renderer.culling.Frustrum");
            fFrustrumHelper = declField(cFrustrum, "field_78552_a");
            fFrustrumX = declField(cFrustrum, "field_78550_b");
            fFrustrumY = declField(cFrustrum, "field_78551_c");
            fFrustrumZ = declField(cFrustrum, "field_78549_d");
            Class<?> chClass = Class.forName("net.minecraft.client.renderer.culling.ClippingHelper");
            fClipPlanes = declField(chClass, "field_78557_a");

            handlesReady = true;
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("RGDS Render failed to bind SRG handles", e);
        }
    }
}
