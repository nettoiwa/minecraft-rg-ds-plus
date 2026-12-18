/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.util.Locale;

/**
 * Lightweight per-phase nanosecond profiler active only when RgdsBenchmark is running.
 * All instrumentation in transformed classes is guarded by ENABLED so production gameplay
 * has zero profiling overhead.
 */
public final class RgdsProfiler {
    public static final boolean ENABLED = RgdsBenchmark.isEnabled();

    private static long accTick, accUpd, accP0, accP1, accEnt, accPart, accHud, accSwap;
    private static long fTick, fUpd, fP0, fP1, fEnt, fPart, fHud, fSwap;
    private static long stTick, stUpd, stPass, stEnt, stPart, stHud, stSwap;
    private static int curPass;

    private RgdsProfiler() {
    }

    public static void reset() {
        accTick = accUpd = accP0 = accP1 = accEnt = accPart = accHud = accSwap = 0L;
        resetFrame();
    }

    public static void resetFrame() {
        fTick = fUpd = fP0 = fP1 = fEnt = fPart = fHud = fSwap = 0L;
    }

    public static void beginTick() { stTick = System.nanoTime(); }
    public static void endTick() { long dt = System.nanoTime() - stTick; accTick += dt; fTick += dt; }

    public static void beginChunkUpd() { stUpd = System.nanoTime(); }
    public static void endChunkUpd() { long dt = System.nanoTime() - stUpd; accUpd += dt; fUpd += dt; }

    public static void beginChunkPass(int pass) {
        curPass = pass;
        stPass = System.nanoTime();
    }

    public static void endChunkPass() {
        long dt = System.nanoTime() - stPass;
        if (curPass == 0) { accP0 += dt; fP0 += dt; }
        else { accP1 += dt; fP1 += dt; }
    }

    public static void beginEntities() { stEnt = System.nanoTime(); }
    public static void endEntities() { long dt = System.nanoTime() - stEnt; accEnt += dt; fEnt += dt; }

    public static void beginParticles() { stPart = System.nanoTime(); }
    public static void endParticles() { long dt = System.nanoTime() - stPart; accPart += dt; fPart += dt; }

    public static void beginHud() { stHud = System.nanoTime(); }
    public static void endHud() { long dt = System.nanoTime() - stHud; accHud += dt; fHud += dt; }

    public static void beginSwap() { stSwap = System.nanoTime(); }
    public static void endSwap() { long dt = System.nanoTime() - stSwap; accSwap += dt; fSwap += dt; }

    public static String formatFrameBreakdown() {
        return String.format(Locale.US,
            "tick=%.1f upd=%.1f p0=%.1f p1=%.1f ent=%.1f hud=%.1f swap=%.1f cliFill=%d(%.1fms) mesh=%d(max=%.1f,tess=%.1f,glList=%.1f) srvMax=%.1f",
            fTick / 1e6, fUpd / 1e6, fP0 / 1e6, fP1 / 1e6, fEnt / 1e6, fHud / 1e6, fSwap / 1e6,
            RgdsChunkProfiler.getFrameCliFillCount(), RgdsChunkProfiler.getFrameCliFillMs(),
            RgdsChunkProfiler.getFrameMeshCount(), RgdsChunkProfiler.getFrameMeshMaxMs(),
            RgdsChunkProfiler.getFrameMeshTessMs(), RgdsChunkProfiler.getFrameMeshGlListMs(),
            RgdsChunkProfiler.getFrameSrvMaxMs());
    }

    public static String formatAverages(int frames) {
        if (!ENABLED || frames <= 0) return "";
        double inv = 1.0 / (frames * 1_000_000.0);
        return String.format(Locale.US,
            "prof[tick=%.2f upd=%.2f p0=%.2f p1=%.2f ent=%.2f pt=%.2f hud=%.2f swap=%.2f]",
            accTick * inv, accUpd * inv, accP0 * inv, accP1 * inv,
            accEnt * inv, accPart * inv, accHud * inv, accSwap * inv);
    }
}
