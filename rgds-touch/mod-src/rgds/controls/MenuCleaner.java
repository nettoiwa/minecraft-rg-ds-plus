/* SPDX-License-Identifier: MIT */
package rgds.controls;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

/**
 * Cleans up and reflows Minecraft 1.7.10 menus for Anbernic RG DS Plus:
 * - Main Menu: removes "Minecraft Realms" (id=14) and expands "Mods" (id=6) to full 200px width.
 * - Options: removes "Super Secret Settings" (id=8675309), "Broadcast Settings" (id=107),
 *   "Snooper Settings" (id=104), disables snooper permanently, and reflows remaining buttons
 *   into a compact 2-column grid with no empty gaps.
 * - Video Settings: replaces optionsRowList directly (avoiding GuiVideoSettings.initGui's
 *   non-FBO length-1 branch crash) with only Render Distance (2..4), Max Framerate (10..60),
 *   View Bobbing, Brightness (Gamma), and VSync.
 */
final class MenuCleaner {
    private static final String[] ALLOWED_VIDEO_OPTIONS = {
        "options.renderDistance",
        "options.framerateLimit",
        "options.viewBobbing",
        "options.gamma",
        "options.vsync"
    };

    private final Object minecraft;
    private final Class<?> mainMenuClass, optionsClass, videoSettingsClass, controlsClass;
    private final Class<?> listExtClass, guiSlotClass;
    private final Field settingsField;
    private final Field screenWidthField, screenHeightField;
    private final Field buttonIdField, buttonTextField;
    private final Field buttonXField, buttonYField, buttonWField;
    private final Field snooperEnabledField, renderDistField, fpsLimitField;
    private final Field videoRowListField, slotTopField, slotBottomField;
    private final Constructor<?> rowListCtor;
    private final Object filteredVideoOptions;

    MenuCleaner(Object minecraft) throws ReflectiveOperationException {
        this.minecraft = minecraft;
        Class<?> mc = minecraft.getClass();
        mainMenuClass = Class.forName("net.minecraft.client.gui.GuiMainMenu");
        optionsClass = Class.forName("net.minecraft.client.gui.GuiOptions");
        videoSettingsClass = Class.forName("net.minecraft.client.gui.GuiVideoSettings");
        controlsClass = Class.forName("net.minecraft.client.gui.GuiControls");
        Class<?> screenClass = Class.forName("net.minecraft.client.gui.GuiScreen");
        Class<?> buttonClass = Class.forName("net.minecraft.client.gui.GuiButton");
        Class<?> settingsClass = Class.forName("net.minecraft.client.settings.GameSettings");
        Class<?> gsOptionClass = Class.forName("net.minecraft.client.settings.GameSettings$Options");
        Class<?> rowListClass = Class.forName("net.minecraft.client.gui.GuiOptionsRowList");
        listExtClass = Class.forName("net.minecraft.client.gui.GuiListExtended");
        guiSlotClass = Class.forName("net.minecraft.client.gui.GuiSlot");

        settingsField = MinecraftPanel.field(mc, "field_71474_y", "gameSettings");
        screenWidthField = MinecraftPanel.field(screenClass, "field_146294_l", "width");
        screenHeightField = MinecraftPanel.field(screenClass, "field_146295_m", "height");
        buttonIdField = MinecraftPanel.field(buttonClass, "field_146127_k", "id");
        buttonTextField = MinecraftPanel.field(buttonClass, "field_146126_j", "displayString");
        buttonXField = MinecraftPanel.field(buttonClass, "field_146128_h", "xPosition");
        buttonYField = MinecraftPanel.field(buttonClass, "field_146129_i", "yPosition");
        buttonWField = MinecraftPanel.field(buttonClass, "field_146120_f", "width");
        slotTopField = findFieldOptional(guiSlotClass, "field_148153_b", "top");
        slotBottomField = findFieldOptional(guiSlotClass, "field_148154_c", "bottom");

        snooperEnabledField = findFieldOptional(settingsClass, "field_74355_t", "snooperEnabled");
        renderDistField = findFieldOptional(settingsClass, "field_151451_c", "renderDistanceChunks");
        fpsLimitField = findFieldOptional(settingsClass, "field_74350_i", "limitFramerate");

        Field rlField = null;
        for (Field f : videoSettingsClass.getDeclaredFields()) {
            if (listExtClass.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                rlField = f;
                break;
            }
        }
        videoRowListField = rlField;
        Object optionArray = buildFilteredVideoOptions(gsOptionClass);
        filteredVideoOptions = optionArray;
        rowListCtor = (optionArray != null)
            ? rowListClass.getConstructor(mc, int.class, int.class, int.class, int.class, int.class, optionArray.getClass())
            : null;

        enforceSettings();
    }

