/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Lightweight distance and cap culling for entities, tile entities, and particles
 * tuned for 6-chunk render distance on 1024x768 portable display.
 */
public final class RgdsCuller {
    public static final double ENTITY_DIST_SQ;
    public static final double TE_DIST_SQ;
    public static final double SHADOW_DIST_SQ;
    public static final double PARTICLE_DIST_SQ;
    public static final int MAX_PARTICLES_PER_LAYER = Integer.getInteger("rgds.render.particleCap", 160);

    static {
        double ed = Double.parseDouble(System.getProperty("rgds.render.entityCullDist", "48"));
        ENTITY_DIST_SQ = ed * ed;
        double td = Double.parseDouble(System.getProperty("rgds.render.teCullDist", "48"));
        TE_DIST_SQ = td * td;
        double sd = Double.parseDouble(System.getProperty("rgds.render.shadowDist", "18"));
        SHADOW_DIST_SQ = sd * sd;
        double pd = Double.parseDouble(System.getProperty("rgds.render.particleDist", "24"));
        PARTICLE_DIST_SQ = pd * pd;
    }

    private static boolean ready = false;
    private static Object mc;
    private static Field fViewEntity;
    private static Field fPosX, fPosY, fPosZ;
    private static Field fTeX, fTeY, fTeZ;
    private static Class<?> cPlayer, cDragon;
    private static Field fIgnoreFrustum;
    private static Method mRenderEntity, mRenderTileEntity, mParticleLayer;

    private RgdsCuller() {
    }

    public static boolean shouldRenderEntity(Object entity) {
        if (ENTITY_DIST_SQ <= 0.0 || entity == null) return true;
        ensureHandles();
        try {
            if (!cPlayer.isInstance(entity) && !cDragon.isInstance(entity)
                && !fIgnoreFrustum.getBoolean(entity)) {
                Object view = fViewEntity.get(mc);
                if (view != null && view != entity) {
                    double dx = fPosX.getDouble(entity) - fPosX.getDouble(view);
                    double dy = fPosY.getDouble(entity) - fPosY.getDouble(view);
                    double dz = fPosZ.getDouble(entity) - fPosZ.getDouble(view);
                    if (dx * dx + dy * dy + dz * dz > ENTITY_DIST_SQ) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean shouldRenderTileEntity(Object te) {
        if (TE_DIST_SQ <= 0.0 || te == null) return true;
        ensureHandles();
        try {
            Object view = fViewEntity.get(mc);
            if (view != null) {
                double dx = (fTeX.getInt(te) + 0.5) - fPosX.getDouble(view);
                double dy = (fTeY.getInt(te) + 0.5) - fPosY.getDouble(view);
                double dz = (fTeZ.getInt(te) + 0.5) - fPosZ.getDouble(view);
                if (dx * dx + dy * dy + dz * dz > TE_DIST_SQ) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean shouldRenderShadow(double x, double y, double z) {
        return SHADOW_DIST_SQ <= 0.0 || (x * x + y * y + z * z) <= SHADOW_DIST_SQ;
    }

    public static boolean renderEntityIfInRange(Object renderManager, Object entity, float partialTicks) {
        ensureHandles();
        try {
            if (ENTITY_DIST_SQ > 0.0 && entity != null && !cPlayer.isInstance(entity) && !cDragon.isInstance(entity)
                && !fIgnoreFrustum.getBoolean(entity)) {
                Object view = fViewEntity.get(mc);
                if (view != null && view != entity) {
                    double dx = fPosX.getDouble(entity) - fPosX.getDouble(view);
                    double dy = fPosY.getDouble(entity) - fPosY.getDouble(view);
                    double dz = fPosZ.getDouble(entity) - fPosZ.getDouble(view);
                    if (dx * dx + dy * dy + dz * dz > ENTITY_DIST_SQ) {
                        return false;
                    }
                }
            }
            return (Boolean) mRenderEntity.invoke(renderManager, entity, partialTicks);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static void renderTileEntityIfInRange(Object dispatcher, Object te, float partialTicks) {
        ensureHandles();
        try {
            if (TE_DIST_SQ > 0.0 && te != null) {
                Object view = fViewEntity.get(mc);
                if (view != null) {
                    double dx = (fTeX.getInt(te) + 0.5) - fPosX.getDouble(view);
                    double dy = (fTeY.getInt(te) + 0.5) - fPosY.getDouble(view);
                    double dz = (fTeZ.getInt(te) + 0.5) - fPosZ.getDouble(view);
                    if (dx * dx + dy * dy + dz * dz > TE_DIST_SQ) {
                        return;
                    }
                }
            }
            mRenderTileEntity.invoke(dispatcher, te, partialTicks);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    @SuppressWarnings("rawtypes")
    public static boolean shouldAddParticle(Object fx, List[] layers) {
        ensureHandles();
        try {
            if (fx == null) return false;
            int layer = (Integer) mParticleLayer.invoke(fx);
            if (layer >= 0 && layer < layers.length && layers[layer].size() >= MAX_PARTICLES_PER_LAYER) {
                return false;
            }
            Object view = fViewEntity.get(mc);
            if (view != null && PARTICLE_DIST_SQ > 0.0) {
                double dx = fPosX.getDouble(fx) - fPosX.getDouble(view);
                double dy = fPosY.getDouble(fx) - fPosY.getDouble(view);
                double dz = fPosZ.getDouble(fx) - fPosZ.getDouble(view);
                if (dx * dx + dy * dy + dz * dz > PARTICLE_DIST_SQ) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void ensureHandles() {
        if (ready) {
            return;
        }
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            mc = ChunkVboManager.declMethod(mcClass, "func_71410_x").invoke(null);
            fViewEntity = ChunkVboManager.declField(mcClass, "field_71451_h");

            Class<?> entClass = Class.forName("net.minecraft.entity.Entity");
            fPosX = ChunkVboManager.declField(entClass, "field_70165_t");
            fPosY = ChunkVboManager.declField(entClass, "field_70163_u");
            fPosZ = ChunkVboManager.declField(entClass, "field_70161_v");
            fIgnoreFrustum = ChunkVboManager.declField(entClass, "field_70158_ak");

            cPlayer = Class.forName("net.minecraft.entity.player.EntityPlayer");
            cDragon = Class.forName("net.minecraft.entity.boss.EntityDragon");

            Class<?> teClass = Class.forName("net.minecraft.tileentity.TileEntity");
            fTeX = ChunkVboManager.declField(teClass, "field_145851_c");
            fTeY = ChunkVboManager.declField(teClass, "field_145848_d");
            fTeZ = ChunkVboManager.declField(teClass, "field_145849_e");

            Class<?> rmClass = Class.forName("net.minecraft.client.renderer.entity.RenderManager");
            mRenderEntity = ChunkVboManager.declMethod(rmClass, "func_147937_a", entClass, float.class);

            Class<?> tdClass = Class.forName("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher");
            mRenderTileEntity = ChunkVboManager.declMethod(tdClass, "func_147544_a", teClass, float.class);

            Class<?> fxClass = Class.forName("net.minecraft.client.particle.EntityFX");
            mParticleLayer = ChunkVboManager.declMethod(fxClass, "func_70537_b");

            ready = true;
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("RGDS Culler failed to bind SRG handles", e);
        }
    }
}
