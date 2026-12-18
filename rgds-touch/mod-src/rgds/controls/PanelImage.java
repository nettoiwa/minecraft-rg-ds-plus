/* SPDX-License-Identifier: MIT */
package rgds.controls;

import java.util.Arrays;

final class PanelImage {
    static final int WIDTH = 256, HEIGHT = 192;
    static final int INVENTORY = 100, CRAFT = 101, PAUSE = 102, BOOK = 103, BACK = 104;
    static final int PREVIOUS = 105, NEXT = 106, FILL = 107, DEBUG = 108, ATTACK = 109;
    static final int HOTBAR = 110, USE = 119, JUMP = 120, RECIPE = 130;

    static final class Slot {
        final String label;
        final int count, hash, iconHash;
        final int[] icon;
        final int width, height;

        Slot(String label, int count, int[] icon, int width, int height) {
            this(label, count, icon, width, height, Arrays.hashCode(icon));
        }

        Slot(String label, int count, int[] icon, int width, int height, int iconHash) {
            this.label = label;
            this.count = count;
            this.icon = icon;
            this.width = width;
            this.height = height;
            this.iconHash = iconHash;
            this.hash = 31 * (31 * label.hashCode() + count) + iconHash;
        }
    }

    static final class State {
        int selected, layout, page, pages;
        boolean inventory, book, debug;
        Slot cursor;
        Slot[] recipes = new Slot[0];
        Slot[] ingredients = new Slot[0];
        Slot result, widget, inventoryTexture, craftingTexture, font, skin;
        Slot chestButton, craftButton, bookButton;
        final Slot[] slots = new Slot[36];
        final Slot[] equipment = new Slot[10];

        int signature() {
            int hash = Arrays.hashCode(new int[]{selected, layout, inventory ? 1 : 0, book ? 1 : 0,
                debug ? 1 : 0, page, pages});
            for (Slot[] group : new Slot[][]{slots, equipment, recipes, ingredients})
                for (Slot slot : group)
                    hash = 31 * hash + hash(slot);
            for (Slot slot : new Slot[]{cursor, result, widget, inventoryTexture,
                    craftingTexture, font, skin, chestButton, craftButton, bookButton})
                hash = 31 * hash + hash(slot);
            return hash;
        }

        private static int hash(Slot slot) {
            return slot == null ? 0 : slot.hash;
        }
    }

    final int[] pixels = new int[WIDTH * HEIGHT];

    void draw(State state) {
        Arrays.fill(pixels, 0xff777777);
        if (state.inventory) {
            if (state.book)
                drawBook(state);
            else
                drawContainer(state);
        } else {
            drawWorld(state);
        }
    }

    private void drawWorld(State s) {
        button(s, 7, 5, 194, 31);
        blit(s.widget, 0, 0, 182, 22, 13, 9);
        if (s.selected >= 0 && s.selected < 9)
            blit(s.widget, 0, 22, 24, 24, 12 + s.selected * 20, 8);
        for (int i = 0; i < 9; i++)
            item(s, s.slots[i], 16 + i * 20, 12);
        button(s, 210, 9, 37, 26);
        button(s, 210, 40, 37, 26);
        button(s, 210, 71, 37, 26);
        button(s, 210, 102, 37, 26);
        item(s, s.chestButton, 220, 14);
        item(s, s.craftButton, 220, 45);
        rect(224, 78, 3, 12, 0xff404040);
        rect(230, 78, 3, 12, 0xff404040);
        if (s.debug)
            rect(213, 105, 31, 2, 0xff55ff55);
        text(s.font, "DBG", 220, 111);
    }

    private void drawContainer(State s) {
        blit(s.layout == 3 ? s.craftingTexture : s.inventoryTexture, 0, 0, 176, 166, 40, 13);
        if (s.layout == 2) avatar(s.skin);
        for (int slot = 0; slot < (s.layout == 3 ? 10 : 9); slot++) {
            int point = equipmentPosition(s.layout, slot);
            item(s, s.equipment[slot], 40 + (point >> 8), 13 + (point & 255));
        }
        for (int i = 9; i < 36; i++)
            item(s, s.slots[i], 48 + i % 9 * 18, 97 + (i - 9) / 9 * 18);
        for (int i = 0; i < 9; i++)
            item(s, s.slots[i], 48 + i * 18, 155);
        button(s, 222, 42, 26, 22);
        item(s, s.bookButton, 227, 45);
        button(s, 222, 70, 26, 22);
        arrow(231, 76, -1, 0xff404040);
        if (s.cursor != null)
            item(s, s.cursor, 227, 105);
    }

