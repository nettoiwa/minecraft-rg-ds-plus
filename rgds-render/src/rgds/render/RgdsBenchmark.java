/* SPDX-License-Identifier: MIT */
package rgds.render;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

/**
 * Reproducible isolated benchmark & stress-testing harness for Anbernic RG DS Plus.
 * Activated ONLY when -Drgds.bench.world and -Drgds.bench.out (or RGDS_BENCH_*) are set.
 *
 * Supported scenarios (-Drgds.bench.scenario / RGDS_BENCH_SCENARIO):
 *   - prepare   : Creates isolated Creative world with fixed seed + cheats, pre-generates
 *                 corridor x=0..448 z=0 and blockedit test pad, saves chunks, exits.
 *   - explored  : 7.0 blocks/s flight along pre-generated corridor x=32..242 z=0.
 *   - newgen    : 7.0 blocks/s flight in ungenerated terrain x=0..245 z=2048.
 *   - fastfly   : 18.0 blocks/s Creative flight in ungenerated terrain x=0..540 z=4096.
 *   - blockedit : Rapid 32-block edits every 4 server ticks across 4 chunk borders.
 *   - soak      : Long multi-zone travel + teleport stress session with 15s telemetry windows.
 *   - static    : Legacy stationary camera sweep (compatibility with stage 1).
 */
public final class RgdsBenchmark {
    private static final String BENCH_WORLD = getCfg("rgds.bench.world", "RGDS_BENCH_WORLD", "").replace("%20", " ");
    private static final String BENCH_OUT = getCfg("rgds.bench.out", "RGDS_BENCH_OUT", "");
    private static final String BENCH_LABEL = getCfg("rgds.bench.label", "RGDS_BENCH_LABEL", "run");
    private static final String BENCH_SHOT = getCfg("rgds.bench.screenshot", "RGDS_BENCH_SHOT", "");
    private static final String SCENARIO = getCfg("rgds.bench.scenario", "RGDS_BENCH_SCENARIO", "static").toLowerCase(Locale.US);
    private static final long BENCH_SEED = Long.parseLong(getCfg("rgds.bench.seed", "RGDS_BENCH_SEED", "123456789"));
    private static final long WARMUP_NS = Long.parseLong(getCfg("rgds.bench.warmupSec", "RGDS_BENCH_WARMUP", "8")) * 1_000_000_000L;
    private static final long MEASURE_NS = Long.parseLong(getCfg("rgds.bench.measureSec", "RGDS_BENCH_MEASURE", "30")) * 1_000_000_000L;

    private static String getCfg(String prop, String env, String def) {
        String v = System.getProperty(prop);
        if (v != null && !v.isEmpty()) return v;
        v = System.getenv(env);
        return (v != null && !v.isEmpty()) ? v : def;
    }

    public static boolean isEnabled() {
        return !BENCH_WORLD.isEmpty() && !BENCH_OUT.isEmpty();
    }

    private enum Stage { WAIT_MENU, WAIT_WORLD, PREPARE, WARMUP, MEASURE, DONE }

    private volatile Stage stage = Stage.WAIT_MENU;
    private volatile long stageStartNs;
    private volatile int originX = 0, originY = 70, originZ = 0;
    private volatile int padBaseX = 72, padBaseY = 70, padBaseZ = -8;
    private volatile boolean originLoaded = false;
    private volatile double targetX = 32.0, targetY = 92.0, targetZ = 0.0;
    private volatile float targetYaw = -90.0F, targetPitch = 14.0F;
    private volatile boolean serverWorldConfigured = false;
    private volatile boolean prepareDone = false;
    private volatile boolean shutdownRequested = false;

    private int prepareStep = 0;
    private int serverTickCount = 0;
    private int blockEditCycle = 0;

    // Client handles
    private Object mc;
    private Field fWorld, fPlayer, fScreen, fSettings, fPauseFocus, fMcDataDir;
    private Field fPosX, fPosY, fPosZ, fPrevPosX, fPrevPosY, fPrevPosZ, fLastX, fLastY, fLastZ;
    private Field fYaw, fPitch, fPrevYaw, fPrevPitch;
    private Field fCapabilities, fAllowFlying, fIsFlying, fDisableDamage;
    private Method mLaunchWorld, mShutdown, mSetPosRot, mDisplayScreen, mGetServer, mSendAbilities;

    // Server handles
    private boolean srvHandlesReady = false;
    private Field fWorldServers, fPlayerEntities, fCcX, fCcY, fCcZ;
    private Method mGetGameRules, mSetGameRule, mSetWorldTime, mGetWorldInfo, mSetRaining, mSetThundering;
    private Method mSetPosUpdate, mSetBlock, mSaveAllChunks, mBlockFromName, mGetSpawnPoint, mGetTopY;
    private Object bAir, bStone, bGlass, bTorch;

    // Frame timing & spike tracking
    private long lastFrameNs;
    private long prevFrameGcCount = 0;
    private long prevFrameGcTimeMs = 0;
    private double[] frameMs = new double[32768];
    private int frameCount = 0;
    private int framesGt50 = 0;
    private int framesGt100 = 0;
    private long sumDrawCalls = 0;
    private long sumChunksDrawn = 0;
    private long sumRebuilds = 0;

