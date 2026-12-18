/* SPDX-License-Identifier: MIT */
package rgds.render;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.lang.reflect.Field;

@Mod(modid = "rgdsrender", name = "RGDS Render", version = "1.0.0",
     acceptedMinecraftVersions = "[1.7.10]", acceptableRemoteVersions = "*")
public final class RgdsRenderMod {
    private Object mc;
    private Field fWorld;
    private Object lastWorld;

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (!event.getSide().isClient()) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        if (RgdsBenchmark.isEnabled()) {
            RgdsBenchmark bench = new RgdsBenchmark();
            FMLCommonHandler.instance().bus().register(bench);
        }
        System.out.println("[RGDS Render] Initialized: vbo=" + ChunkVboManager.VBO_ENABLED
                           + " native=" + RgdsNative.isLoaded()
                           + " fogCull=" + ChunkVboManager.FOG_CULL
                           + " directSwap=" + ChunkVboManager.DIRECT_SWAP
                           + " slicedMesh=" + RgdsMeshBuilder.ENABLED
                           + " fastLight=" + RgdsLightEngine.ENABLED
                           + " serverPacer=" + RgdsServerChunkPacer.ENABLED
                           + " prefetch=" + RgdsServerChunkPacer.PREFETCH
                           + " nativeNoise=" + RgdsWorldGen.NATIVE_NOISE
                           + " reuseGenBuf=" + RgdsWorldGen.REUSE_GEN_BUFFERS
                           + " fastIo=" + RgdsWorldGen.FAST_IO
                           + " lazyPkt=" + RgdsWorldGen.LAZY_PACKET_COMPRESS
                           + " budgetMs=" + (RgdsChunkScheduler.BUDGET_NS / 1_000_000.0));
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            GlStateCache.invalidate();
            ChunkVboManager.beginFrame();
            checkWorldUnload();
        }
    }

    private void checkWorldUnload() {
        try {
            if (mc == null) {
                Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
                mc = ChunkVboManager.declMethod(mcClass, "func_71410_x").invoke(null);
                fWorld = ChunkVboManager.declField(mcClass, "field_71441_e");
            }
            Object w = fWorld.get(mc);
            if (w != lastWorld) {
                if (lastWorld != null) {
                    ChunkVboManager.releaseAll();
                    RgdsServerChunkPacer.clearAll();
                }
                RgdsTickOptimizer.onWorldChange();
                lastWorld = w;
            }
        } catch (Throwable ignored) {
        }
    }
}
