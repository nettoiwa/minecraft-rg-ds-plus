/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.lang.reflect.Field;
import java.util.List;

/**
 * Adaptive time-budgeted chunk rebuild scheduler replacing vanilla's unbounded RenderGlobal.updateRenderers.
 * Pairs with RgdsMeshBuilder for Y-layer time-slicing so even complex forest/cave sections never stall
 * a single frame on Cortex-A55.
 */
public final class RgdsChunkScheduler {
    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("rgds.render.scheduler", "true"));
    public static final long BUDGET_NS = Math.max(
        500_000L,
        (long) (Double.parseDouble(System.getProperty("rgds.render.budgetMs", "2.5")) * 1_000_000.0)
    );
    private static final int MAX_CANDIDATES = Math.max(1, Integer.getInteger("rgds.render.maxChunksPerFrame", 4));
    private static final int FAR_INTERVAL = Math.max(1, Integer.getInteger("rgds.render.farChunkInterval", 1));
    private static final float NEAR_DIST_SQ = 28.0F * 28.0F;

    private static Field fToUpdate;
    private static final IRgdsChunk[] bestChunks = new IRgdsChunk[MAX_CANDIDATES];
    private static final float[] bestScores = new float[MAX_CANDIDATES];
    private static int frameCounter = 0;

    private RgdsChunkScheduler() {
    }

    @SuppressWarnings("unchecked")
    public static boolean updateRenderers(Object renderGlobal, Object entity, boolean finish) {
        try {
            if (fToUpdate == null) {
                fToUpdate = ChunkVboManager.declField(renderGlobal.getClass(), "field_72767_j");
            }
            List<Object> list = (List<Object>) fToUpdate.get(renderGlobal);
            int size = list.size();
            boolean hasActive = RgdsMeshBuilder.ENABLED && !ChunkVboManager.VBO_ENABLED && RgdsMeshBuilder.hasActiveChunk();
            if (size == 0 && !hasActive) {
                return true;
            }

            long startNs = System.nanoTime();
            long baseBudget = finish ? BUDGET_NS * 3L : BUDGET_NS;
            long deadline = startNs + baseBudget;

            if (RgdsMeshBuilder.ENABLED && !ChunkVboManager.VBO_ENABLED) {
                int finished = 0;

                // 1) Continue in-progress sliced chunk first
                if (hasActive) {
                    IRgdsChunk cur = RgdsMeshBuilder.getActiveChunk();
                    boolean done = RgdsMeshBuilder.stepChunk(cur, entity, deadline);
                    if (done) {
                        cur.rgdsClearNeedsUpdate();
                        ChunkVboManager.recordRebuild();
                        finished++;
                    } else {
                        // Still slicing this chunk; compact nulls and exit frame cleanly
                        compactList(list, size);
                        return !finish;
                    }
                }

                // 2) While budget remains, pick closest visible dirty chunks (fast-skipping empty sections in 0.005ms!)
                while (finished < MAX_CANDIDATES && (finished == 0 || System.nanoTime() < deadline)) {
                    IRgdsChunk best = null;
                    float bestScore = Float.MAX_VALUE;
                    float bestRawD2 = Float.MAX_VALUE;
                    for (int i = 0; i < size; i++) {
                        Object obj = list.get(i);
                        if (obj == null) continue;
                        IRgdsChunk wr = (IRgdsChunk) obj;
                        if (!wr.rgdsNeedsUpdate()) continue;
                        float d2 = wr.rgdsDistSq(entity);
                        float score = wr.rgdsInFrustum() ? d2 * 0.25F : d2 + 2048.0F;
                        if (score < bestScore) {
                            bestScore = score;
                            bestRawD2 = d2;
                            best = wr;
                        }
                    }
                    if (best == null) break;

                    // Give near edits (<=28 blocks) a slightly larger budget (3.5ms) for instant feedback
                    long effDeadline = (bestRawD2 <= NEAR_DIST_SQ && !finish)
                        ? Math.max(deadline, startNs + Math.max(BUDGET_NS, 3_500_000L))
                        : deadline;

                    boolean done = RgdsMeshBuilder.stepChunk(best, entity, effDeadline);
                    if (done) {
                        best.rgdsClearNeedsUpdate();
                        ChunkVboManager.recordRebuild();
                        finished++;
                    } else {
                        // Paused mid-chunk within budget; resume next frame
                        break;
                    }
                }

                compactList(list, size);
                return !finish ? true : list.isEmpty();
            }

            // Legacy non-sliced path (used only when slicedMesh=false or vbo=true)
            for (int k = 0; k < MAX_CANDIDATES; k++) {
                bestChunks[k] = null;
                bestScores[k] = Float.MAX_VALUE;
            }

            int valid = 0;
            float bestRawDistSq = Float.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                IRgdsChunk wr = (IRgdsChunk) list.get(i);
                if (wr == null || !wr.rgdsNeedsUpdate()) continue;
                valid++;
                float d2 = wr.rgdsDistSq(entity);
                if (d2 < bestRawDistSq) bestRawDistSq = d2;
                float score = wr.rgdsInFrustum() ? d2 * 0.25F : d2 + 2048.0F;
                for (int k = 0; k < MAX_CANDIDATES; k++) {
                    if (score < bestScores[k]) {
                        for (int m = MAX_CANDIDATES - 1; m > k; m--) {
                            bestScores[m] = bestScores[m - 1];
                            bestChunks[m] = bestChunks[m - 1];
                        }
                        bestScores[k] = score;
                        bestChunks[k] = wr;
                        break;
                    }
                }
            }

            frameCounter++;
            boolean throttleFar = !finish && valid > 0 && bestRawDistSq > NEAR_DIST_SQ
                                  && FAR_INTERVAL > 1 && (frameCounter % FAR_INTERVAL) != 0;

            int built = 0;
            if (!throttleFar) {
                for (int k = 0; k < MAX_CANDIDATES; k++) {
                    IRgdsChunk wr = bestChunks[k];
                    if (wr == null) break;
                    if (built > 0 && System.nanoTime() >= deadline) {
                        break;
                    }
                    wr.rgdsUpdateRenderer(entity);
                    wr.rgdsClearNeedsUpdate();
                    ChunkVboManager.recordRebuild();
                    built++;
                    bestChunks[k] = null;
                }
            } else {
                for (int k = 0; k < MAX_CANDIDATES; k++) {
                    bestChunks[k] = null;
                }
            }

            compactList(list, size);
            return !finish ? true : (valid == built);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static void compactList(List<Object> list, int size) {
        int write = 0;
        for (int i = 0; i < size; i++) {
            Object obj = list.get(i);
            if (obj == null) continue;
            IRgdsChunk wr = (IRgdsChunk) obj;
            if (!wr.rgdsNeedsUpdate()) continue;
            if (write != i) {
                list.set(write, obj);
            }
            write++;
        }
        for (int i = size - 1; i >= write; i--) {
            list.remove(i);
        }
    }
}