    private void avatar(Slot skin) {
        blit(skin, 8, 8, 8, 8, 83, 25, 16, 16);
        blit(skin, 20, 20, 8, 12, 83, 41, 16, 22);
        blit(skin, 44, 20, 4, 12, 75, 41, 8, 22);
        blit(skin, 44, 20, 4, 12, 99, 41, 8, 22);
        blit(skin, 4, 20, 4, 12, 83, 63, 8, 21);
        blit(skin, 4, 20, 4, 12, 91, 63, 8, 21);
    }

    private void drawBook(State s) {
        blit(s.layout == 3 ? s.craftingTexture : s.inventoryTexture, 0, 0, 176, 166, 40, 13);
        rect(45, 18, 166, 156, 0xffc6c6c6);
        for (int i = 0; i < 15; i++) {
            int x = 50 + (i % 5) * 19, y = 31 + (i / 5) * 19;
            slot(s, x, y);
            if (i < s.recipes.length)
                item(s, s.recipes[i], x + 1, y + 1);
        }
        if (s.result != null) {
            for (int row = 0; row < s.layout; row++)
                for (int col = 0; col < s.layout; col++) {
                    int x = (s.layout == 2 ? 61 : 52) + col * 18;
                    int y = (s.layout == 2 ? 124 : 116) + row * 18;
                    slot(s, x, y);
                    item(s, s.ingredients[row * 3 + col], x + 1, y + 1);
                }
            blit(s.craftingTexture, 90, 34, 22, 16, 123, 128);
            slot(s, 168, 127);
            item(s, s.result, 169, 128);
        }
        button(s, 50, 93, 23, 18);
        button(s, 121, 93, 23, 18);
        arrow(59, 97, -1, s.page > 0 ? 0xff404040 : 0xff959595);
        arrow(130, 97, 1, s.page + 1 < s.pages ? 0xff404040 : 0xff959595);
        button(s, 222, 42, 26, 22);
        item(s, s.bookButton, 227, 45);
        button(s, 222, 70, 26, 22);
        arrow(231, 76, -1, 0xff404040);
    }

    static int worldAction(int x, int y) {
        for (int i = 0; i < 9; i++)
            if (inside(x, y, 14 + i * 20, 8, 20, 24))
                return HOTBAR + i;
        if (inside(x, y, 210, 9, 37, 26)) return INVENTORY;
        if (inside(x, y, 210, 40, 37, 26)) return CRAFT;
        if (inside(x, y, 210, 71, 37, 26)) return PAUSE;
        if (inside(x, y, 210, 102, 37, 26)) return DEBUG;
        return -1;
    }

    static int containerAction(int x, int y, int layout, boolean book) {
        if (inside(x, y, 222, 42, 26, 22)) return BOOK;
        if (inside(x, y, 222, 70, 26, 22)) return BACK;
        if (book) {
            if (inside(x, y, 168, 127, 18, 18)) return FILL;
            if (inside(x, y, 50, 93, 23, 18)) return PREVIOUS;
            if (inside(x, y, 121, 93, 23, 18)) return NEXT;
            for (int i = 0; i < 15; i++)
                if (inside(x, y, 50 + i % 5 * 19, 31 + i / 5 * 19, 18, 18))
                    return RECIPE + i;
            return -1;
        }
        for (int slot = 0; slot < (layout == 3 ? 10 : 9); slot++) {
            int point = equipmentPosition(layout, slot);
            if (inside(x, y, 40 + (point >> 8), 13 + (point & 255), 16, 16))
                return slot;
        }
        for (int i = 0; i < 36; i++) {
            int sy = i < 9 ? 155 : 97 + (i - 9) / 9 * 18;
            if (inside(x, y, 48 + i % 9 * 18, sy, 16, 16))
                return i < 9 ? (layout == 3 ? 37 : 36) + i : (layout == 3 ? 10 : 9) + i - 9;
        }
        return -1;
    }

