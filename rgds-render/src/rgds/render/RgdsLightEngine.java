/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.lang.reflect.Field;

/**
 * Fast 4x4 chunk-cached zero-reflection replacement for World.updateLightByType (func_147463_c).
 * A 17-block light radius fits strictly inside a 4x4 chunk window for every possible (x, z),
 * eliminating hundreds of LongHashMap lookups and per-block client render update calls.
 */
public final class RgdsLightEngine {
    public static final boolean ENABLED = Boolean.parseBoolean(
        System.getProperty("rgds.chunk.fastLight", "true"));

    private static final int[] DX = { -1, 1, 0, 0, 0, 0 };
    private static final int[] DY = { 0, 0, -1, 1, 0, 0 };
    private static final int[] DZ = { 0, 0, 0, 0, -1, 1 };

    private static Object skyEnum;
    private static boolean enumReady = false;

    private static final ThreadLocal<LightCtx> CTX = new ThreadLocal<LightCtx>() {
        @Override
        protected LightCtx initialValue() {
            return new LightCtx();
        }
    };

    private static final class LightCtx {
        final IRgdsLightChunk[] chunks = new IRgdsLightChunk[16];
        final Object[][] storages = new Object[16][];
        final int[][] heightMaps = new int[16][];
        int baseCx, baseCz;
        int spanX, spanZ;
        boolean isSky;
        boolean hasNoSky;
        Object skyType;
        IRgdsLightWorld world;

        int slotAt(int x, int z) {
            int ix = (x >> 4) - baseCx;
            int iz = (z >> 4) - baseCz;
            if ((ix | iz) < 0 || ix >= spanX || iz >= spanZ) return -1;
            return (iz << 2) | ix;
        }

        int getLight(int x, int y, int z) {
            if (y < 0) y = 0;
            else if (y > 255) y = 255;
            int slot = slotAt(x, z);
            if (slot < 0) return isSky ? 15 : 0;
            Object[] arr = storages[slot];
            int sy = y >> 4;
            Object ebsObj = (arr != null) ? arr[sy] : null;
            int lx = x & 15;
            int lz = z & 15;
            if (ebsObj == null) {
                if (isSky) {
                    if (hasNoSky) return 0;
                    return (y >= heightMaps[slot][(lz << 4) | lx]) ? 15 : 0;
                }
                return 0;
            }
            if (isSky && hasNoSky) return 0;
            IRgdsLightStorage ebs = (IRgdsLightStorage) ebsObj;
            byte[] nib = isSky ? ebs.rgdsSkyNibble() : ebs.rgdsBlkNibble();
            if (nib == null) return 0;
            int idx = ((y & 15) << 8) | (lz << 4) | lx;
            int b = nib[idx >> 1] & 0xFF;
            return ((idx & 1) == 0) ? (b & 15) : (b >>> 4);
        }

        void setLight(int x, int y, int z, int val) {
            if (y < 0 || y > 255) return;
            int slot = slotAt(x, z);
            if (slot < 0) return;
            Object[] arr = storages[slot];
            int sy = y >> 4;
            Object ebsObj = (arr != null) ? arr[sy] : null;
            int lx = x & 15;
            int lz = z & 15;
            if (ebsObj != null) {
                IRgdsLightStorage ebs = (IRgdsLightStorage) ebsObj;
                byte[] nib = isSky ? ebs.rgdsSkyNibble() : ebs.rgdsBlkNibble();
                if (nib != null) {
                    int idx = ((y & 15) << 8) | (lz << 4) | lx;
                    int byteIdx = idx >> 1;
                    int prev = nib[byteIdx] & 0xFF;
                    if ((idx & 1) == 0) {
                        nib[byteIdx] = (byte) ((prev & 0xF0) | (val & 0x0F));
                    } else {
                        nib[byteIdx] = (byte) ((prev & 0x0F) | ((val & 0x0F) << 4));
                    }
                    chunks[slot].rgdsSetModified();
                    return;
                }
            }
            IRgdsLightChunk ch = chunks[slot];
            ch.rgdsSetLight(skyType, lx, y, lz, val);
            storages[slot] = ch.rgdsStorageArrays();
        }

        int getOpacity(int x, int y, int z) {
            if (y < 0 || y > 255) return 0;
            int slot = slotAt(x, z);
            if (slot < 0) return 0;
            Object[] arr = storages[slot];
            Object ebsObj = (arr != null) ? arr[y >> 4] : null;
            if (ebsObj == null) return 0;
            IRgdsLightStorage ebs = (IRgdsLightStorage) ebsObj;
            if (ebs.rgdsIsEmpty()) return 0;
            return chunks[slot].rgdsGetOpacity(x & 15, y, z & 15);
        }