    private static final int TOP_SPIKES = 8;
    private final double[] spikeMs = new double[TOP_SPIKES];
    private final int[] spikeFrame = new int[TOP_SPIKES];
    private final String[] spikeInfo = new String[TOP_SPIKES];

    // Soak 15s sliding window tracking
    private long soakWindowStartNs;
    private int soakWindowStartFrame;
    private long soakWindowGcCount;
    private long soakWindowGcTimeMs;
    private int soakWindowIdx = 0;

    private long gcCountStart = 0;
    private long gcTimeStartMs = 0;
    private boolean shotTaken = false;

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Stage st = stage;
        if (st == Stage.WAIT_MENU || st == Stage.DONE || shutdownRequested) return;
        try {
            ensureHandles();
            Object srv = mGetServer.invoke(mc);
            if (srv == null) return;
            ensureServerHandles(srv);
            Object[] worlds = (Object[]) fWorldServers.get(srv);
            if (worlds == null || worlds.length == 0 || worlds[0] == null) return;
            Object ws = worlds[0];
            @SuppressWarnings("rawtypes")
            List players = (List) fPlayerEntities.get(ws);
            if (players == null || players.isEmpty()) return;
            Object playerMP = players.get(0);

            if (!serverWorldConfigured) {
                serverWorldConfigured = true;
                Object gr = mGetGameRules.invoke(ws);
                mSetGameRule.invoke(gr, "doDaylightCycle", "false");
                mSetWorldTime.invoke(ws, Long.valueOf(6000L));
                Object wi = mGetWorldInfo.invoke(ws);
                if (wi != null) {
                    mSetRaining.invoke(wi, Boolean.FALSE);
                    mSetThundering.invoke(wi, Boolean.FALSE);
                }
                enableCreativeFlight(playerMP);
                initWorldOrigin(ws);
                System.out.println("[RGDS Bench] Server configured (daytime, clear weather, Creative flight, origin="
                    + originX + "," + originY + "," + originZ + " pad=" + padBaseX + "," + padBaseY + "," + padBaseZ + ")");
            }

            serverTickCount++;
            if ((serverTickCount & 31) == 0) {
                mSetWorldTime.invoke(ws, Long.valueOf(6000L));
                enableCreativeFlight(playerMP);
            }

            if (st == Stage.PREPARE) {
                runPrepareTick(srv, ws, playerMP);
                return;
            }

            if (st == Stage.WARMUP || st == Stage.MEASURE) {
                updateTargetForScenario(st == Stage.MEASURE);
                fYaw.setFloat(playerMP, targetYaw);
                fPitch.setFloat(playerMP, targetPitch);
                mSetPosUpdate.invoke(playerMP, targetX, targetY, targetZ);

                if (st == Stage.MEASURE && "blockedit".equals(SCENARIO) && (serverTickCount % 4) == 0) {
                    runBlockEditBurst(ws);
                }
            }
        } catch (Throwable t) {
            System.err.println("[RGDS Bench] ServerTick error: " + t);
            t.printStackTrace();
        }
    }

    private void initWorldOrigin(Object ws) {
        if (originLoaded) return;
        try {
            File dataDir = (File) fMcDataDir.get(mc);
            File originFile = new File(new File(new File(dataDir, "saves"), BENCH_WORLD), "rgds_bench_origin.txt");
            if (!"prepare".equals(SCENARIO) && originFile.isFile()) {
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(originFile));
                try {
                    String line = br.readLine();
                    if (line != null) {
                        String[] p = line.trim().split(",");
                        if (p.length >= 6) {
                            originX = Integer.parseInt(p[0]);
                            originY = Integer.parseInt(p[1]);
                            originZ = Integer.parseInt(p[2]);
                            padBaseX = Integer.parseInt(p[3]);
                            padBaseY = Integer.parseInt(p[4]);
                            padBaseZ = Integer.parseInt(p[5]);
                            originLoaded = true;
                            return;
                        }
                    }
                } finally {
                    br.close();
                }
            }
            // Use Minecraft's land spawn point so all trajectories fly over real terrain (forests/hills)
            Object sp = mGetSpawnPoint.invoke(ws);
            int sx = fCcX.getInt(sp);
            int sz = fCcZ.getInt(sp);
            int sy = ((Integer) mGetTopY.invoke(ws, sx, sz)).intValue();
            if (sy < 63 || sy > 110) sy = 70;
            originX = sx;
            originY = sy;
            originZ = sz;
            // Align 16x16 blockedit pad across exact 4 chunk borders (8x8 blocks in each chunk)
            padBaseX = ((originX + 40) & ~15) + 8;
            padBaseZ = (originZ & ~15) - 8;
            int topPad = ((Integer) mGetTopY.invoke(ws, padBaseX + 8, padBaseZ + 8)).intValue();
            padBaseY = Math.max(66, Math.min(100, topPad + 2));
            originLoaded = true;
            if ("prepare".equals(SCENARIO)) {
                originFile.getParentFile().mkdirs();
                try (PrintWriter pw = new PrintWriter(new FileWriter(originFile, false))) {
                    pw.println(originX + "," + originY + "," + originZ + "," + padBaseX + "," + padBaseY + "," + padBaseZ);
                }
            }
        } catch (Throwable t) {
            System.err.println("[RGDS Bench] initWorldOrigin fallback: " + t);
            originLoaded = true;
        }
    }

    private void runPrepareTick(Object srv, Object ws, Object playerMP) throws Exception {
        // Fly along originX..originX+448, originZ at 4 blocks/tick (113 ticks), then build pad and settle
        if (prepareStep <= 112) {
            double x = originX + prepareStep * 4.0;
            fYaw.setFloat(playerMP, -90.0F);
            fPitch.setFloat(playerMP, 16.0F);
            mSetPosUpdate.invoke(playerMP, x, originY + 24.0, (double) originZ);
        } else if (prepareStep == 113) {
            mSetPosUpdate.invoke(playerMP, padBaseX - 8.0, padBaseY + 8.0, padBaseZ + 8.0);
            for (int x = padBaseX; x < padBaseX + 16; x++) {
                for (int z = padBaseZ; z < padBaseZ + 16; z++) {
                    mSetBlock.invoke(ws, x, padBaseY - 1, z, bStone, 0, 2);
                    for (int y = padBaseY; y <= padBaseY + 7; y++) {
                        mSetBlock.invoke(ws, x, y, z, bAir, 0, 2);
                    }
                }
            }
            System.out.println("[RGDS Bench] Built blockedit pad across 4 chunk borders at ("
                + padBaseX + "," + padBaseY + "," + padBaseZ + ")");
        } else if (prepareStep >= 200) {
            mSaveAllChunks.invoke(srv, Boolean.FALSE);
            System.out.println("[RGDS Bench] Reference world '" + BENCH_WORLD + "' pre-generated and saved.");
            prepareDone = true;
        }
        prepareStep++;
    }

    private void runBlockEditBurst(Object ws) throws Exception {
        // Deterministically modify 32 blocks across 4 chunk borders
        int phase = blockEditCycle & 3;
        Object blk = (phase == 0) ? bStone : (phase == 1) ? bGlass : (phase == 2) ? bTorch : bAir;
        int row = (blockEditCycle / 4) & 3;
        int y = padBaseY + ((blockEditCycle / 16) % 4);
        int bx0 = padBaseX + row * 4;
        for (int dx = 0; dx < 4; dx++) {
            for (int dz = 4; dz < 12; dz++) {
                int x = bx0 + dx;
                int z = padBaseZ + dz;
                if (blk == bTorch && y > padBaseY) {
                    mSetBlock.invoke(ws, x, padBaseY, z, bTorch, 0, 3);
                } else {
                    mSetBlock.invoke(ws, x, y, z, blk, 0, 3);
                }
            }
        }
        blockEditCycle++;
    }

    private void updateTargetForScenario(boolean measuring) {
        double sec = measuring ? Math.max(0.0, (System.nanoTime() - stageStartNs) / 1e9) : 0.0;
        double flyY = Math.max(88.0, originY + 22.0);
        if ("explored".equals(SCENARIO)) {
            targetX = originX + 32.0 + sec * 7.0;
            targetY = flyY;
            targetZ = originZ;
            targetYaw = -90.0F + (float) (25.0 * Math.sin(sec * 0.5));
            targetPitch = 18.0F + (float) (5.0 * Math.sin(sec * 0.7));
        } else if ("newgen".equals(SCENARIO)) {
            targetX = originX + sec * 7.0;
            targetY = flyY + 4.0;
            targetZ = originZ + 1024.0;
            targetYaw = -90.0F + (float) (25.0 * Math.sin(sec * 0.5));
            targetPitch = 18.0F + (float) (5.0 * Math.sin(sec * 0.7));
        } else if ("fastfly".equals(SCENARIO)) {
            targetX = originX + sec * 18.0;
            targetY = flyY + 10.0;
            targetZ = originZ + 2048.0;
            targetYaw = -90.0F + (float) (20.0 * Math.sin(sec * 0.6));
            targetPitch = 20.0F;
        } else if ("blockedit".equals(SCENARIO)) {
            targetX = padBaseX - 8.0;
            targetY = padBaseY + 8.0;
            targetZ = padBaseZ + 8.0;
            targetYaw = -90.0F + (float) (12.0 * Math.sin(sec * 0.8));
            targetPitch = 24.0F + (float) (4.0 * Math.sin(sec * 0.6));
        } else if ("soak".equals(SCENARIO)) {
            int leg = ((int) (sec / 24.0)) % 5;
            double lt = sec - ((int) (sec / 24.0)) * 24.0;
            if (leg == 0) {
                targetX = originX + 32.0 + lt * 10.0; targetY = flyY; targetZ = originZ;
            } else if (leg == 1) {
                targetX = originX + lt * 10.0; targetY = flyY + 4.0; targetZ = originZ + 768.0;
            } else if (leg == 2) {
                targetX = originX + lt * 14.0; targetY = flyY + 8.0; targetZ = originZ + 1536.0;
            } else if (leg == 3) {
                targetX = originX + lt * 10.0; targetY = flyY + 4.0; targetZ = originZ - 768.0;
            } else {
                targetX = originX + 32.0 + lt * 10.0; targetY = flyY; targetZ = originZ;
            }
            targetYaw = -90.0F + (float) (25.0 * Math.sin(sec * 0.45));
            targetPitch = 18.0F + (float) (5.0 * Math.sin(sec * 0.65));
        } else {
            targetX = 40.5;
            targetY = 69.0;
            targetZ = -5.5;
            targetYaw = -101.85F + (float) (70.0 * Math.sin(sec * 0.45));
            targetPitch = 4.0F + (float) (8.0 * Math.sin(sec * 0.7));
        }
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (stage == Stage.DONE) return;
        try {
            ensureHandles();
            if (event.phase == TickEvent.Phase.START) {
                if (stage == Stage.WAIT_MENU) {
                    Object screen = fScreen.get(mc);
                    Object world = fWorld.get(mc);
                    if (world == null && screen != null && screen.getClass().getName().endsWith("GuiMainMenu")) {
                        fPauseFocus.setBoolean(fSettings.get(mc), false);
                        launchBenchmarkWorld();
                        stage = Stage.WAIT_WORLD;
                        stageStartNs = System.nanoTime();
                    }
                    return;
                }
                Object world = fWorld.get(mc);
                Object player = fPlayer.get(mc);
                Object screen = fScreen.get(mc);
                if (stage == Stage.WAIT_WORLD) {
                    if (world != null && player != null) {
                        if (screen != null && screen.getClass().getName().endsWith("GuiIngameMenu")) {
                            mDisplayScreen.invoke(mc, new Object[] { null });
                            return;
                        }
                        if (screen == null) {
                            if ("prepare".equals(SCENARIO)) {
                                stage = Stage.PREPARE;
                                stageStartNs = System.nanoTime();
                                System.out.println("[RGDS Bench] World joined, pre-generating reference corridor...");
                            } else {
                                updateTargetForScenario(false);
                                applyClientCamera(player, true);
                                stage = Stage.WARMUP;
                                stageStartNs = System.nanoTime();
                                lastFrameNs = stageStartNs;
                                System.out.println("[RGDS Bench] World joined (" + SCENARIO + "), warming up...");
                            }
                            return;
                        }
                    }
                    if (System.nanoTime() - stageStartNs > 90_000_000_000L) {
                        System.err.println("[RGDS Bench] Timeout waiting for world join, shutting down.");
                        stage = Stage.DONE;
                        shutdownRequested = true;
                        mShutdown.invoke(mc);
                    }
                    return;
                }
                if (stage == Stage.PREPARE) {
                    if (prepareDone) {
                        stage = Stage.DONE;
                        shutdownRequested = true;
                        writePrepareMarker();
                        mShutdown.invoke(mc);
                    }
                    return;
                }
                if (player != null) {
                    long now = System.nanoTime();
                    if (stage == Stage.WARMUP) {
                        updateTargetForScenario(false);
                        applyClientCamera(player, !"static".equals(SCENARIO));
                        if (now - stageStartNs >= WARMUP_NS) {
                            stage = Stage.MEASURE;
                            stageStartNs = now;
                            lastFrameNs = now;
                            frameCount = 0;
                            framesGt50 = 0;
                            framesGt100 = 0;
                            sumDrawCalls = 0;
                            sumChunksDrawn = 0;
                            sumRebuilds = 0;
                            Arrays.fill(spikeMs, 0.0);
                            Arrays.fill(spikeFrame, -1);
                            Arrays.fill(spikeInfo, null);
                            RgdsProfiler.reset();
                            RgdsChunkProfiler.reset();
                            RgdsChunkProfiler.setRecording(true);
                            captureGcBaseline();
                            prevFrameGcCount = gcCountStart;
                            prevFrameGcTimeMs = gcTimeStartMs;
                            soakWindowStartNs = now;
                            soakWindowStartFrame = 0;
                            soakWindowGcCount = gcCountStart;
                            soakWindowGcTimeMs = gcTimeStartMs;
                            soakWindowIdx = 0;
                            System.out.println("[RGDS Bench] Warmup complete, measuring scenario=" + SCENARIO + "...");
                        }
                    } else if (stage == Stage.MEASURE) {
                        updateTargetForScenario(true);
                        applyClientCamera(player, !"static".equals(SCENARIO));
                    }
                }
                return;
            }

            // Phase.END
            if (stage == Stage.WARMUP) {
                long now = System.nanoTime();
                if (!shotTaken && !BENCH_SHOT.isEmpty()
                    && now - stageStartNs >= Math.max(500_000_000L, WARMUP_NS - 1_000_000_000L)) {
                    shotTaken = true;
                    saveScreenshot(BENCH_SHOT);
                }
            } else if (stage == Stage.MEASURE) {
                long now = System.nanoTime();
                double dtMs = (now - lastFrameNs) / 1_000_000.0;
                lastFrameNs = now;
                if (frameCount >= frameMs.length) {
                    frameMs = Arrays.copyOf(frameMs, frameMs.length * 2);
                }
                int fIdx = frameCount;
                frameMs[frameCount++] = dtMs;
                if (dtMs > 50.0) framesGt50++;
                if (dtMs > 100.0) framesGt100++;
                sumDrawCalls += ChunkVboManager.getLastFrameDrawCalls();
                sumChunksDrawn += ChunkVboManager.getLastFrameChunksDrawn();
                sumRebuilds += ChunkVboManager.getLastFrameRebuilds();

                recordSpikeCandidate(fIdx, dtMs);
                RgdsProfiler.resetFrame();
                RgdsChunkProfiler.resetFrame();

                if ("soak".equals(SCENARIO) && now - soakWindowStartNs >= 15_000_000_000L) {
                    logSoakWindow(now);
                }

                if (now - stageStartNs >= MEASURE_NS) {
                    RgdsChunkProfiler.setRecording(false);
                    stage = Stage.DONE;
                    shutdownRequested = true;
                    finishAndExit((now - stageStartNs) / 1e9);
                }
            }
        } catch (Throwable t) {
            System.err.println("[RGDS Bench] Error: " + t);
            t.printStackTrace();
            RgdsChunkProfiler.setRecording(false);
            stage = Stage.DONE;
            shutdownRequested = true;
            try {
                if (mShutdown != null && mc != null) mShutdown.invoke(mc);
            } catch (Throwable ignored) {
            }
        }
    }

    private void recordSpikeCandidate(int fIdx, double dtMs) {
        long[] gcNow = readGcTotals();
        long dGcC = gcNow[0] - prevFrameGcCount;
        long dGcT = gcNow[1] - prevFrameGcTimeMs;
        prevFrameGcCount = gcNow[0];
        prevFrameGcTimeMs = gcNow[1];
        if (dtMs <= spikeMs[TOP_SPIKES - 1]) return;
        String info = RgdsProfiler.formatFrameBreakdown()
            + (dGcC > 0 ? String.format(Locale.US, " gc=+%d(%dms)", dGcC, dGcT) : "");
        int pos = TOP_SPIKES - 1;
        while (pos > 0 && dtMs > spikeMs[pos - 1]) {
            spikeMs[pos] = spikeMs[pos - 1];
            spikeFrame[pos] = spikeFrame[pos - 1];
            spikeInfo[pos] = spikeInfo[pos - 1];
            pos--;
        }
        spikeMs[pos] = dtMs;
        spikeFrame[pos] = fIdx;
        spikeInfo[pos] = info;
    }

    private void logSoakWindow(long now) {
        int n = frameCount - soakWindowStartFrame;
        if (n <= 0) return;
        double[] win = Arrays.copyOfRange(frameMs, soakWindowStartFrame, frameCount);
        double sum = 0.0;
        int g50 = 0, g100 = 0;
        for (int i = 0; i < n; i++) {
            sum += win[i];
            if (win[i] > 50.0) g50++;
            if (win[i] > 100.0) g100++;
        }
        Arrays.sort(win);
        double fps = sum > 0.0 ? (n * 1000.0) / sum : 0.0;
        double p99 = win[Math.min(n - 1, (int) (n * 0.99))];
        double max = win[n - 1];

        long[] gc = readGcTotals();
        long dGcC = gc[0] - soakWindowGcCount;
        long dGcT = gc[1] - soakWindowGcTimeMs;
        soakWindowGcCount = gc[0];
        soakWindowGcTimeMs = gc[1];

        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long usedMb = heap.getUsed() / (1024L * 1024L);
        soakWindowIdx++;
        System.out.printf(Locale.US,
            "[RGDS Soak] win=%d(%ds) frames=%d fps=%.2f p99=%.1fms max=%.1fms gt50=%d gt100=%d heap=%dMB gc=%d(%dms)%n",
            soakWindowIdx, soakWindowIdx * 15, n, fps, p99, max, g50, g100, usedMb, dGcC, dGcT);
        soakWindowStartNs = now;
        soakWindowStartFrame = frameCount;
    }

    private void launchBenchmarkWorld() throws Exception {
        File dataDir = (File) fMcDataDir.get(mc);
        File worldDir = new File(new File(dataDir, "saves"), BENCH_WORLD);
        Object ws = null;
        if (!worldDir.isDirectory() || !new File(worldDir, "level.dat").isFile()) {
            Class<?> wsClass = Class.forName("net.minecraft.world.WorldSettings");
            Class<?> wtClass = Class.forName("net.minecraft.world.WorldType");
            Object gameType = ChunkVboManager.declMethod(wsClass, "func_77161_a", int.class).invoke(null, 1); // CREATIVE
            Object worldType = ChunkVboManager.declMethod(wtClass, "func_77130_a", String.class).invoke(null, "default");
            Constructor<?> ctor = wsClass.getDeclaredConstructor(long.class, gameType.getClass(), boolean.class, boolean.class, wtClass);
            ws = ctor.newInstance(Long.valueOf(BENCH_SEED), gameType, Boolean.TRUE, Boolean.FALSE, worldType);
            ChunkVboManager.declMethod(wsClass, "func_77159_a").invoke(ws); // enableCommands
            System.out.println("[RGDS Bench] Creating isolated Creative world '" + BENCH_WORLD + "' seed=" + BENCH_SEED);
        } else {
            // Load precomputed land origin before joining world so client camera starts in the right place
            initWorldOriginFromFile(worldDir);
            System.out.println("[RGDS Bench] Loading existing world '" + BENCH_WORLD + "' (" + BENCH_LABEL + ", scenario=" + SCENARIO + ")");
        }
        mLaunchWorld.invoke(mc, BENCH_WORLD, BENCH_WORLD, ws);
    }

    private void initWorldOriginFromFile(File worldDir) {
        File originFile = new File(worldDir, "rgds_bench_origin.txt");
        if (!originFile.isFile()) return;
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(originFile))) {
            String line = br.readLine();
            if (line != null) {
                String[] p = line.trim().split(",");
                if (p.length >= 6) {
                    originX = Integer.parseInt(p[0]);
                    originY = Integer.parseInt(p[1]);
                    originZ = Integer.parseInt(p[2]);
                    padBaseX = Integer.parseInt(p[3]);
                    padBaseY = Integer.parseInt(p[4]);
                    padBaseZ = Integer.parseInt(p[5]);
                    originLoaded = true;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void writePrepareMarker() {
        try {
            File out = new File(BENCH_OUT);
            if (out.getParentFile() != null) out.getParentFile().mkdirs();
            try (PrintWriter pw = new PrintWriter(new FileWriter(out, false))) {
                pw.println("PREPARED " + BENCH_WORLD + " seed=" + BENCH_SEED);
            }
        } catch (Throwable ignored) {
        }
    }

    private void enableCreativeFlight(Object player) throws IllegalAccessException {
        Object cap = fCapabilities.get(player);
        if (cap != null) {
            fAllowFlying.setBoolean(cap, true);
            fIsFlying.setBoolean(cap, true);
            fDisableDamage.setBoolean(cap, true);
            try {
                mSendAbilities.invoke(player);
            } catch (Throwable ignored) {
            }
        }
    }

    private void applyClientCamera(Object player, boolean syncPos) throws IllegalAccessException {
        fPrevYaw.setFloat(player, targetYaw);
        fYaw.setFloat(player, targetYaw);
        fPrevPitch.setFloat(player, targetPitch);
        fPitch.setFloat(player, targetPitch);
        if (syncPos) {
            // Smoothly pin client player position to deterministic trajectory between 20Hz server ticks
            fPosX.setDouble(player, targetX);
            fPosY.setDouble(player, targetY);
            fPosZ.setDouble(player, targetZ);
            fPrevPosX.setDouble(player, targetX);
            fPrevPosY.setDouble(player, targetY);
            fPrevPosZ.setDouble(player, targetZ);
            fLastX.setDouble(player, targetX);
            fLastY.setDouble(player, targetY);
            fLastZ.setDouble(player, targetZ);
        }
    }

    private static long[] readGcTotals() {
        List<GarbageCollectorMXBean> beans = ManagementFactory.getGarbageCollectorMXBeans();
        long c = 0, t = 0;
        for (GarbageCollectorMXBean b : beans) {
            long bc = b.getCollectionCount();
            long bt = b.getCollectionTime();
            if (bc > 0) c += bc;
            if (bt > 0) t += bt;
        }
        return new long[] { c, t };
    }

    private void captureGcBaseline() {
        long[] gc = readGcTotals();
        gcCountStart = gc[0];
        gcTimeStartMs = gc[1];
    }

    private void finishAndExit(double actualSec) throws Exception {
        long[] gc = readGcTotals();
        long dGcCount = gc[0] - gcCountStart;
        long dGcTime = gc[1] - gcTimeStartMs;

        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        long heapUsedMb = heap.getUsed() / (1024L * 1024L);
        long heapMaxMb = heap.getMax() / (1024L * 1024L);

        double totalMs = 0.0;
        for (int i = 0; i < frameCount; i++) totalMs += frameMs[i];
        double avgMs = frameCount > 0 ? totalMs / frameCount : 0.0;
        double avgFps = totalMs > 0.0 ? (frameCount * 1000.0) / totalMs : 0.0;

        double[] sorted = Arrays.copyOf(frameMs, frameCount);
        Arrays.sort(sorted);
        double p50  = percentile(sorted, 0.50);
        double p95  = percentile(sorted, 0.95);
        double p99  = percentile(sorted, 0.99);
        double p999 = percentile(sorted, 0.999);
        double maxMs = frameCount > 0 ? sorted[frameCount - 1] : 0.0;

        double low1Fps  = tailLowFps(sorted, 0.99, avgMs);
        double low01Fps = tailLowFps(sorted, 0.999, avgMs);

        double gt50Pct  = frameCount > 0 ? (framesGt50 * 100.0 / frameCount) : 0.0;
        double gt100Pct = frameCount > 0 ? (framesGt100 * 100.0 / frameCount) : 0.0;

        String profStr = RgdsProfiler.formatAverages(frameCount);
        String cprofStr = RgdsChunkProfiler.formatSummary(actualSec);

        String summary = String.format(Locale.US,
            "[RGDS Bench] label=%s scenario=%s frames=%d avgFps=%.2f low1Fps=%.2f low01Fps=%.2f avgMs=%.2f p50=%.2f p95=%.2f p99=%.2f p999=%.2f max=%.2f gt50=%d(%.1f%%) gt100=%d(%.1f%%) rebuilds=%d heap=%d/%dMB gc=%d(%dms) %s",
            BENCH_LABEL, SCENARIO, frameCount, avgFps, low1Fps, low01Fps, avgMs, p50, p95, p99, p999, maxMs,
            framesGt50, gt50Pct, framesGt100, gt100Pct, sumRebuilds, heapUsedMb, heapMaxMb, dGcCount, dGcTime, profStr);
        System.out.println(summary);
        System.out.println("[RGDS CProf] label=" + BENCH_LABEL + " " + cprofStr);
        for (int i = 0; i < TOP_SPIKES; i++) {
            if (spikeFrame[i] >= 0) {
                System.out.printf(Locale.US, "[RGDS Spike] label=%s #%d frame=%d dt=%.2fms %s%n",
                    BENCH_LABEL, i + 1, spikeFrame[i], spikeMs[i], spikeInfo[i]);
            }
        }

        File outFile = new File(BENCH_OUT);
        if (outFile.getParentFile() != null) outFile.getParentFile().mkdirs();
        try (PrintWriter pw = new PrintWriter(new FileWriter(outFile, false))) {
            pw.println(summary);
            pw.println("[RGDS CProf] label=" + BENCH_LABEL + " " + cprofStr);
            for (int i = 0; i < TOP_SPIKES; i++) {
                if (spikeFrame[i] >= 0) {
                    pw.printf(Locale.US, "[RGDS Spike] #%d frame=%d dt=%.2fms %s%n",
                        i + 1, spikeFrame[i], spikeMs[i], spikeInfo[i]);
                }
            }
            pw.println("frame,ms");
            for (int i = 0; i < frameCount; i++) {
                pw.printf(Locale.US, "%d,%.3f%n", i, frameMs[i]);
            }
        }
        mShutdown.invoke(mc);
    }

    private static double percentile(double[] sorted, double q) {
        if (sorted.length == 0) return 0.0;
        int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.floor(sorted.length * q)));
        return sorted[idx];
    }

    private static double tailLowFps(double[] sorted, double startQuantile, double fallbackMs) {
        if (sorted.length == 0) return 0.0;
        int start = Math.min(sorted.length - 1, Math.max(0, (int) Math.floor(sorted.length * startQuantile)));
        double sum = 0.0;
        int cnt = sorted.length - start;
        for (int i = start; i < sorted.length; i++) sum += sorted[i];
        double avgTail = cnt > 0 ? sum / cnt : fallbackMs;
        return avgTail > 0.0 ? 1000.0 / avgTail : 0.0;
    }

    private void saveScreenshot(String path) {
        try {
            int w = Display.getWidth();
            int h = Display.getHeight();
            if (w <= 0 || h <= 0) return;
            ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
            GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) {
                int srcRow = (h - 1 - y) * w * 4;
                for (int x = 0; x < w; x++) {
                    int idx = srcRow + x * 4;
                    int r = buf.get(idx) & 0xFF;
                    int g = buf.get(idx + 1) & 0xFF;
                    int b = buf.get(idx + 2) & 0xFF;
                    img.setRGB(x, y, (r << 16) | (g << 8) | b);
                }
            }
            File out = new File(path);
            if (out.getParentFile() != null) out.getParentFile().mkdirs();
            ImageIO.write(img, "png", out);
            System.out.println("[RGDS Bench] Saved screenshot " + w + "x" + h + " to " + path);
        } catch (Throwable t) {
            System.err.println("[RGDS Bench] Screenshot failed: " + t);
        }
    }

    private void ensureHandles() throws ReflectiveOperationException {
        if (mc != null) return;
        Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
        mc = ChunkVboManager.declMethod(mcClass, "func_71410_x").invoke(null);
        fWorld = ChunkVboManager.declField(mcClass, "field_71441_e");
        fPlayer = ChunkVboManager.declField(mcClass, "field_71439_g");
        fScreen = ChunkVboManager.declField(mcClass, "field_71462_r");
        fSettings = ChunkVboManager.declField(mcClass, "field_71474_y");
        fMcDataDir = ChunkVboManager.declField(mcClass, "field_71412_D");
        fPauseFocus = ChunkVboManager.declField(fSettings.getType(), "field_82881_y");

        Class<?> wsClass = Class.forName("net.minecraft.world.WorldSettings");
        Class<?> gsClass = Class.forName("net.minecraft.client.gui.GuiScreen");
        mLaunchWorld = ChunkVboManager.declMethod(mcClass, "func_71371_a", String.class, String.class, wsClass);
        mShutdown = ChunkVboManager.declMethod(mcClass, "func_71400_g");
        mDisplayScreen = ChunkVboManager.declMethod(mcClass, "func_147108_a", gsClass);
        mGetServer = ChunkVboManager.declMethod(mcClass, "func_71401_C");

        Class<?> entClass = Class.forName("net.minecraft.entity.Entity");
        mSetPosRot = ChunkVboManager.declMethod(entClass, "func_70080_a", double.class, double.class, double.class, float.class, float.class);
        fPosX = ChunkVboManager.declField(entClass, "field_70165_t");
        fPosY = ChunkVboManager.declField(entClass, "field_70163_u");
        fPosZ = ChunkVboManager.declField(entClass, "field_70161_v");
        fPrevPosX = ChunkVboManager.declField(entClass, "field_70169_q");
        fPrevPosY = ChunkVboManager.declField(entClass, "field_70167_r");
        fPrevPosZ = ChunkVboManager.declField(entClass, "field_70166_s");
        fLastX = ChunkVboManager.declField(entClass, "field_70142_S");
        fLastY = ChunkVboManager.declField(entClass, "field_70137_T");
        fLastZ = ChunkVboManager.declField(entClass, "field_70136_U");
        fYaw = ChunkVboManager.declField(entClass, "field_70177_z");
        fPitch = ChunkVboManager.declField(entClass, "field_70125_A");
        fPrevYaw = ChunkVboManager.declField(entClass, "field_70126_B");
        fPrevPitch = ChunkVboManager.declField(entClass, "field_70127_C");

        Class<?> epClass = Class.forName("net.minecraft.entity.player.EntityPlayer");
        fCapabilities = ChunkVboManager.declField(epClass, "field_71075_bZ");
        mSendAbilities = ChunkVboManager.declMethod(epClass, "func_71016_p");
        Class<?> capClass = fCapabilities.getType();
        fAllowFlying = ChunkVboManager.declField(capClass, "field_75101_c");
        fIsFlying = ChunkVboManager.declField(capClass, "field_75100_b");
        fDisableDamage = ChunkVboManager.declField(capClass, "field_75102_a");
    }

    private void ensureServerHandles(Object srv) throws ReflectiveOperationException {
        if (srvHandlesReady) return;
        Class<?> msClass = Class.forName("net.minecraft.server.MinecraftServer");
        fWorldServers = ChunkVboManager.declField(msClass, "field_71305_c");
        mSaveAllChunks = ChunkVboManager.declMethod(msClass, "func_71267_a", boolean.class);

        Class<?> worldClass = Class.forName("net.minecraft.world.World");
        fPlayerEntities = ChunkVboManager.declField(worldClass, "field_73010_i");
        mGetGameRules = ChunkVboManager.declMethod(worldClass, "func_82736_K");
        mSetWorldTime = ChunkVboManager.declMethod(worldClass, "func_72877_b", long.class);
        mGetWorldInfo = ChunkVboManager.declMethod(worldClass, "func_72912_H");
        mGetSpawnPoint = ChunkVboManager.declMethod(worldClass, "func_72861_E");
        mGetTopY = ChunkVboManager.declMethod(worldClass, "func_72825_h", int.class, int.class);

        Class<?> ccClass = Class.forName("net.minecraft.util.ChunkCoordinates");
        fCcX = ChunkVboManager.declField(ccClass, "field_71574_a");
        fCcY = ChunkVboManager.declField(ccClass, "field_71572_b");
        fCcZ = ChunkVboManager.declField(ccClass, "field_71573_c");

        Class<?> blockClass = Class.forName("net.minecraft.block.Block");
        mSetBlock = ChunkVboManager.declMethod(worldClass, "func_147465_d", int.class, int.class, int.class, blockClass, int.class, int.class);
        mBlockFromName = ChunkVboManager.declMethod(blockClass, "func_149684_b", String.class);
        bAir = mBlockFromName.invoke(null, "minecraft:air");
        bStone = mBlockFromName.invoke(null, "minecraft:stone");
        bGlass = mBlockFromName.invoke(null, "minecraft:glass");
        bTorch = mBlockFromName.invoke(null, "minecraft:torch");

        Class<?> grClass = Class.forName("net.minecraft.world.GameRules");
        mSetGameRule = ChunkVboManager.declMethod(grClass, "func_82764_b", String.class, String.class);

        Class<?> wiClass = Class.forName("net.minecraft.world.storage.WorldInfo");
        mSetRaining = ChunkVboManager.declMethod(wiClass, "func_76084_b", boolean.class);
        mSetThundering = ChunkVboManager.declMethod(wiClass, "func_76069_a", boolean.class);

        Class<?> empClass = Class.forName("net.minecraft.entity.player.EntityPlayerMP");
        mSetPosUpdate = ChunkVboManager.declMethod(empClass, "func_70634_a", double.class, double.class, double.class);
        srvHandlesReady = true;
    }
}
