/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Server-side chunk load/generation pacer + velocity-predictive async disk NBT prefetcher.
 *
 * Baseline profiling on Anbernic RG DS Plus showed that PlayerManager.updateMountedMovingPlayer
 * synchronously created 13..169 PlayerInstances in a single tick on teleport/flight, freezing
 * MinecraftServer.tick for 6.7..17.2 seconds while generating chunks (so client received only 5
 * chunks in 30s during fastfly).
 *
 * This pacer:
 *  1. Immediately removes out-of-range PlayerInstances behind the player so chunks unload cleanly.
 *  2. Enqueues newly entered (cx, cz) coordinates per player with velocity-weighted priority
 *     (closest chunks & chunks directly ahead of movement vector load first).
 *  3. Processes pending chunks on every PlayerManager.updatePlayerInstances() tick within a strict
 *     time budget (default 18 ms/tick), discarding stale entries that already fell out of viewDistance
 *     during fast flight (zero wasted generation behind the player!).
 *  4. Runs a single low-priority background thread that pre-reads & decompresses existing chunks from
 *     RegionFile into a small bounded (24-entry) ConcurrentHashMap<Long, NBTTagCompound> ahead of the
 *     player, invalidating on any chunk save for 100% world data safety.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public final class RgdsServerChunkPacer {
    public static final boolean ENABLED = Boolean.parseBoolean(
        System.getProperty("rgds.chunk.serverPacer", "true"));
    public static final boolean PREFETCH = Boolean.parseBoolean(
        System.getProperty("rgds.chunk.asyncPrefetch", "true"));
    private static final long TICK_BUDGET_NS = Math.max(
        4_000_000L,
        (long) (Double.parseDouble(System.getProperty("rgds.chunk.serverBudgetMs", "18.0")) * 1_000_000.0)
    );
    private static final int MAX_NEW_PER_TICK = Math.max(1, Integer.getInteger("rgds.chunk.maxServerChunksPerTick", 6));
    private static final int PREFETCH_CACHE_MAX = 24;

    private static final class PlayerQueue {
        final Object player;
        final Object playerManager;
        final LinkedHashMap<Long, Integer> pending = new LinkedHashMap<Long, Integer>(256);
        int lastCx, lastCz;
        float vx, vz;
        int viewRadius;

        PlayerQueue(Object pm, Object p) {
            this.playerManager = pm;
            this.player = p;
        }
    }

    private static final Map<Object, PlayerQueue> QUEUES = new ConcurrentHashMap<Object, PlayerQueue>();

    // Bounded async disk+inflate prefetch cache: key = packKey(cx, cz) -> decompressed NBT byte[]
    private static volatile File activeSaveDir = null;
    private static volatile Set<Object> activePendingSaveCoords = null;
    private static volatile Object activeSaveLock = null;
    private static final ConcurrentHashMap<Long, byte[]> PREFETCH_RAW = new ConcurrentHashMap<Long, byte[]>(32);
    private static final LinkedBlockingQueue<Long> PREFETCH_WORK = new LinkedBlockingQueue<Long>(64);
    private static volatile Thread prefetchThread = null;

    // Reflection handles (server-side, called at most a few times per tick)
    private static boolean ready = false;
    private static Field fPmWorld, fPmViewRad, fPmPlayers;
    private static Field fEmpPosX, fEmpPosZ, fEmpManX, fEmpManZ;
    private static Method mPmGetWatcher, mPmOverlaps;
    private static Method mPiAddPlayer, mPiRemovePlayer;
    private static Method mRegionReadStream;
    private static Field fLoaderSaveDir, fLoaderPendingSet, fLoaderSyncLock;
    private static Class<?> cChunkCoord;
    private static java.lang.reflect.Constructor<?> ctorChunkCoord;

    private RgdsServerChunkPacer() {
    }

    private static long packKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    public static void clearAll() {
        QUEUES.clear();
        PREFETCH_RAW.clear();
        PREFETCH_WORK.clear();
        activeSaveDir = null;
        activePendingSaveCoords = null;
        activeSaveLock = null;
    }

    /** Called by ASM at start of PlayerManager.func_72683_a (addPlayer) / func_72685_d (updateMountedMovingPlayer). */
    public static boolean handlePlayerMove(Object pm, Object player, boolean isInitialAdd) {
        if (!ENABLED) return false;
        try {
            ensureHandles();
            int curCx = ((int) fEmpPosX.getDouble(player)) >> 4;
            int curCz = ((int) fEmpPosZ.getDouble(player)) >> 4;
            int viewRad = fPmViewRad.getInt(pm);

            if (isInitialAdd) {
                fEmpManX.setDouble(player, fEmpPosX.getDouble(player));
                fEmpManZ.setDouble(player, fEmpPosZ.getDouble(player));
                List players = (List) fPmPlayers.get(pm);
                if (!players.contains(player)) {
                    players.add(player);
                }
                PlayerQueue pq = new PlayerQueue(pm, player);
                pq.lastCx = curCx;
                pq.lastCz = curCz;
                pq.viewRadius = viewRad;
                QUEUES.put(player, pq);

                // Synchronously attach immediate 3x3 around spawn so player never falls into void;
                // pace the remaining ring across subsequent ticks!
                for (int cx = curCx - viewRad; cx <= curCx + viewRad; cx++) {
                    for (int cz = curCz - viewRad; cz <= curCz + viewRad; cz++) {
                        int adx = Math.abs(cx - curCx);
                        int adz = Math.abs(cz - curCz);
                        if (adx <= 1 && adz <= 1) {
                            Object pi = mPmGetWatcher.invoke(pm, cx, cz, Boolean.TRUE);
                            if (pi != null) mPiAddPlayer.invoke(pi, player);
                        } else {
                            pq.pending.put(packKey(cx, cz), Integer.valueOf(1));
                        }
                    }
                }
                schedulePrefetch(pq);
                return true;
            }

            double dX = fEmpManX.getDouble(player) - fEmpPosX.getDouble(player);
            double dZ = fEmpManZ.getDouble(player) - fEmpPosZ.getDouble(player);
            if (dX * dX + dZ * dZ < 64.0) {
                return true;
            }

            int oldCx = ((int) fEmpManX.getDouble(player)) >> 4;
            int oldCz = ((int) fEmpManZ.getDouble(player)) >> 4;
            int diffX = curCx - oldCx;
            int diffZ = curCz - oldCz;
            if (diffX == 0 && diffZ == 0) {
                return true;
            }

            PlayerQueue pq = QUEUES.get(player);
            if (pq == null || pq.playerManager != pm) {
                pq = new PlayerQueue(pm, player);
                QUEUES.put(player, pq);
            }
            pq.lastCx = curCx;
            pq.lastCz = curCz;
            pq.viewRadius = viewRad;
            // Smooth velocity vector for forward-looking chunk prioritization
            float mag = (float) Math.sqrt((double) diffX * diffX + (double) diffZ * diffZ);
            if (mag > 0.01f) {
                pq.vx = pq.vx * 0.4f + (diffX / mag) * 0.6f;
                pq.vz = pq.vz * 0.4f + (diffZ / mag) * 0.6f;
            }

            // 1) Remove out-of-range PlayerInstances immediately & prune stale pending entries
            for (int cx = oldCx - viewRad; cx <= oldCx + viewRad; cx++) {
                for (int cz = oldCz - viewRad; cz <= oldCz + viewRad; cz++) {
                    if (!((Boolean) mPmOverlaps.invoke(pm, cx, cz, curCx, curCz, viewRad)).booleanValue()) {
                        pq.pending.remove(packKey(cx, cz));
                        Object pi = mPmGetWatcher.invoke(pm, cx, cz, Boolean.FALSE);
                        if (pi != null) {
                            mPiRemovePlayer.invoke(pi, player);
                        }
                    }
                }
            }

            // 2) Enqueue newly entered chunks (instead of synchronously generating all 13..169 in 1 tick!)
            for (int cx = curCx - viewRad; cx <= curCx + viewRad; cx++) {
                for (int cz = curCz - viewRad; cz <= curCz + viewRad; cz++) {
                    if (!((Boolean) mPmOverlaps.invoke(pm, cx, cz, oldCx, oldCz, viewRad)).booleanValue()) {
                        pq.pending.put(packKey(cx, cz), Integer.valueOf(1));
                    }
                }
            }

            fEmpManX.setDouble(player, fEmpPosX.getDouble(player));
            fEmpManZ.setDouble(player, fEmpPosZ.getDouble(player));

            // 3) Process a bounded budget immediately so nearby chunks arrive right away
            drainPlayerQueue(pq, TICK_BUDGET_NS / 2L);
            schedulePrefetch(pq);
            return true;
        } catch (Throwable t) {
            System.err.println("[RGDS Pacer] handlePlayerMove fallback: " + t);
            return false;
        }
    }

    /** Called by ASM on PlayerManager.func_72695_c (removePlayer). */
    public static void onPlayerRemoved(Object player) {
        if (player != null) {
            QUEUES.remove(player);
        }
    }

    /** Called by ASM at start of PlayerManager.func_72693_b (updatePlayerInstances) every server tick. */
    public static void onServerManagerTick(Object pm) {
        if (!ENABLED || QUEUES.isEmpty()) return;
        try {
            ensureHandles();
            long deadline = System.nanoTime() + TICK_BUDGET_NS;
            Iterator<Map.Entry<Object, PlayerQueue>> it = QUEUES.entrySet().iterator();
            while (it.hasNext()) {
                PlayerQueue pq = it.next().getValue();
                if (pq.playerManager != pm) continue;
                if (pq.pending.isEmpty()) continue;
                long rem = deadline - System.nanoTime();
                if (rem <= 0L) break;
                drainPlayerQueue(pq, rem);
                schedulePrefetch(pq);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void drainPlayerQueue(PlayerQueue pq, long budgetNs) throws Exception {
        if (pq.pending.isEmpty()) return;
        long startNs = System.nanoTime();
        long deadline = startNs + budgetNs;
        int curCx = ((int) fEmpPosX.getDouble(pq.player)) >> 4;
        int curCz = ((int) fEmpPosZ.getDouble(pq.player)) >> 4;
        int viewRad = fPmViewRad.getInt(pq.playerManager);
        pq.lastCx = curCx;
        pq.lastCz = curCz;
        pq.viewRadius = viewRad;

        int loaded = 0;
        while (loaded < MAX_NEW_PER_TICK && !pq.pending.isEmpty()) {
            if (loaded > 0 && System.nanoTime() >= deadline) break;

            // Pick highest-priority (closest + ahead of velocity vector) chunk & prune out-of-range
            Long bestKey = null;
            float bestScore = Float.MAX_VALUE;
            Iterator<Long> it = pq.pending.keySet().iterator();
            while (it.hasNext()) {
                Long k = it.next();
                int cx = (int) (k.longValue() >> 32);
                int cz = (int) k.longValue();
                int dx = cx - curCx;
                int dz = cz - curCz;
                if (Math.abs(dx) > viewRad || Math.abs(dz) > viewRad) {
                    it.remove(); // Already behind player during fast flight — skip generating it!
                    continue;
                }
                float d2 = (float) (dx * dx + dz * dz);
                float forwardDot = dx * pq.vx + dz * pq.vz;
                // Prioritize chunks ahead of player movement and closest to player
                float score = d2 - forwardDot * 3.5f;
                if (PREFETCH_RAW.containsKey(k)) {
                    score -= 2.0f; // Already prefetched & inflated in RAM — essentially free to attach!
                }
                if (score < bestScore) {
                    bestScore = score;
                    bestKey = k;
                }
            }
            if (bestKey == null) break;
            pq.pending.remove(bestKey);

            int cx = (int) (bestKey.longValue() >> 32);
            int cz = (int) bestKey.longValue();
            Object pi = mPmGetWatcher.invoke(pq.playerManager, cx, cz, Boolean.TRUE);
            if (pi != null) {
                mPiAddPlayer.invoke(pi, pq.player);
            }
            loaded++;
        }
    }

    private static void schedulePrefetch(PlayerQueue pq) {
        if (!PREFETCH || activeSaveDir == null || pq.pending.isEmpty()) return;
        ensurePrefetchThread();
        // Queue up to 6 nearest/forward pending chunks + 2 chunks ahead of view boundary for disk prefetch
        int curCx = pq.lastCx;
        int curCz = pq.lastCz;
        int queued = 0;
        for (Long k : pq.pending.keySet()) {
            if (queued >= 6) break;
            if (!PREFETCH_RAW.containsKey(k)) {
                PREFETCH_WORK.offer(k);
                queued++;
            }
        }
        // Predictive lookahead 1-2 chunks beyond viewRadius along movement vector
        if (Math.abs(pq.vx) + Math.abs(pq.vz) > 0.25f) {
            int aheadDist = pq.viewRadius + 1;
            int ax = curCx + Math.round(pq.vx * aheadDist);
            int az = curCz + Math.round(pq.vz * aheadDist);
            for (int off = -1; off <= 1; off++) {
                int pcx = (Math.abs(pq.vx) >= Math.abs(pq.vz)) ? ax : (ax + off);
                int pcz = (Math.abs(pq.vx) >= Math.abs(pq.vz)) ? (az + off) : az;
                Long k = packKey(pcx, pcz);
                if (!PREFETCH_RAW.containsKey(k)) {
                    PREFETCH_WORK.offer(k);
                }
            }
        }
    }

    /** Hooked into AnvilChunkLoader.saveChunk (func_75816_a) to invalidate stale prefetched bytes. */
    public static void onChunkSaved(Object loader, int cx, int cz) {
        if (!PREFETCH) return;
        registerLoader(loader);
        PREFETCH_RAW.remove(packKey(cx, cz));
    }

    /**
     * Replaces RegionFileCache.func_76549_c(File, int, int) calls inside AnvilChunkLoader.
     * Serves pre-read & pre-inflated NBT bytes from RAM on cache hit (zero SD I/O or zlib inflate).
     */
    public static DataInputStream getChunkInputStream(File saveDir, int cx, int cz) {
        try {
            ensureHandles();
            if (PREFETCH && saveDir != null) {
                if (activeSaveDir == null || !saveDir.equals(activeSaveDir)) {
                    PREFETCH_RAW.clear();
                    PREFETCH_WORK.clear();
                    activeSaveDir = saveDir;
                }
                byte[] cached = PREFETCH_RAW.remove(packKey(cx, cz));
                if (cached != null) {
                    return new DataInputStream(new ByteArrayInputStream(cached));
                }
            }
            return (DataInputStream) mRegionReadStream.invoke(null, saveDir, cx, cz);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static void registerLoader(Object loader) {
        if (loader == null) return;
        try {
            ensureHandles();
            File dir = (File) fLoaderSaveDir.get(loader);
            if (dir != null && !dir.equals(activeSaveDir)) {
                PREFETCH_RAW.clear();
                PREFETCH_WORK.clear();
                activeSaveDir = dir;
            }
            activePendingSaveCoords = (Set<Object>) fLoaderPendingSet.get(loader);
            activeSaveLock = fLoaderSyncLock.get(loader);
        } catch (Throwable ignored) {
        }
    }

    private static void ensurePrefetchThread() {
        if (prefetchThread != null) return;
        synchronized (RgdsServerChunkPacer.class) {
            if (prefetchThread != null) return;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    prefetchLoop();
                }
            }, "RGDS-Chunk-Prefetch");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY + 1);
            t.start();
            prefetchThread = t;
        }
    }

    private static void prefetchLoop() {
        byte[] tmp = new byte[8192];
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        while (true) {
            try {
                Long key = PREFETCH_WORK.take();
                File dir = activeSaveDir;
                if (dir == null || PREFETCH_RAW.size() >= PREFETCH_CACHE_MAX || PREFETCH_RAW.containsKey(key)) {
                    continue;
                }
                int cx = (int) (key.longValue() >> 32);
                int cz = (int) key.longValue();

                Object lock = activeSaveLock;
                Set<Object> pend = activePendingSaveCoords;
                if (lock != null && pend != null) {
                    Object coord = ctorChunkCoord.newInstance(cx, cz);
                    synchronized (lock) {
                        if (pend.contains(coord)) continue;
                    }
                }

                DataInputStream dis = (DataInputStream) mRegionReadStream.invoke(null, dir, cx, cz);
                if (dis == null) continue;
                byte[] inflated;
                try {
                    baos.reset();
                    int n;
                    while ((n = dis.read(tmp, 0, tmp.length)) > 0) {
                        baos.write(tmp, 0, n);
                    }
                    inflated = baos.toByteArray();
                } finally {
                    try { dis.close(); } catch (Throwable ignored) {}
                }
                if (inflated.length > 0 && dir.equals(activeSaveDir) && PREFETCH_RAW.size() < PREFETCH_CACHE_MAX) {
                    PREFETCH_RAW.put(key, inflated);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void ensureHandles() throws ReflectiveOperationException {
        if (ready) return;
        Class<?> pmClass = Class.forName("net.minecraft.server.management.PlayerManager");
        fPmWorld = ChunkVboManager.declField(pmClass, "field_72701_a");
        fPmViewRad = ChunkVboManager.declField(pmClass, "field_72698_e");
        fPmPlayers = ChunkVboManager.declField(pmClass, "field_72699_b");
        mPmGetWatcher = ChunkVboManager.declMethod(pmClass, "func_72690_a", int.class, int.class, boolean.class);
        mPmOverlaps = ChunkVboManager.declMethod(pmClass, "func_72684_a", int.class, int.class, int.class, int.class, int.class);

        Class<?> piClass = Class.forName("net.minecraft.server.management.PlayerManager$PlayerInstance");
        Class<?> empClass = Class.forName("net.minecraft.entity.player.EntityPlayerMP");
        mPiAddPlayer = ChunkVboManager.declMethod(piClass, "func_73255_a", empClass);
        mPiRemovePlayer = ChunkVboManager.declMethod(piClass, "func_73252_b", empClass);

        Class<?> entClass = Class.forName("net.minecraft.entity.Entity");
        fEmpPosX = ChunkVboManager.declField(entClass, "field_70165_t");
        fEmpPosZ = ChunkVboManager.declField(entClass, "field_70161_v");
        fEmpManX = ChunkVboManager.declField(empClass, "field_71131_d");
        fEmpManZ = ChunkVboManager.declField(empClass, "field_71132_e");

        Class<?> rfcClass = Class.forName("net.minecraft.world.chunk.storage.RegionFileCache");
        mRegionReadStream = ChunkVboManager.declMethod(rfcClass, "func_76549_c", File.class, int.class, int.class);

        Class<?> aclClass = Class.forName("net.minecraft.world.chunk.storage.AnvilChunkLoader");
        fLoaderSaveDir = ChunkVboManager.declField(aclClass, "field_75825_d");
        fLoaderPendingSet = ChunkVboManager.declField(aclClass, "field_75826_b");
        fLoaderSyncLock = ChunkVboManager.declField(aclClass, "field_75827_c");

        cChunkCoord = Class.forName("net.minecraft.world.ChunkCoordIntPair");
        ctorChunkCoord = cChunkCoord.getDeclaredConstructor(int.class, int.class);
        ctorChunkCoord.setAccessible(true);
        ready = true;
    }
}
