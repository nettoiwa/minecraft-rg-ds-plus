/* SPDX-License-Identifier: MIT */
package rgds.controls;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

final class MinecraftPanel {
    private final Class<?> inventoryScreen, craftingScreen, craftingContainer, containerScreen;
    private final Constructor<?> makeInventory;
    private final Method displayScreen, pause, closeScreen;
    private final Field playerInventory, slots, currentSlot;
    private final Field count, currentContainer, ownContainer, window, controller, containerSlots;
    private final Field slotXField, slotYField;
    private final Field gameSettings, showDebugInfo;
    private final Field keyAttackField, keyUseField, keyJumpField;
    private final Method getKeyCode, setKeyBindState, onKeyTick;
    private int lastHeldAction = -1;
    private final Method heldOnCursor, windowClick, slotStack;
    private final Method getItem, getDamage;
    private final Object minecraft;

    MinecraftPanel(Class<?> game) throws ReflectiveOperationException {
        Class<?> player = Class.forName("net.minecraft.entity.player.EntityPlayer");
        Class<?> stack = Class.forName("net.minecraft.item.ItemStack");
        inventoryScreen = Class.forName("net.minecraft.client.gui.inventory.GuiInventory");
        craftingScreen = Class.forName("net.minecraft.client.gui.inventory.GuiCrafting");
        craftingContainer = Class.forName("net.minecraft.inventory.ContainerWorkbench");
        containerScreen = Class.forName("net.minecraft.client.gui.inventory.GuiContainer");
        makeInventory = inventoryScreen.getConstructor(player);
        displayScreen = method(game, "func_147108_a", "displayGuiScreen",
                               Class.forName("net.minecraft.client.gui.GuiScreen"));
        pause = method(game, "func_71385_j", "displayInGameMenu");
        closeScreen = method(player, "func_71053_j", "closeScreen");
        playerInventory = field(player, "field_71071_by", "inventory");
        Class<?> inv = playerInventory.getType();
        slots = field(inv, "field_70462_a", "mainInventory");
        currentSlot = field(inv, "field_70461_c", "currentItem");
        count = field(stack, "field_77994_a", "stackSize");
        currentContainer = field(player, "field_71070_bA", "openContainer");
        ownContainer = field(player, "field_71069_bz", "inventoryContainer");
        window = field(ownContainer.getType(), "field_75152_c", "windowId");
        containerSlots = field(ownContainer.getType(), "field_75151_b", "inventorySlots");
        Class<?> slotCls = Class.forName("net.minecraft.inventory.Slot");
        slotStack = method(slotCls, "func_75211_c", "getStack");
        slotXField = field(slotCls, "field_75223_e", "xDisplayPosition");
        slotYField = field(slotCls, "field_75221_f", "yDisplayPosition");
        controller = field(game, "field_71442_b", "playerController");
        getItem = method(stack, "func_77973_b", "getItem");
        getDamage = method(stack, "func_77960_j", "getItemDamage");
        minecraft = method(game, "func_71410_x", "getMinecraft").invoke(null);
        gameSettings = field(game, "field_71474_y", "gameSettings");
        Class<?> gsType = gameSettings.getType();
        showDebugInfo = field(gsType, "field_74330_P", "showDebugInfo");
        keyAttackField = field(gsType, "field_74312_F", "keyBindAttack");
        keyUseField = field(gsType, "field_74313_G", "keyBindUseItem");
        keyJumpField = field(gsType, "field_74314_A", "keyBindJump");
        Class<?> kbCls = Class.forName("net.minecraft.client.settings.KeyBinding");
        getKeyCode = method(kbCls, "func_151463_i", "getKeyCode");
        setKeyBindState = method(kbCls, "func_74510_a", "setKeyBindState", int.class, boolean.class);
        onKeyTick = method(kbCls, "func_74507_a", "onTick", int.class);
        heldOnCursor = method(inv, "func_70445_o", "getItemStack");
        windowClick = method(controller.getType(), "func_78753_a", "windowClick",
                             int.class, int.class, int.class, int.class, player);
    }

    boolean isContainerScreen(Object screen) {
        return screen != null && containerScreen.isInstance(screen);
    }

    int craftingGrid(Object player, Object screen) throws IllegalAccessException {
        if (player == null || screen == null) return 0;
        Object active = currentContainer.get(player);
        if (inventoryScreen.isInstance(screen) && active == ownContainer.get(player)) return 2;
        if (craftingScreen.isInstance(screen) && craftingContainer.isInstance(active)) return 3;
        return 0;
    }

