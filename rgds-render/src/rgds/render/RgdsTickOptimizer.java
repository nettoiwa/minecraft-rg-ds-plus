/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Cortex-A55 & Mali-G52 non-terrain CPU/GPU optimizations targeting measured runTick()
 * and lightmap hotspots without altering gameplay mechanics:
 *  - Throttle animated texture atlas glTexSubImage2D ticks (20Hz -> ~6.7Hz default)
 *  - Skip 1000-iteration WorldClient.doVoidFogParticles scan when particles=Minimal (2)
 *  - Throttle 256-entry EntityRenderer.updateLightmap() texture uploads
 */
public final class RgdsTickOptimizer {
    public static final int ANIM_TICK_DIV = Math.max(1, Integer.getInteger("rgds.render.animTickDiv", 3));
    public static final boolean SKIP_VOID_PARTICLES = Boolean.parseBoolean(
        System.getProperty("rgds.render.skipVoidParticles", "true"));
    public static final int LIGHTMAP_DIV = Math.max(1, Integer.getInteger("rgds.render.lightmapDiv", 3));

    private static int animCounter = 0;
    private static int lightmapCounter = 0;
    private static int lightmapWarmFrames = 8;

    private static boolean ready = false;
    private static Object mc;
    private static Field fSettings, fParticles;
    private static Method mTexTick, mVoidParticles;

    private RgdsTickOptimizer() {
    }

    public static void onWorldChange() {
        lightmapWarmFrames = 8;
        lightmapCounter = 0;
        animCounter = 0;
    }

    public static void tickTextures(Object texMgr) {
        ensureHandles();
        if (ANIM_TICK_DIV > 1) {
            if ((animCounter++ % ANIM_TICK_DIV) != 0) {
                return;
            }
        }
        try {
            mTexTick.invoke(texMgr);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static void doVoidFogParticles(Object worldClient, int x, int y, int z) {
        ensureHandles();
        try {
            if (SKIP_VOID_PARTICLES && fParticles.getInt(fSettings.get(mc)) >= 2) {
                return;
            }
            mVoidParticles.invoke(worldClient, Integer.valueOf(x), Integer.valueOf(y), Integer.valueOf(z));
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static boolean shouldUpdateLightmap() {
        if (LIGHTMAP_DIV <= 1) return true;
        if (lightmapWarmFrames > 0) {
            lightmapWarmFrames--;
            return true;
        }
        return (lightmapCounter++ % LIGHTMAP_DIV) == 0;
    }

    private static void ensureHandles() {
        if (ready) return;
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            mc = ChunkVboManager.declMethod(mcClass, "func_71410_x").invoke(null);
            fSettings = ChunkVboManager.declField(mcClass, "field_71474_y");
            fParticles = ChunkVboManager.declField(fSettings.getType(), "field_74362_aa");

            Class<?> tmClass = Class.forName("net.minecraft.client.renderer.texture.TextureManager");
            mTexTick = ChunkVboManager.declMethod(tmClass, "func_110550_d");

            Class<?> wcClass = Class.forName("net.minecraft.client.multiplayer.WorldClient");
            mVoidParticles = ChunkVboManager.declMethod(wcClass, "func_73029_E", int.class, int.class, int.class);
            ready = true;
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("RGDS TickOptimizer failed to bind SRG handles", e);
        }
    }
}
