/* SPDX-License-Identifier: MIT */
package rgds.controls;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraftforge.client.GuiIngameForge;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import org.lwjgl.opengl.GL11;

final class HudLayout {
    private static final int XP_BAR_Y = 3;
    private static final int STATUS_ROW_Y = 11;
    private static final int SUB_ROW_Y = 22;

    private final Object minecraft;
    private final Field playerField, fontField, resField;
    private final Field expField, expLevelField;
    private final Method xpBarCap, getTextureManager, bindTexture;
    private final Method drawString, getStringWidth;
    private final Method resWidth, resHeight;
    private final Object iconsTexture;

    private boolean pushed;

    HudLayout(Object minecraft) throws ReflectiveOperationException {
        this.minecraft = minecraft;
        Class<?> mc = minecraft.getClass();
        playerField = MinecraftPanel.field(mc, "field_71439_g", "thePlayer");
        fontField = MinecraftPanel.field(mc, "field_71466_p", "fontRenderer");
        getTextureManager = MinecraftPanel.method(mc, "func_110434_K", "getTextureManager");
        Class<?> texMgr = getTextureManager.getReturnType();
        Class<?> resLoc = Class.forName("net.minecraft.util.ResourceLocation");
        bindTexture = MinecraftPanel.method(texMgr, "func_110577_a", "bindTexture", resLoc);

        Class<?> player = Class.forName("net.minecraft.entity.player.EntityPlayer");
        expField = MinecraftPanel.field(player, "field_71106_cc", "experience");
        expLevelField = MinecraftPanel.field(player, "field_71068_ca", "experienceLevel");
        xpBarCap = MinecraftPanel.method(player, "func_71050_bK", "xpBarCap");

        Class<?> font = fontField.getType();
        drawString = MinecraftPanel.method(font, "func_78276_b", "drawString",
                                           String.class, int.class, int.class, int.class);
        getStringWidth = MinecraftPanel.method(font, "func_78256_a", "getStringWidth", String.class);

        Class<?> gui = Class.forName("net.minecraft.client.gui.Gui");
        iconsTexture = MinecraftPanel.field(gui, "field_110324_m", "icons").get(null);

        Class<?> resType = Class.forName("net.minecraft.client.gui.ScaledResolution");
        resWidth = MinecraftPanel.method(resType, "func_78326_a", "getScaledWidth");
        resHeight = MinecraftPanel.method(resType, "func_78328_b", "getScaledHeight");
        resField = RenderGameOverlayEvent.class.getField("resolution");
    }

    void pre(RenderGameOverlayEvent.Pre event) {
        pushed = false;
        RenderGameOverlayEvent.ElementType type = event.type;
        if (type == RenderGameOverlayEvent.ElementType.HOTBAR) {
            event.setCanceled(true);
            return;
        }
        int width, height;
        try {
            Object res = resField.get(event);
            width = (Integer) resWidth.invoke(res);
            height = (Integer) resHeight.invoke(res);
        } catch (ReflectiveOperationException ignored) {
            return;
        }
        if (type == RenderGameOverlayEvent.ElementType.EXPERIENCE) {
            event.setCanceled(true);
            try {
                drawTopExperience(width);
            } catch (ReflectiveOperationException ignored) {
            }
            return;
        }
        float dy = 0.0F;
        boolean shift = false;
        if (type == RenderGameOverlayEvent.ElementType.HEALTH) {
            dy = STATUS_ROW_Y - (height - GuiIngameForge.left_height);
            shift = true;
        } else if (type == RenderGameOverlayEvent.ElementType.ARMOR) {
            dy = SUB_ROW_Y - (height - GuiIngameForge.left_height);
            shift = true;
        } else if (type == RenderGameOverlayEvent.ElementType.FOOD) {
            dy = STATUS_ROW_Y - (height - GuiIngameForge.right_height);
            shift = true;
        } else if (type == RenderGameOverlayEvent.ElementType.AIR ||
                   type == RenderGameOverlayEvent.ElementType.HEALTHMOUNT) {
            dy = SUB_ROW_Y - (height - GuiIngameForge.right_height);
            shift = true;
        } else if (type == RenderGameOverlayEvent.ElementType.JUMPBAR) {
            dy = XP_BAR_Y - (height - 29);
            shift = true;
        } else if (type == RenderGameOverlayEvent.ElementType.BOSSHEALTH) {
            dy = SUB_ROW_Y;
            shift = true;
        } else if (type == RenderGameOverlayEvent.ElementType.DEBUG) {
            dy = SUB_ROW_Y + 11;
            shift = true;
        }
        if (shift) {
            GL11.glPushMatrix();
            GL11.glTranslatef(0.0F, dy, 0.0F);
            pushed = true;
        }
    }

    void post() {
        if (pushed) {
            GL11.glPopMatrix();
            pushed = false;
        }
    }

    private void drawTopExperience(int width) throws ReflectiveOperationException {
        Object player = playerField.get(minecraft);
        if (player == null)
            return;
        int cap = (Integer) xpBarCap.invoke(player);
        int left = width / 2 - 91;

        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glDisable(GL11.GL_BLEND);
        Object texMgr = getTextureManager.invoke(minecraft);
        bindTexture.invoke(texMgr, iconsTexture);

        if (cap > 0) {
            float exp = expField.getFloat(player);
            int filled = (int) (exp * 183.0F);
            drawTexturedQuad(left, XP_BAR_Y, 0, 64, 182, 5);
            if (filled > 0) {
                if (filled > 182)
                    filled = 182;
                drawTexturedQuad(left, XP_BAR_Y, 0, 69, filled, 5);
            }
        }

        int level = expLevelField.getInt(player);
        if (level > 0) {
            Object font = fontField.get(minecraft);
            String text = Integer.toString(level);
            int textW = (Integer) getStringWidth.invoke(font, text);
            int x = (width - textW) / 2;
            int y = STATUS_ROW_Y;
            drawString.invoke(font, text, x + 1, y, 0);
            drawString.invoke(font, text, x - 1, y, 0);
            drawString.invoke(font, text, x, y + 1, 0);
            drawString.invoke(font, text, x, y - 1, 0);
            drawString.invoke(font, text, x, y, 0x80FF20);
        }
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static void drawTexturedQuad(int x, int y, int u, int v, int w, int h) {
        float f = 1.0F / 256.0F;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u * f, (v + h) * f);
        GL11.glVertex3f(x, y + h, 0.0F);
        GL11.glTexCoord2f((u + w) * f, (v + h) * f);
        GL11.glVertex3f(x + w, y + h, 0.0F);
        GL11.glTexCoord2f((u + w) * f, v * f);
        GL11.glVertex3f(x + w, y, 0.0F);
        GL11.glTexCoord2f(u * f, v * f);
        GL11.glVertex3f(x, y, 0.0F);
        GL11.glEnd();
    }
}