        int computeLight(int x, int y, int z) {
            if (y < 0 || y > 255) return 0;
            int slot = slotAt(x, z);
            if (slot < 0) return 0;
            int lx = x & 15;
            int lz = z & 15;
            if (isSky && !hasNoSky && y >= heightMaps[slot][(lz << 4) | lx]) {
                return 15;
            }
            Object[] arr = storages[slot];
            Object ebsObj = (arr != null) ? arr[y >> 4] : null;
            int emit = 0;
            int opacity = 1;
            if (ebsObj != null) {
                IRgdsLightStorage ebs = (IRgdsLightStorage) ebsObj;
                if (!ebs.rgdsIsEmpty()) {
                    Object blk = ebs.rgdsGetBlock(lx, y & 15, lz);
                    if (blk != null) {
                        int rawEmit = world.rgdsBlockLightVal(blk, x, y, z);
                        emit = isSky ? 0 : rawEmit;
                        opacity = world.rgdsBlockLightOpacity(blk, x, y, z);
                        if (opacity >= 15 && rawEmit > 0) {
                            opacity = 1;
                        }
                        if (opacity < 1) {
                            opacity = 1;
                        }
                        if (opacity >= 15) {
                            return 0;
                        }
                        if (emit >= 14) {
                            return emit;
                        }
                    }
                }
            }
            int best = emit;
            for (int d = 0; d < 6; d++) {
                int v = getLight(x + DX[d], y + DY[d], z + DZ[d]) - opacity;
                if (v > best) {
                    best = v;
                    if (best >= 14) return best;
                }
            }
            return best;
        }
    }

    private RgdsLightEngine() {
    }