    private static int equipmentPosition(int layout, int slot) {
        if (slot == 0) return layout == 3 ? 124 << 8 | 35 : 144 << 8 | 36;
        if (layout == 3) return (30 + (slot - 1) % 3 * 18) << 8 | (17 + (slot - 1) / 3 * 18);
        if (slot <= 4) return (88 + (slot - 1) % 2 * 18) << 8 | (26 + (slot - 1) / 2 * 18);
        return 8 << 8 | (8 + (slot - 5) * 18);
    }

    private static boolean inside(int x, int y, int left, int top, int width, int height) {
        return x >= left && y >= top && x < left + width && y < top + height;
    }

    private void slot(State s, int x, int y) {
        blit(s.inventoryTexture, 7, 83, 18, 18, x, y);
    }

    private void button(State s, int x, int y, int width, int height) {
        if (s.widget == null) {
            rect(x, y, width, height, 0xffaaaaaa);
            return;
        }
        // Keep the frame of the stock Java button, expanding only its interior.
        for (int yy = 0; yy < height; yy++) {
            int sy = yy < 2 ? yy : yy >= height - 2 ? 20 - height + yy : 2 + (yy - 2) * 16 / (height - 4);
            for (int xx = 0; xx < width; xx++) {
                int sx = xx < 2 ? xx : xx >= width - 2 ? 200 - width + xx : 2 + (xx - 2) * 196 / (width - 4);
                pixel(x + xx, y + yy, s.widget.icon[(66 + sy) * s.widget.width + sx]);
            }
        }
    }

    private void arrow(int x, int y, int direction, int color) {
        for (int row = 0; row < 11; row++)
            for (int w = 0; w <= Math.min(row, 10 - row); w++)
                pixel(x + direction * w, y + row, color);
    }

    private void item(State state, Slot slot, int x, int y) {
        if (slot == null) return;
        if (slot.icon == null) {
            String label = slot.label.isEmpty() ? "?" : slot.label.substring(0, 1);
            text(state.font, label, x + 4, y + 4);
        } else {
            for (int yy = 0; yy < 16; yy++)
                for (int xx = 0; xx < 16; xx++)
                    pixel(x + xx, y + yy, slot.icon[(yy * slot.height / 16) * slot.width + xx * slot.width / 16]);
        }
        if (slot.count > 1) {
            String count = Integer.toString(slot.count);
            text(state.font, count, x + 16 - count.length() * 6, y + 9);
        }
    }

    private void text(Slot font, String value, int x, int y) {
        if (font == null) return;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch > 127) ch = '?';
            int cell = font.width / 16;
            for (int row = 0; row < 8; row++)
                for (int col = 0; col < 6; col++) {
                    int color = font.icon[(ch / 16 * cell + row * cell / 8) * font.width +
                                         ch % 16 * cell + col * cell / 8];
                    if ((color >>> 24) > 127) pixel(x + i * 6 + col + 1, y + row + 1, 0xff303030);
                }
            for (int row = 0; row < 8; row++)
                for (int col = 0; col < 6; col++)
                    pixel(x + i * 6 + col, y + row, font.icon[(ch / 16 * cell + row * cell / 8) * font.width + ch % 16 * cell + col * cell / 8]);
        }
    }

    private void blit(Slot image, int sx, int sy, int width, int height, int x, int y) {
        blit(image, sx, sy, width, height, x, y, width, height);
    }

    private void blit(Slot image, int sx, int sy, int width, int height, int x, int y, int w, int h) {
        if (image == null) return;
        int scale = Math.max(1, image.width / 256);
        for (int yy = 0; yy < h; yy++)
            for (int xx = 0; xx < w; xx++) {
                int ix = (sx + xx * width / w) * scale, iy = (sy + yy * height / h) * scale;
                if (ix < image.width && iy < image.height)
                    pixel(x + xx, y + yy, image.icon[iy * image.width + ix]);
            }
    }

    private void rect(int x, int y, int width, int height, int color) {
        for (int row = y; row < y + height; row++)
            Arrays.fill(pixels, row * WIDTH + x, row * WIDTH + x + width, color);
    }

    private void pixel(int x, int y, int color) {
        if ((color >>> 24) >= 128 && x >= 0 && y >= 0 && x < WIDTH && y < HEIGHT)
            pixels[y * WIDTH + x] = color;
    }
}
