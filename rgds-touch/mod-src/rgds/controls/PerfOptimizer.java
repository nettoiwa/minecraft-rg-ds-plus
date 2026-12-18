/* SPDX-License-Identifier: MIT */
package rgds.controls;

import java.lang.reflect.Field;
import java.util.List;

final class PerfOptimizer {
    private static final int MAX_PARTICLES_PER_LAYER = 160;
    private final Object minecraft;
    private final Field effectRendererField;
    private final Field fxLayersField;
    private int tickCounter;

    PerfOptimizer(Object minecraft) throws ReflectiveOperationException {
        this.minecraft = minecraft;
        Class<?> mc = minecraft.getClass();
        effectRendererField = MinecraftPanel.field(mc, "field_71452_i", "effectRenderer");
        Class<?> er = effectRendererField.getType();
        fxLayersField = declaredField(er, "field_78876_b", "fxLayers");
    }

    void tick() {
        if (++tickCounter < 10)
            return;
        tickCounter = 0;
        try {
            Object er = effectRendererField.get(minecraft);
            if (er == null)
                return;
            List<?>[] layers = (List<?>[]) fxLayersField.get(er);
            if (layers == null)
                return;
            for (List<?> layer : layers) {
                if (layer != null && layer.size() > MAX_PARTICLES_PER_LAYER) {
                    int excess = layer.size() - MAX_PARTICLES_PER_LAYER;
                    layer.subList(0, excess).clear();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    static Field declaredField(Class<?> type, String srg, String mcp) throws NoSuchFieldException {
        for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(srg);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
            try {
                Field f = cur.getDeclaredField(mcp);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + mcp);
    }
}