    private static void ensureEnum() {
        if (enumReady) return;
        try {
            Class<?> c = Class.forName("net.minecraft.world.EnumSkyBlock");
            Field f = ChunkVboManager.declField(c, "Sky");
            skyEnum = f.get(null);
            enumReady = true;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    /**
     * Returns: 1 -> handled (return true), 0 -> chunks not loaded (return false), -1 -> fallback to vanilla.
     */
    public static int updateLightByType(Object worldObj, Object skyType, int x, int y, int z) {
        if (!ENABLED) return -1;
        ensureEnum();
        IRgdsLightWorld world = (IRgdsLightWorld) worldObj;
        int minCx = (x - 17) >> 4;
        int maxCx = (x + 17) >> 4;
        int minCz = (z - 17) >> 4;
        int maxCz = (z + 17) >> 4;
        int spanX = maxCx - minCx + 1;
        int spanZ = maxCz - minCz + 1;
        if (spanX > 4 || spanZ > 4) {
            return -1;
        }

        LightCtx ctx = CTX.get();
        ctx.baseCx = minCx;
        ctx.baseCz = minCz;
        ctx.spanX = spanX;
        ctx.spanZ = spanZ;
        ctx.world = world;
        ctx.skyType = skyType;
        ctx.isSky = (skyType == skyEnum);
        ctx.hasNoSky = world.rgdsHasNoSky();

        for (int cz = minCz; cz <= maxCz; cz++) {
            for (int cx = minCx; cx <= maxCx; cx++) {
                if (!world.rgdsChunkExists(cx, cz)) {
                    return 0;
                }
                Object chObj = world.rgdsGetChunk(cx, cz);
                if (chObj == null) return 0;
                IRgdsLightChunk ch = (IRgdsLightChunk) chObj;
                if (ch.rgdsIsEmptyChunk()) return 0;
                int slot = ((cz - minCz) << 2) | (cx - minCx);
                ctx.chunks[slot] = ch;
                ctx.storages[slot] = ch.rgdsStorageArrays();
                ctx.heightMaps[slot] = ch.rgdsHeightMap();
            }
        }

        int[] queue = world.rgdsLightQueue();
        int qHead = 0;
        int qTail = 0;

        int curLight = ctx.getLight(x, y, z);
        int newLight = ctx.computeLight(x, y, z);

        boolean remote = world.rgdsIsRemote();
        boolean anyChanged = false;
        int dirtyMinX = x, dirtyMaxX = x;
        int dirtyMinY = y, dirtyMaxY = y;
        int dirtyMinZ = z, dirtyMaxZ = z;

        if (newLight > curLight) {
            queue[qTail++] = 133152;
        } else if (newLight < curLight) {
            queue[qTail++] = 133152 | (curLight << 18);
            while (qHead < qTail) {
                int entry = queue[qHead++];
                int bx = (entry & 63) - 32 + x;
                int by = ((entry >> 6) & 63) - 32 + y;
                int bz = ((entry >> 12) & 63) - 32 + z;
                int prevL = (entry >> 18) & 15;
                int saved = ctx.getLight(bx, by, bz);
                if (saved == prevL) {
                    ctx.setLight(bx, by, bz, 0);
                    if (remote) {
                        anyChanged = true;
                        if (bx < dirtyMinX) dirtyMinX = bx;
                        if (bx > dirtyMaxX) dirtyMaxX = bx;
                        if (by < dirtyMinY) dirtyMinY = by;
                        if (by > dirtyMaxY) dirtyMaxY = by;
                        if (bz < dirtyMinZ) dirtyMinZ = bz;
                        if (bz > dirtyMaxZ) dirtyMaxZ = bz;
                    }
                    if (prevL > 0) {
                        int dist = Math.abs(bx - x) + Math.abs(by - y) + Math.abs(bz - z);
                        if (dist < 17) {
                            for (int d = 0; d < 6; d++) {
                                int nx = bx + DX[d];
                                int ny = by + DY[d];
                                int nz = bz + DZ[d];
                                if (ny < 0 || ny > 255) continue;
                                int op = ctx.getOpacity(nx, ny, nz);
                                if (op < 1) op = 1;
                                int nl = ctx.getLight(nx, ny, nz);
                                if (nl == prevL - op && qTail < queue.length) {
                                    queue[qTail++] = (nx - x + 32)
                                        | ((ny - y + 32) << 6)
                                        | ((nz - z + 32) << 12)
                                        | ((prevL - op) << 18);
                                }
                            }
                        }
                    }
                }
            }
            qHead = 0;
        }

        int qLimit = queue.length - 6;
        while (qHead < qTail) {
            int entry = queue[qHead++];
            int bx = (entry & 63) - 32 + x;
            int by = ((entry >> 6) & 63) - 32 + y;
            int bz = ((entry >> 12) & 63) - 32 + z;
            if (by < 0 || by > 255) continue;
            int saved = ctx.getLight(bx, by, bz);
            int computed = ctx.computeLight(bx, by, bz);
            if (computed != saved) {
                ctx.setLight(bx, by, bz, computed);
                if (remote) {
                    anyChanged = true;
                    if (bx < dirtyMinX) dirtyMinX = bx;
                    if (bx > dirtyMaxX) dirtyMaxX = bx;
                    if (by < dirtyMinY) dirtyMinY = by;
                    if (by > dirtyMaxY) dirtyMaxY = by;
                    if (bz < dirtyMinZ) dirtyMinZ = bz;
                    if (bz > dirtyMaxZ) dirtyMaxZ = bz;
                }
                if (computed > saved) {
                    int dist = Math.abs(bx - x) + Math.abs(by - y) + Math.abs(bz - z);
                    if (dist < 17 && qTail < qLimit) {
                        if (ctx.getLight(bx - 1, by, bz) < computed)
                            queue[qTail++] = (bx - 1 - x + 32) | ((by - y + 32) << 6) | ((bz - z + 32) << 12);
                        if (ctx.getLight(bx + 1, by, bz) < computed)
                            queue[qTail++] = (bx + 1 - x + 32) | ((by - y + 32) << 6) | ((bz - z + 32) << 12);
                        if (by > 0 && ctx.getLight(bx, by - 1, bz) < computed)
                            queue[qTail++] = (bx - x + 32) | ((by - 1 - y + 32) << 6) | ((bz - z + 32) << 12);
                        if (by < 255 && ctx.getLight(bx, by + 1, bz) < computed)
                            queue[qTail++] = (bx - x + 32) | ((by + 1 - y + 32) << 6) | ((bz - z + 32) << 12);
                        if (ctx.getLight(bx, by, bz - 1) < computed)
                            queue[qTail++] = (bx - x + 32) | ((by - y + 32) << 6) | ((bz - 1 - z + 32) << 12);
                        if (ctx.getLight(bx, by, bz + 1) < computed)
                            queue[qTail++] = (bx - x + 32) | ((by - y + 32) << 6) | ((bz + 1 - z + 32) << 12);
                    }
                }
            }
        }

        if (anyChanged) {
            world.rgdsMarkRangeRender(dirtyMinX, dirtyMinY, dirtyMinZ, dirtyMaxX, dirtyMaxY, dirtyMaxZ);
        }
        return 1;
    }
}