    Object[] mainInventory(Object player) throws IllegalAccessException {
        if (player == null) return null;
        return (Object[]) slots.get(playerInventory.get(player));
    }

    Object cursorStack(Object player) {
        if (player == null) return null;
        try {
            return heldOnCursor.invoke(playerInventory.get(player));
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    /** Returns {slotCenterX, slotCenterY} relative to (guiLeft, guiTop) if (relX, relY) hits a slot. */
    int[] slotCenterAt(Object player, int relX, int relY) {
        if (player == null) return null;
        try {
            Object container = currentContainer.get(player);
            if (container == null) return null;
            List<?> content = (List<?>) containerSlots.get(container);
            for (int i = 0; i < content.size(); i++) {
                Object slot = content.get(i);
                int sx = slotXField.getInt(slot);
                int sy = slotYField.getInt(slot);
                if (relX >= sx - 1 && relX < sx + 17 && relY >= sy - 1 && relY < sy + 17) {
                    return new int[] { sx + 8, sy + 8 };
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Takes exactly 1 item from the slot under (relX, relY) when the cursor is empty.
     * Returns true if handled (so caller should skip default mouseClicked).
     */
    boolean takeExactlyOneAt(Object player, int relX, int relY) {
        if (player == null) return false;
        try {
            Object inv = playerInventory.get(player);
            if (heldOnCursor.invoke(inv) != null) return false;
            Object container = currentContainer.get(player);
            if (container == null) return false;
            List<?> content = (List<?>) containerSlots.get(container);
            int targetIdx = -1;
            Object targetStack = null;
            for (int i = 0; i < content.size(); i++) {
                Object slot = content.get(i);
                int sx = slotXField.getInt(slot);
                int sy = slotYField.getInt(slot);
                if (relX >= sx - 1 && relX < sx + 17 && relY >= sy - 1 && relY < sy + 17) {
                    targetIdx = i;
                    targetStack = slotStack.invoke(slot);
                    break;
                }
            }
            if (targetIdx < 0 || targetStack == null) return false;
            int n = count.getInt(targetStack);
            if (n <= 1) return false;
            if (targetIdx == 0 && craftingGrid(player, null) > 0) return false;
            Object ctl = controller.get(minecraft);
            int winId = window.getInt(container);
            // Pick up full stack, then right-click (n - 1) times back into same slot -> leaves 1 on cursor!
            windowClick.invoke(ctl, winId, targetIdx, 0, 0, player);
            for (int k = 0; k < n - 1; k++) {
                windowClick.invoke(ctl, winId, targetIdx, 1, 0, player);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    int selectedSlot(Object player) throws IllegalAccessException {
        if (player == null) return 0;
        return currentSlot.getInt(playerInventory.get(player));
    }

    void stepHotbar(Object player, int delta) {
        if (player == null) return;
        try {
            Object inv = playerInventory.get(player);
            int cur = currentSlot.getInt(inv);
            int next = (cur + delta) % 9;
            if (next < 0) next += 9;
            currentSlot.setInt(inv, next);
        } catch (IllegalAccessException ignored) {
        }
    }

    boolean isDebugEnabled() throws IllegalAccessException {
        return showDebugInfo.getBoolean(gameSettings.get(minecraft));
    }

    int worldSignature(Object player) throws ReflectiveOperationException {
        int hash = isDebugEnabled() ? 1 : 0;
        if (player == null) return hash;
        Object inv = playerInventory.get(player);
        hash = 31 * hash + currentSlot.getInt(inv);
        Object[] contents = (Object[]) slots.get(inv);
        for (int i = 0; i < 9; i++) {
            Object st = contents[i];
            if (st == null) {
                hash = 31 * hash;
            } else {
                hash = 31 * hash + System.identityHashCode(getItem.invoke(st));
                hash = 31 * hash + count.getInt(st);
                hash = 31 * hash + (Integer) getDamage.invoke(st);
            }
        }
        return hash;
    }

    void worldAction(Object player, int action, GuiMirror mirror) throws ReflectiveOperationException {
        if (player == null || action < 0) return;
        if (action >= PanelImage.HOTBAR && action < PanelImage.HOTBAR + 9) {
            currentSlot.setInt(playerInventory.get(player), action - PanelImage.HOTBAR);
        } else if (action == PanelImage.PAUSE) {
            pause.invoke(minecraft);
        } else if (action == PanelImage.DEBUG) {
            Object settings = gameSettings.get(minecraft);
            showDebugInfo.setBoolean(settings, !showDebugInfo.getBoolean(settings));
        } else if (action == PanelImage.INVENTORY || action == PanelImage.CRAFT) {
            Object opened = makeInventory.newInstance(player);
            if (mirror != null)
                mirror.setInitialBookOpen(action == PanelImage.CRAFT);
            displayScreen.invoke(minecraft, opened);
        }
    }

    void updateHeldAction(int action) {
        if (action == lastHeldAction)
            return;
        try {
            Object gs = gameSettings.get(minecraft);
            if (gs != null) {
                if (lastHeldAction != -1) {
                    int prevCode = keyCodeForAction(gs, lastHeldAction);
                    if (prevCode != 0)
                        setKeyBindState.invoke(null, prevCode, Boolean.FALSE);
                }
                if (action != -1) {
                    int code = keyCodeForAction(gs, action);
                    if (code != 0) {
                        setKeyBindState.invoke(null, code, Boolean.TRUE);
                        onKeyTick.invoke(null, code);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        lastHeldAction = action;
    }

    private int keyCodeForAction(Object gs, int action) throws ReflectiveOperationException {
        Object kb = null;
        if (action == PanelImage.ATTACK) kb = keyAttackField.get(gs);
        else if (action == PanelImage.USE) kb = keyUseField.get(gs);
        else if (action == PanelImage.JUMP) kb = keyJumpField.get(gs);
        return kb != null ? (Integer) getKeyCode.invoke(kb) : 0;
    }

    void closeContainer(Object player) throws ReflectiveOperationException {
        if (player != null)
            closeScreen.invoke(player);
    }

    boolean fillRecipe(Object player, int grid, RecipeBook book, RecipeBook.Entry recipe)
            throws ReflectiveOperationException {
        if (player == null || recipe == null || recipe.width > grid || recipe.height > grid)
            return false;
        Object inv = playerInventory.get(player);
        if (heldOnCursor.invoke(inv) != null)
            return false;
        Object container = currentContainer.get(player);
        List<?> content = (List<?>) containerSlots.get(container);
        int start = grid == 2 ? 9 : 10;
        int end = grid == 2 ? 45 : 46;
        if (content.size() < end)
            return false;
        for (int i = 1; i <= grid * grid; i++) {
            if (slotStack.invoke(content.get(i)) != null)
                return false;
        }

        int[] remaining = new int[end - start];
        int[] take = new int[grid * grid];
        Arrays.fill(take, -1);
        for (int slot = start; slot < end; slot++) {
            Object stack = slotStack.invoke(content.get(slot));
            if (stack != null)
                remaining[slot - start] = count.getInt(stack);
        }
        for (int pos = 0; pos < take.length; pos++) {
            Object ingredient = recipe.grid[pos / grid * 3 + pos % grid];
            if (ingredient == null)
                continue;
            for (int slot = start; slot < end; slot++) {
                if (remaining[slot - start] > 0 && book.matches(ingredient, slotStack.invoke(content.get(slot)))) {
                    take[pos] = slot;
                    remaining[slot - start]--;
                    break;
                }
            }
            if (take[pos] < 0)
                return false;
        }

        Object ctl = controller.get(minecraft);
        int id = window.getInt(container);
        for (int pos = 0; pos < take.length; pos++) {
            int from = take[pos];
            if (from < 0)
                continue;
            if (container != currentContainer.get(player) || heldOnCursor.invoke(inv) != null ||
                slotStack.invoke(content.get(pos + 1)) != null ||
                !book.matches(recipe.grid[pos / grid * 3 + pos % grid], slotStack.invoke(content.get(from))))
                return false;
            windowClick.invoke(ctl, id, from, 0, 0, player);
            if (heldOnCursor.invoke(inv) == null)
                return false;
            windowClick.invoke(ctl, id, pos + 1, 1, 0, player);
            if (heldOnCursor.invoke(inv) != null)
                windowClick.invoke(ctl, id, from, 0, 0, player);
        }
        return true;
    }

    static Field field(Class<?> type, String srg, String mcp) throws NoSuchFieldException {
        try {
            return type.getField(srg);
        } catch (NoSuchFieldException unused) {
            return type.getField(mcp);
        }
    }

    static Method method(Class<?> type, String srg, String mcp, Class<?>... args)
            throws NoSuchMethodException {
        try {
            return type.getMethod(srg, args);
        } catch (NoSuchMethodException unused) {
            return type.getMethod(mcp, args);
        }
    }
}
