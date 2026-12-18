/* SPDX-License-Identifier: MIT */
package rgds.render;

import org.lwjgl.opengl.GL11;

/** Caches high-frequency fog GL state within each frame to skip redundant GL4ES calls. */
public final class GlStateCache {
    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("rgds.render.stateCache", "true"));

    private static int fogMode = -1;
    private static int fogHint = -1;
    private static float fogDensity = Float.NaN;
    private static float fogStart = Float.NaN;
    private static float fogEnd = Float.NaN;

    private static int liveFogMode = GL11.GL_LINEAR;
    private static float liveFogDensity = 0.01f;
    private static float liveFogStart = 0.0f;
    private static float liveFogEnd = 96.0f;

    private GlStateCache() {
    }

    public static int getLiveFogMode() { return liveFogMode; }
    public static float getLiveFogDensity() { return liveFogDensity; }
    public static float getLiveFogStart() { return liveFogStart; }
    public static float getLiveFogEnd() { return liveFogEnd; }

    public static void invalidate() {
        fogMode = -1;
        fogHint = -1;
        fogDensity = Float.NaN;
        fogStart = Float.NaN;
        fogEnd = Float.NaN;
    }

    public static void glFogi(int pname, int param) {
        if (pname == GL11.GL_FOG_MODE) {
            liveFogMode = param;
        }
        if (!ENABLED) {
            GL11.glFogi(pname, param);
            return;
        }
        if (pname == GL11.GL_FOG_MODE) {
            if (fogMode == param) return;
            fogMode = param;
        } else if (pname == 34138 /* GL_FOG_DISTANCE_MODE_NV */) {
            if (fogHint == param) return;
            fogHint = param;
        }
        GL11.glFogi(pname, param);
    }

    public static void glFogf(int pname, float param) {
        if (pname == GL11.GL_FOG_DENSITY) liveFogDensity = param;
        else if (pname == GL11.GL_FOG_START) liveFogStart = param;
        else if (pname == GL11.GL_FOG_END) liveFogEnd = param;

        if (!ENABLED) {
            GL11.glFogf(pname, param);
            return;
        }
        if (pname == GL11.GL_FOG_DENSITY) {
            if (Float.floatToRawIntBits(fogDensity) == Float.floatToRawIntBits(param)) return;
            fogDensity = param;
        } else if (pname == GL11.GL_FOG_START) {
            if (Float.floatToRawIntBits(fogStart) == Float.floatToRawIntBits(param)) return;
            fogStart = param;
        } else if (pname == GL11.GL_FOG_END) {
            if (Float.floatToRawIntBits(fogEnd) == Float.floatToRawIntBits(param)) return;
            fogEnd = param;
        }
        GL11.glFogf(pname, param);
    }
}