    private static Field findFieldOptional(Class<?> cls, String srg, String mcp) {
        try {
            return MinecraftPanel.field(cls, srg, mcp);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static Object buildFilteredVideoOptions(Class<?> gsOptionClass) {
        try {
            Method getEnumString = MinecraftPanel.method(gsOptionClass, "func_74378_d", "getEnumString");
            Method setValueMax = MinecraftPanel.method(gsOptionClass, "func_148263_a", "setValueMax", float.class);
            Object[] values = (Object[]) gsOptionClass.getMethod("values").invoke(null);
            Object filtered = Array.newInstance(gsOptionClass, ALLOWED_VIDEO_OPTIONS.length);
            int idx = 0;
            for (String key : ALLOWED_VIDEO_OPTIONS) {
                for (Object opt : values) {
                    String name = (String) getEnumString.invoke(opt);
                    if (key.equals(name)) {
                        if ("options.renderDistance".equals(key)) {
                            setValueMax.invoke(opt, 4.0F);
                        } else if ("options.framerateLimit".equals(key)) {
                            // 64.0F with step 10.0F snaps max slider position cleanly to 60 fps
                            // without triggering vanilla's "f == valueMax -> Unlimited" branch.
                            setValueMax.invoke(opt, 64.0F);
                        }
                        Array.set(filtered, idx++, opt);
                        break;
                    }
                }
            }
            if (idx != ALLOWED_VIDEO_OPTIONS.length) {
                System.err.println("[RGDS Controls] MenuCleaner: matched only " + idx + "/"
                    + ALLOWED_VIDEO_OPTIONS.length + " video options");
                return null;
            }
            System.out.println("[RGDS Controls] MenuCleaner: video options ready (RD 2..4, FPS <=60)");
            return filtered;
        } catch (Throwable t) {
            System.err.println("[RGDS Controls] MenuCleaner buildFilteredVideoOptions failed: " + t);
            return null;
        }
    }

    void enforceSettings() {
        try {
            Object gs = settingsField.get(minecraft);
            if (gs == null) return;
            if (snooperEnabledField != null) {
                snooperEnabledField.setBoolean(gs, false);
            }
            if (renderDistField != null) {
                int rd = renderDistField.getInt(gs);
                if (rd < 2) renderDistField.setInt(gs, 2);
                else if (rd > 4) renderDistField.setInt(gs, 4);
            }
            if (fpsLimitField != null) {
                int fps = fpsLimitField.getInt(gs);
                if (fps > 60) fpsLimitField.setInt(gs, 60);
            }
        } catch (Throwable ignored) {
        }
    }

    void cleanScreen(Object screen, List<?> buttons) {
        if (screen == null) return;
        enforceSettings();
        try {
            int w = screenWidthField.getInt(screen);
            int h = screenHeightField.getInt(screen);
            if (mainMenuClass.isInstance(screen) && buttons != null) {
                cleanMainMenu(buttons, w);
            } else if (optionsClass.isInstance(screen) && buttons != null) {
                cleanOptionsMenu(buttons, w, h);
            } else if (controlsClass.isInstance(screen) && buttons != null) {
                cleanControlsMenu(screen, buttons, w, h);
            } else if (videoSettingsClass.isInstance(screen) && videoRowListField != null
                    && filteredVideoOptions != null && rowListCtor != null) {
                Object newList = rowListCtor.newInstance(
                    minecraft, w, h, 32, h - 32, 25, filteredVideoOptions);
                videoRowListField.set(screen, newList);
            }
        } catch (Throwable t) {
            System.err.println("[RGDS Controls] MenuCleaner cleanScreen failed: " + t);
        }
    }

    private void cleanControlsMenu(Object screen, List<?> buttons, int w, int h) throws ReflectiveOperationException {
        Object sensBtn = null;
        Object doneBtn = null;
        Iterator<?> it = buttons.iterator();
        while (it.hasNext()) {
            Object btn = it.next();
            int id = buttonIdField.getInt(btn);
            String text = String.valueOf(buttonTextField.get(btn)).toLowerCase();
            if (id == 200) {
                doneBtn = btn;
            } else if (text.contains("sensitivity")
                    || btn.getClass().getSimpleName().contains("Slider")) {
                sensBtn = btn;
            } else {
                it.remove();
            }
        }
        if (sensBtn != null) {
            buttonXField.setInt(sensBtn, w / 2 - 100);
            buttonYField.setInt(sensBtn, h / 2 - 22);
            buttonWField.setInt(sensBtn, 200);
        }
        if (doneBtn != null) {
            buttonXField.setInt(doneBtn, w / 2 - 100);
            buttonYField.setInt(doneBtn, h / 2 + 14);
            buttonWField.setInt(doneBtn, 200);
        }
        // Empty and collapse the PC keybinding list so only clean dirt + Sensitivity + Done remain
        for (Field f : controlsClass.getDeclaredFields()) {
            if (listExtClass.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                Object kbList = f.get(screen);
                if (kbList != null) {
                    for (Field lf : kbList.getClass().getDeclaredFields()) {
                        if (lf.getType().isArray()) {
                            lf.setAccessible(true);
                            lf.set(kbList, Array.newInstance(lf.getType().getComponentType(), 0));
                        }
                    }
                    // Place off-screen with non-zero height (bottom - top > 0 avoids GuiSlot / by zero!)
                    if (slotTopField != null) slotTopField.setInt(kbList, h + 100);
                    if (slotBottomField != null) slotBottomField.setInt(kbList, h + 200);
                }
                break;
            }
        }
    }

    private void cleanMainMenu(List<?> buttons, int w) throws ReflectiveOperationException {
        boolean removedRealms = false;
        Object modsBtn = null;
        Iterator<?> it = buttons.iterator();
        while (it.hasNext()) {
            Object btn = it.next();
            int id = buttonIdField.getInt(btn);
            String text = String.valueOf(buttonTextField.get(btn)).toLowerCase();
            if (id == 14 || text.contains("realms")) {
                it.remove();
                removedRealms = true;
            } else if (id == 6 || "mods".equals(text)) {
                modsBtn = btn;
            }
        }
        // Expand "Mods" button to full 200px width so no half-row gap remains where Realms was
        if (removedRealms && modsBtn != null) {
            buttonXField.setInt(modsBtn, w / 2 - 100);
            buttonWField.setInt(modsBtn, 200);
        }
    }

    private void cleanOptionsMenu(List<?> buttons, int w, int h) throws ReflectiveOperationException {
        Object doneBtn = null;
        final List<Object> gridBtns = new ArrayList<Object>();
        int topRowCutoff = h / 6 + 20;

        Iterator<?> it = buttons.iterator();
        while (it.hasNext()) {
            Object btn = it.next();
            int id = buttonIdField.getInt(btn);
            String text = String.valueOf(buttonTextField.get(btn)).toLowerCase();
            if (id == 104 || id == 107 || id == 8675309
                    || text.contains("snooper")
                    || text.contains("broadcast")
                    || text.contains("super secret")) {
                it.remove();
                continue;
            }
            if (id == 200) {
                doneBtn = btn;
            } else if (buttonYField.getInt(btn) >= topRowCutoff) {
                gridBtns.add(btn);
            }
        }

        // Preserve original top-to-bottom, left-to-right reading order
        Collections.sort(gridBtns, new Comparator<Object>() {
            @Override
            public int compare(Object a, Object b) {
                try {
                    int ya = buttonYField.getInt(a), yb = buttonYField.getInt(b);
                    if (ya != yb) return ya - yb;
                    return buttonXField.getInt(a) - buttonXField.getInt(b);
                } catch (ReflectiveOperationException e) {
                    return 0;
                }
            }
        });

        // Reflow remaining lower buttons tightly into a 2-column grid (no gaps)
        int leftX = w / 2 - 155;
        int rightX = w / 2 + 5;
        int startY = h / 6 + 42;
        int lastRowY = startY;
        for (int i = 0; i < gridBtns.size(); i++) {
            Object btn = gridBtns.get(i);
            int row = i / 2;
            int col = i % 2;
            int bx = (col == 0) ? leftX : rightX;
            int by = startY + row * 24;
            // If last button is alone on its row, center it cleanly
            if (i == gridBtns.size() - 1 && col == 0) {
                bx = w / 2 - 75;
            }
            buttonXField.setInt(btn, bx);
            buttonYField.setInt(btn, by);
            buttonWField.setInt(btn, 150);
            lastRowY = by;
        }
        if (doneBtn != null) {
            buttonXField.setInt(doneBtn, w / 2 - 100);
            buttonYField.setInt(doneBtn, Math.min(h - 27, lastRowY + 34));
            buttonWField.setInt(doneBtn, 200);
        }
    }
}
