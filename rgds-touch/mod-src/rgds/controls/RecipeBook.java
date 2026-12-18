/* SPDX-License-Identifier: MIT */
package rgds.controls;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class RecipeBook {
    static final int COLS = 5, ROWS = 4, PAGE_SIZE = COLS * ROWS;
    static final int TAB_ALL = 0, TAB_TOOLS = 1, TAB_BLOCKS = 2, TAB_FOOD = 3, TAB_REDSTONE = 4;
    static final int TAB_COUNT = 5;

    static final class Entry {
        final Object output;
        final Object[] grid;
        final int width, height, category;
        boolean craftable;

        Entry(Object output, Object[] input, int width, int height, int category) {
            this.output = output;
            this.width = width;
            this.height = height;
            this.category = category;
            grid = new Object[9];
            for (int i = 0; i < width * height; i++)
                grid[i / width * 3 + i % width] = input[i];
        }
    }

    private final List<Entry> all = new ArrayList<>();
    private final List<Entry> visible = new ArrayList<>();
    private boolean loaded, craftableOnly;
    private int gridSize, tab, page;

    private Method getItem, getDamage, tagsEqual, getCreativeTab, getTabLabel;
    private Field stackCount;
    private Class<?> stackClass;

    void reset() {
        page = 0;
    }

    int tab() { return tab; }
    int page() { return page; }
    int pages() { return Math.max(1, (visible.size() + PAGE_SIZE - 1) / PAGE_SIZE); }
    boolean craftableOnly() { return craftableOnly; }

    void setTab(int nextTab) {
        if (nextTab >= 0 && nextTab < TAB_COUNT && nextTab != tab) {
            tab = nextTab;
            page = 0;
        }
    }

    void toggleCraftableOnly() {
        craftableOnly = !craftableOnly;
        page = 0;
    }

    void prevPage() {
        if (page > 0) page--;
    }

    void nextPage() {
        if (page + 1 < pages()) page++;
    }

    Entry entry(int index) {
        return index >= 0 && index < visible.size() ? visible.get(index) : null;
    }

    void refresh(int size, Object[] mainInv) throws ReflectiveOperationException {
        ensureLoaded();
        gridSize = size;
        List<Entry> craftableList = new ArrayList<>();
        List<Entry> restList = new ArrayList<>();
        for (Entry e : all) {
            if (e.width > size || e.height > size)
                continue;
            if (tab != TAB_ALL && e.category != tab)
                continue;
            e.craftable = mainInv != null && canCraft(e, mainInv);
            if (e.craftable) {
                craftableList.add(e);
            } else if (!craftableOnly) {
                restList.add(e);
            }
        }
        visible.clear();
        visible.addAll(craftableList);
        visible.addAll(restList);
        int maxPage = Math.max(0, pages() - 1);
        if (page > maxPage)
            page = maxPage;
    }

    private boolean canCraft(Entry e, Object[] mainInv) throws ReflectiveOperationException {
        int[] avail = new int[mainInv.length];
        for (int i = 0; i < mainInv.length; i++) {
            if (mainInv[i] != null)
                avail[i] = stackCount.getInt(mainInv[i]);
        }
        for (int i = 0; i < 9; i++) {
            Object ing = e.grid[i];
            if (ing == null)
                continue;
            boolean found = false;
            for (int s = 0; s < mainInv.length; s++) {
                if (avail[s] > 0 && matches(ing, mainInv[s])) {
                    avail[s]--;
                    found = true;
                    break;
                }
            }
            if (!found)
                return false;
        }
        return true;
    }

    boolean matches(Object ingredient, Object candidate) throws ReflectiveOperationException {
        if (candidate == null)
            return false;
        if (ingredient instanceof List) {
            for (Object option : (List<?>) ingredient)
                if (matches(option, candidate))
                    return true;
            return false;
        }
        if (!stackClass.isInstance(ingredient) ||
            getItem.invoke(ingredient) != getItem.invoke(candidate))
            return false;
        int damage = (Integer) getDamage.invoke(ingredient);
        return (damage == 32767 || damage == (Integer) getDamage.invoke(candidate)) &&
               (Boolean) tagsEqual.invoke(null, ingredient, candidate);
    }

    private void ensureLoaded() throws ReflectiveOperationException {
        if (loaded)
            return;
        stackClass = Class.forName("net.minecraft.item.ItemStack");
        stackCount = MinecraftPanel.field(stackClass, "field_77994_a", "stackSize");
        getItem = MinecraftPanel.method(stackClass, "func_77973_b", "getItem");
        getDamage = MinecraftPanel.method(stackClass, "func_77960_j", "getItemDamage");
        tagsEqual = MinecraftPanel.method(stackClass, "func_77970_a", "areItemStackTagsEqual", stackClass, stackClass);
        Class<?> itemClass = Class.forName("net.minecraft.item.Item");
        getCreativeTab = MinecraftPanel.method(itemClass, "func_77640_w", "getCreativeTab");
        Class<?> tabClass = Class.forName("net.minecraft.creativetab.CreativeTabs");
        getTabLabel = MinecraftPanel.method(tabClass, "func_78013_b", "getTabLabel");

        Class<?> manager = Class.forName("net.minecraft.item.crafting.CraftingManager");
        Object instance = MinecraftPanel.method(manager, "func_77594_a", "getInstance").invoke(null);
        List<?> source = (List<?>) MinecraftPanel.method(manager, "func_77592_b", "getRecipeList").invoke(instance);
        Class<?> type = Class.forName("net.minecraft.item.crafting.IRecipe");
        Method output = MinecraftPanel.method(type, "func_77571_b", "getRecipeOutput");
        for (Object recipe : source) {
            try {
                Object out = output.invoke(recipe);
                Entry entry = parse(recipe, out, classify(out));
                if (entry != null)
                    all.add(entry);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        System.out.println("[RGDS Controls] RecipeBook loaded " + all.size() + " recipes (from " + source.size() + ")");
        loaded = true;
    }

    private int classify(Object stack) {
        if (stack == null)
            return TAB_FOOD;
        try {
            Object item = getItem.invoke(stack);
            if (item == null)
                return TAB_FOOD;
            Object ct = getCreativeTab.invoke(item);
            if (ct == null)
                return TAB_FOOD;
            String label = (String) getTabLabel.invoke(ct);
            if (label == null)
                return TAB_FOOD;
            if ("tools".equals(label) || "combat".equals(label))
                return TAB_TOOLS;
            if ("buildingBlocks".equals(label) || "decorations".equals(label))
                return TAB_BLOCKS;
            if ("redstone".equals(label) || "transportation".equals(label))
                return TAB_REDSTONE;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return TAB_FOOD;
    }

    private static Entry parse(Object recipe, Object output, int category) throws ReflectiveOperationException {
        if (output == null)
            return null;
        Class<?> type = recipe.getClass();
        String name = type.getName();
        int width, height;
        Object[] input;
        if ("net.minecraft.item.crafting.ShapedRecipes".equals(name)) {
            int[] dims = firstTwoInts(recipe);
            width = dims[0];
            height = dims[1];
            input = (Object[]) valueOfType(recipe, true);
        } else if ("net.minecraftforge.oredict.ShapedOreRecipe".equals(name)) {
            width = namedInt(recipe, "width");
            height = namedInt(recipe, "height");
            input = (Object[]) type.getMethod("getInput").invoke(recipe);
        } else if ("net.minecraft.item.crafting.ShapelessRecipes".equals(name) ||
                   "net.minecraftforge.oredict.ShapelessOreRecipe".equals(name)) {
            List<?> list = (List<?>) valueOfType(recipe, false);
            input = list.toArray();
            width = input.length <= 1 ? 1 : input.length <= 4 ? 2 : 3;
            height = (input.length + width - 1) / width;
            input = Arrays.copyOf(input, width * height);
        } else {
            return null;
        }
        if (width < 1 || height < 1 || width > 3 || height > 3 || input.length < width * height)
            return null;
        return new Entry(output, input, width, height, category);
    }

    private static int[] firstTwoInts(Object object) throws ReflectiveOperationException {
        int[] out = new int[2];
        int found = 0;
        for (Field field : object.getClass().getDeclaredFields()) {
            if (field.getType() == int.class && !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                out[found++] = field.getInt(object);
                if (found == 2) return out;
            }
        }
        throw new NoSuchFieldException("width/height ints in " + object.getClass().getName());
    }

    private static int namedInt(Object object, String name) throws ReflectiveOperationException {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(object);
    }

    private static Object valueOfType(Object object, boolean array) throws ReflectiveOperationException {
        for (Field field : object.getClass().getDeclaredFields()) {
            if (array ? field.getType().isArray() : List.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return field.get(object);
            }
        }
        throw new NoSuchFieldException(object.getClass().getName());
    }
}
