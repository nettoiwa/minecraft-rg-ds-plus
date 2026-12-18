/* SPDX-License-Identifier: MIT */
package rgds.controls;

import cpw.mods.fml.common.FMLCommonHandler;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Constructor;
import javax.imageio.ImageIO;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.List;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

final class GuiMirror {
    private static final int WORLD_W = 342, WORLD_H = 256;
    private static final int BOOK_W = 126, BOOK_H = 166, TAB_W = 22;
    private static final String[] TAB_NAMES = { "All", "Tools", "Blocks", "Food", "Redstone" };

    private final Object minecraft;
    private final Field worldField, playerField, fontField, displayWField, displayHField;
    private final Method getTextureManager, bindTexture, getFramebuffer, bindFramebuffer;
    private final Method unbindFramebuffer, fbDelete;
    private Method rgdsBindMcFbo;
    private boolean rgdsBindChecked;
    private final Constructor<?> fbCtor;
    private final Method drawString, drawStringWithShadow, getStringWidth;

    private final Class<?> mainMenuClass, guiSlotClass, guiContainerClass, guiInventoryClass;
    private final Class<?> guiCreativeClass;
    private final Field creativeScrollField, containerInventorySlotsField;
    private final Method creativeScrollTo;
    private final Class<?> selectWorldClass, createWorldClass, downloadTerrainClass, workingClass;
    private final Class<?> disconnectedClass, errorClass;
    private final Field buttonIdField;
    private final Field screenWidth, screenHeight, buttonList;
    private final Field containerLeft, containerTop, containerXSize, containerYSize;
    private final Method drawScreen, mouseClicked, mouseClickMove, mouseMovedOrUp;
    private final Method drawButton;

    private final Field panoramaTimerField, splashTextField, updateCounterField;
    private final Field slotTop, slotBottom, slotLeft, slotRight;
    private final Method slotIndexAt, slotElementClicked, slotScrollBy;

    // 3D RenderItem & RenderHelper for authentic 3D blocks/items
    private final Object renderItem;
    private final Field renderItemZLevel;
    private final Method renderItemAndEffect, renderItemOverlay;
    private final Method enableItemLighting, disableItemLighting;
    private final Object[] tabIcons = new Object[RecipeBook.TAB_COUNT];
    private final Object chestIcon, craftTableIcon, bookIcon;

    private final Object optionsBgTex, titleLogoTex, widgetsTex;
    private final Object[] panoramaTex = new Object[6];

    private final RecipeBook recipeBook = new RecipeBook();
    private boolean recipeBookOpen, initialBookOpen, bookDirty = true;
    private int savedGuiLeft = -1;

    private Object mirrorFb;
    private int captures, lastWorldHash;
    private boolean fboFailed, loggedFirstFrame, worldValid;
    private boolean worldLoading, loadingDirtShown;
    private long worldLoadingUntilNs;
    private LowerPanel lastPanel;
    private final FloatBuffer clearColorBuf = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final ByteBuffer boolBuf = ByteBuffer.allocateDirect(16);

    private static final class GlState {
        boolean depthTest, cullFace, lighting, fog, alphaTest, blend, scissor, tex2d, rescaleNormal, depthMask;
        int shadeModel, blendSrc, blendDst, matrixMode;
        float cr, cg, cb, ca;
    }

    private GlState saveGlState() {
        GlState s = new GlState();
        s.depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        s.cullFace = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        s.lighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        s.fog = GL11.glIsEnabled(GL11.GL_FOG);
        s.alphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        s.blend = GL11.glIsEnabled(GL11.GL_BLEND);
        s.scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        s.tex2d = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        s.rescaleNormal = GL11.glIsEnabled(GL12.GL_RESCALE_NORMAL);
        boolBuf.clear();
        GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK, boolBuf);
        s.depthMask = boolBuf.get(0) != 0;
        s.shadeModel = GL11.glGetInteger(GL11.GL_SHADE_MODEL);
        s.blendSrc = GL11.glGetInteger(GL11.GL_BLEND_SRC);
        s.blendDst = GL11.glGetInteger(GL11.GL_BLEND_DST);
        s.matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
        clearColorBuf.clear();
        GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, clearColorBuf);
        s.cr = clearColorBuf.get(0);
        s.cg = clearColorBuf.get(1);
        s.cb = clearColorBuf.get(2);
        s.ca = clearColorBuf.get(3);
        return s;
    }

    private static void setCap(int cap, boolean enabled) {
        if (enabled) GL11.glEnable(cap);
        else GL11.glDisable(cap);
    }

    private static void restoreGlState(GlState s) {
        if (s == null) return;
        GL11.glClearColor(s.cr, s.cg, s.cb, s.ca);
        GL11.glDepthMask(s.depthMask);
        GL11.glShadeModel(s.shadeModel);
        GL11.glBlendFunc(s.blendSrc, s.blendDst);
        setCap(GL11.GL_DEPTH_TEST, s.depthTest);
        setCap(GL11.GL_CULL_FACE, s.cullFace);
        setCap(GL11.GL_LIGHTING, s.lighting);
        setCap(GL11.GL_FOG, s.fog);
        setCap(GL11.GL_ALPHA_TEST, s.alphaTest);
        setCap(GL11.GL_BLEND, s.blend);
        setCap(GL11.GL_SCISSOR_TEST, s.scissor);
        setCap(GL11.GL_TEXTURE_2D, s.tex2d);
        setCap(GL12.GL_RESCALE_NORMAL, s.rescaleNormal);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glMatrixMode(s.matrixMode);
    }
    private int fboW, fboH;
    private ByteBuffer readBytes;
    private IntBuffer readInts;
    private int[] pixelCopy;

    private Object lastScreen;
    private long nextCaptureNs;
    private boolean dirty = true;

    // Direct touch state for menus/containers
    // splitMode: 0 = ALL (left click), 1 = :2 (right click / half), 2 = x1 (take/place exactly 1)
    private boolean touchDown, waitingForLift, slotDragging, skipNextMouseUp, overlayPress, creativeScrolling;
    private int splitMode = 0;
    private long touchDownMs, lastSlotTapMs;
    private int lastGuiX = -1, lastGuiY = -1, dragStartY, lastDragY, lastSlotIndex = -1;
    private int selectedSlotX = -1, selectedSlotY = -1, activeMouseBtn = 0;

    GuiMirror(Object minecraft) throws ReflectiveOperationException {
        this.minecraft = minecraft;
        Class<?> mc = minecraft.getClass();
        worldField = MinecraftPanel.field(mc, "field_71441_e", "theWorld");
        playerField = MinecraftPanel.field(mc, "field_71439_g", "thePlayer");
        fontField = MinecraftPanel.field(mc, "field_71466_p", "fontRenderer");
        displayWField = MinecraftPanel.field(mc, "field_71443_c", "displayWidth");
        displayHField = MinecraftPanel.field(mc, "field_71440_d", "displayHeight");
        getTextureManager = MinecraftPanel.method(mc, "func_110434_K", "getTextureManager");
        getFramebuffer = MinecraftPanel.method(mc, "func_147110_a", "getFramebuffer");

        Class<?> texMgr = getTextureManager.getReturnType();
        Class<?> resLoc = Class.forName("net.minecraft.util.ResourceLocation");
        bindTexture = MinecraftPanel.method(texMgr, "func_110577_a", "bindTexture", resLoc);
        Class<?> fbType = getFramebuffer.getReturnType();
        fbCtor = fbType.getConstructor(int.class, int.class, boolean.class);
        bindFramebuffer = MinecraftPanel.method(fbType, "func_147610_a", "bindFramebuffer", boolean.class);
        unbindFramebuffer = MinecraftPanel.method(fbType, "func_147609_e", "unbindFramebuffer");
        fbDelete = MinecraftPanel.method(fbType, "func_147608_a", "deleteFramebuffer");

        Class<?> font = fontField.getType();
        drawString = MinecraftPanel.method(font, "func_78276_b", "drawString",
                                           String.class, int.class, int.class, int.class);
        drawStringWithShadow = MinecraftPanel.method(font, "func_78261_a", "drawStringWithShadow",
                                                     String.class, int.class, int.class, int.class);
        getStringWidth = MinecraftPanel.method(font, "func_78256_a", "getStringWidth", String.class);

        Class<?> guiScreen = Class.forName("net.minecraft.client.gui.GuiScreen");
        screenWidth = MinecraftPanel.field(guiScreen, "field_146294_l", "width");
        screenHeight = MinecraftPanel.field(guiScreen, "field_146295_m", "height");
        buttonList = PerfOptimizer.declaredField(guiScreen, "field_146292_n", "buttonList");
        drawScreen = MinecraftPanel.method(guiScreen, "func_73863_a", "drawScreen",
                                           int.class, int.class, float.class);
        mouseClicked = declaredMethod(guiScreen, "func_73864_a", "mouseClicked",
                                      int.class, int.class, int.class);
        mouseClickMove = declaredMethod(guiScreen, "func_146273_a", "mouseClickMove",
                                        int.class, int.class, int.class, long.class);
        mouseMovedOrUp = declaredMethod(guiScreen, "func_146286_b", "mouseMovedOrUp",
                                        int.class, int.class, int.class);

        guiContainerClass = Class.forName("net.minecraft.client.gui.inventory.GuiContainer");
        guiInventoryClass = Class.forName("net.minecraft.client.gui.inventory.GuiInventory");
        guiCreativeClass = Class.forName("net.minecraft.client.gui.inventory.GuiContainerCreative");
        containerInventorySlotsField = MinecraftPanel.field(guiContainerClass, "field_147002_h", "inventorySlots");
        creativeScrollField = PerfOptimizer.declaredField(guiCreativeClass, "field_147067_x", "currentScroll");
        Class<?> creativeContCls = Class.forName("net.minecraft.client.gui.inventory.GuiContainerCreative$ContainerCreative");
        creativeScrollTo = MinecraftPanel.method(creativeContCls, "func_148329_a", "scrollTo", float.class);
        creativeScrollTo.setAccessible(true);
        containerLeft = PerfOptimizer.declaredField(guiContainerClass, "field_147003_i", "guiLeft");
        containerTop = PerfOptimizer.declaredField(guiContainerClass, "field_147009_r", "guiTop");
        containerXSize = PerfOptimizer.declaredField(guiContainerClass, "field_146999_f", "xSize");
        containerYSize = PerfOptimizer.declaredField(guiContainerClass, "field_147000_g", "ySize");

        Class<?> guiButton = Class.forName("net.minecraft.client.gui.GuiButton");
        drawButton = MinecraftPanel.method(guiButton, "func_146112_a", "drawButton",
                                           mc, int.class, int.class);
        buttonIdField = MinecraftPanel.field(guiButton, "field_146127_k", "id");
        selectWorldClass = Class.forName("net.minecraft.client.gui.GuiSelectWorld");
        createWorldClass = Class.forName("net.minecraft.client.gui.GuiCreateWorld");
        downloadTerrainClass = Class.forName("net.minecraft.client.gui.GuiDownloadTerrain");
        workingClass = Class.forName("net.minecraft.client.gui.GuiScreenWorking");
        disconnectedClass = Class.forName("net.minecraft.client.gui.GuiDisconnected");
        errorClass = Class.forName("net.minecraft.client.gui.GuiErrorScreen");

        mainMenuClass = Class.forName("net.minecraft.client.gui.GuiMainMenu");
        panoramaTimerField = PerfOptimizer.declaredField(mainMenuClass, "field_73979_m", "panoramaTimer");
        splashTextField = PerfOptimizer.declaredField(mainMenuClass, "field_73975_c", "splashText");
        updateCounterField = PerfOptimizer.declaredField(mainMenuClass, "field_73974_b", "updateCounter");

        guiSlotClass = Class.forName("net.minecraft.client.gui.GuiSlot");
        slotTop = PerfOptimizer.declaredField(guiSlotClass, "field_148153_b", "top");
        slotBottom = PerfOptimizer.declaredField(guiSlotClass, "field_148154_c", "bottom");
        slotLeft = PerfOptimizer.declaredField(guiSlotClass, "field_148152_e", "left");
        slotRight = PerfOptimizer.declaredField(guiSlotClass, "field_148151_d", "right");
        slotIndexAt = MinecraftPanel.method(guiSlotClass, "func_148124_c",
                                            "func_148124_c", int.class, int.class);
        slotElementClicked = declaredMethod(guiSlotClass, "func_148144_a", "elementClicked",
                                            int.class, boolean.class, int.class, int.class);
        slotScrollBy = MinecraftPanel.method(guiSlotClass, "func_148145_f", "scrollBy", int.class);

        Class<?> renderItemClass = Class.forName("net.minecraft.client.renderer.entity.RenderItem");
        renderItem = renderItemClass.getConstructor().newInstance();
        renderItemZLevel = MinecraftPanel.field(renderItemClass, "field_77023_b", "zLevel");
        Class<?> itemStackClass = Class.forName("net.minecraft.item.ItemStack");
        renderItemAndEffect = MinecraftPanel.method(renderItemClass, "func_82406_b",
                                                    "renderItemAndEffectIntoGUI",
                                                    font, texMgr, itemStackClass, int.class, int.class);
        renderItemOverlay = MinecraftPanel.method(renderItemClass, "func_77021_b",
                                                  "renderItemOverlayIntoGUI",
                                                  font, texMgr, itemStackClass, int.class, int.class);

        Class<?> renderHelper = Class.forName("net.minecraft.client.renderer.RenderHelper");
        enableItemLighting = MinecraftPanel.method(renderHelper, "func_74520_c", "enableGUIStandardItemLighting");
        disableItemLighting = MinecraftPanel.method(renderHelper, "func_74518_a", "disableStandardItemLighting");

        Class<?> itemClass = Class.forName("net.minecraft.item.Item");
        Method getItemById = MinecraftPanel.method(itemClass, "func_150899_d", "getItemById", int.class);
        Constructor<?> stackCtor = itemStackClass.getConstructor(itemClass);
        tabIcons[0] = makeIcon(getItemById, stackCtor, 345); // Compass
        tabIcons[1] = makeIcon(getItemById, stackCtor, 267); // Iron Sword
        tabIcons[2] = makeIcon(getItemById, stackCtor, 45);  // Brick Block (3D!)
        tabIcons[3] = makeIcon(getItemById, stackCtor, 260); // Apple
        tabIcons[4] = makeIcon(getItemById, stackCtor, 331); // Redstone
        chestIcon = makeIcon(getItemById, stackCtor, 54);      // Chest (3D!)
        craftTableIcon = makeIcon(getItemById, stackCtor, 58); // Crafting Table (3D!)
        bookIcon = makeIcon(getItemById, stackCtor, 340);      // Book

        Class<?> gui = Class.forName("net.minecraft.client.gui.Gui");
        optionsBgTex = MinecraftPanel.field(gui, "field_110325_k", "optionsBackground").get(null);

        Constructor<?> resCtor = resLoc.getConstructor(String.class);
        titleLogoTex = resCtor.newInstance("textures/gui/title/minecraft.png");
        widgetsTex = resCtor.newInstance("textures/gui/widgets.png");
        for (int i = 0; i < 6; i++)
            panoramaTex[i] = resCtor.newInstance("textures/gui/title/background/panorama_" + i + ".png");
    }

    private static Object makeIcon(Method getItemById, Constructor<?> stackCtor, int id) {
        try {
            Object item = getItemById.invoke(null, id);
            return item != null ? stackCtor.newInstance(item) : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    void setInitialBookOpen(boolean open) {
        initialBookOpen = open;
    }

    void invalidate() {
        dirty = true;
        bookDirty = true;
    }

    void invalidateWorld() {
        worldValid = false;
    }

    boolean isWorldLoading() {
        if (worldLoading && System.nanoTime() >= worldLoadingUntilNs) {
            worldLoading = false;
            loadingDirtShown = false;
        }
        return worldLoading;
    }

    void endWorldLoad() {
        worldLoading = false;
        loadingDirtShown = false;
    }

    void beginWorldLoad(LowerPanel panel) {
        worldLoading = true;
        worldLoadingUntilNs = System.nanoTime() + 45_000_000_000L;
        loadingDirtShown = false;
        if (panel != null) {
            lastPanel = panel;
            try {
                renderLoadingDirt(panel);
            } catch (Throwable ignored) {
            }
        }
    }

    boolean isWorldLaunchAction(Object screen, Object button) {
        if (screen == null || button == null) return false;
        try {
            int id = buttonIdField.getInt(button);
            if (selectWorldClass.isInstance(screen) && id == 1) return true;
            if (createWorldClass.isInstance(screen) && id == 0) return true;
        } catch (ReflectiveOperationException ignored) {
        }
        return false;
    }

    boolean renderLoadingDirt(LowerPanel panel) throws ReflectiveOperationException {
        if (fboFailed || panel == null || !panel.ensureConnected(System.nanoTime()))
            return false;
        if (loadingDirtShown)
            return panel.isReady();
        int dispW = displayWField.getInt(minecraft);
        int dispH = displayHField.getInt(minecraft);
        int capW = dispW > 0 ? dispW : WORLD_W * 2;
        int capH = dispH > 0 ? dispH : WORLD_H * 2;
        if (!ensureFbo(capW, capH)) {
            fboFailed = true;
            return false;
        }

        GlState saved = saveGlState();
        bindFramebuffer.invoke(mirrorFb, true);
        GL11.glClearColor(0.0F, 0.0F, 0.0F, 1.0F);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, WORLD_W, WORLD_H, 0.0, 1000.0, 3000.0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(0.0F, 0.0F, -2000.0F);
        try {
            drawDirtBackground(WORLD_W, WORLD_H);
        } finally {
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
        }

        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        readBytes.clear();
        GL11.glReadPixels(0, 0, capW, capH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readBytes);
        readInts.clear();
        readInts.get(pixelCopy, 0, capW * capH);
        restoreDefaultFbo();
        restoreGlState(saved);

        loadingDirtShown = true;
        return panel.submitScaled(pixelCopy, capW, capH, true, true);
    }

    void screenChanged(Object screen) {
        if (screen != lastScreen) {
            lastScreen = screen;
            dirty = true;
            bookDirty = true;
            waitingForLift = touchDown;
            touchDown = false;
            slotDragging = false;
            skipNextMouseUp = false;
            overlayPress = false;
            creativeScrolling = false;
            lastSlotIndex = -1;
            savedGuiLeft = -1;
            selectedSlotX = -1;
            selectedSlotY = -1;
            splitMode = 0;
            activeMouseBtn = 0;
            recipeBookOpen = screen != null && initialBookOpen;
            initialBookOpen = false;
            recipeBook.reset();
            if (screen == null)
                worldValid = false;
        }
    }

    static int worldPanelAction(int normX, int normY) {
        int x = normX * WORLD_W / 65536;
        int y = normY * WORLD_H / 65536;
        // Scaled 1.4x hotbar at (10, 10), size 255x31 -> 9 slots of ~28px each
        if (y >= 8 && y < 44 && x >= 10 && x < 266) {
            int slot = (x - 10) * 9 / 255;
            if (slot >= 0 && slot < 9)
                return PanelImage.HOTBAR + slot;
        }
        if (inside(x, y, 278, 10, 54, 38)) return PanelImage.INVENTORY;
        if (inside(x, y, 278, 54, 54, 38)) return PanelImage.CRAFT;
        if (inside(x, y, 278, 102, 54, 42)) return PanelImage.ATTACK;
        if (inside(x, y, 278, 150, 54, 42)) return PanelImage.USE;
        if (inside(x, y, 278, 198, 54, 44)) return PanelImage.JUMP;
        return -1;
    }

    boolean renderWorldPanel(Object player, MinecraftPanel panelState, LowerPanel panel)
            throws ReflectiveOperationException {
        if (fboFailed || panel == null || !panel.ensureConnected(System.nanoTime()))
            return false;
        int hash = panelState.worldSignature(player);
        boolean dumpReq = new File("/tmp/rgds-dump-lower").exists();
        if (worldValid && hash == lastWorldHash && !dumpReq)
            return panel.isReady();
        lastWorldHash = hash;
        worldValid = true;

        int dispW = displayWField.getInt(minecraft);
        int dispH = displayHField.getInt(minecraft);
        int capW = dispW > 0 ? dispW : WORLD_W * 2;
        int capH = dispH > 0 ? dispH : WORLD_H * 2;
        if (!ensureFbo(capW, capH)) {
            fboFailed = true;
            return false;
        }

        GlState saved = saveGlState();
        bindFramebuffer.invoke(mirrorFb, true);
        GL11.glClearColor(0.11F, 0.11F, 0.11F, 1.0F);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, WORLD_W, WORLD_H, 0.0, 1000.0, 3000.0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(0.0F, 0.0F, -2000.0F);

        try {
            Object texMgr = getTextureManager.invoke(minecraft);
            Object font = fontField.get(minecraft);

            // Clean dark stone/slate lower backdrop
            drawDirtBackground(WORLD_W, WORLD_H);
            drawGradient(0, 0, WORLD_W, WORLD_H, 0x60101010, 0x90080808);

            // Subtle camera touch pad border below hotbar
            drawBox(10, 52, 256, 194, 0x30000000, 0x55FFFFFF, 0x55000000);

            // 1.4x scaled authentic hotbar at (10, 10)
            GL11.glPushMatrix();
            GL11.glTranslatef(10.0F, 10.0F, 0.0F);
            GL11.glScalef(1.4F, 1.4F, 1.0F);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            bindTexture.invoke(texMgr, widgetsTex);
            drawTexturedRect(0, 0, 0, 0, 182, 22);
            int sel = panelState.selectedSlot(player);
            if (sel >= 0 && sel < 9)
                drawTexturedRect(sel * 20 - 1, -1, 0, 22, 24, 24);
            Object[] inv = panelState.mainInventory(player);
            if (inv != null) {
                for (int i = 0; i < 9; i++) {
                    if (inv[i] != null)
                        drawItem3D(font, texMgr, inv[i], 3 + i * 20, 3, true);
                }
            }
            GL11.glPopMatrix();

            // Right-side aligned button column: Inventory, Craft, Attack, Place Block, Jump
            drawMcButton(texMgr, 278, 10, 54, 38);
            drawMcButton(texMgr, 278, 54, 54, 38);
            drawMcButton(texMgr, 278, 102, 54, 42);
            drawMcButton(texMgr, 278, 150, 54, 42);
            drawMcButton(texMgr, 278, 198, 54, 44);

            // Real 3D icons: Chest (Inventory), Crafting Table (Craft), Iron Sword (Attack), Brick Block (Place)
            drawItem3DScaled(font, texMgr, chestIcon, 295, 19, 1.25F);
            drawItem3DScaled(font, texMgr, craftTableIcon, 295, 63, 1.25F);
            if (tabIcons[1] != null)
                drawItem3DScaled(font, texMgr, tabIcons[1], 295, 113, 1.25F);
            if (tabIcons[2] != null)
                drawItem3DScaled(font, texMgr, tabIcons[2], 295, 161, 1.25F);

            // Crisp up-arrow icon for Jump
            int jx = 305, jy = 210;
            drawSolidRect(jx - 2, jy, 4, 3, 0xFFFFFFFF);
            drawSolidRect(jx - 5, jy + 3, 10, 3, 0xFFFFFFFF);
            drawSolidRect(jx - 8, jy + 6, 16, 3, 0xFFFFFFFF);
            drawSolidRect(jx - 11, jy + 9, 22, 3, 0xFFFFFFFF);
            drawSolidRect(jx - 4, jy + 12, 8, 9, 0xFFE0E0E0);
        } finally {
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
        }

        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        readBytes.clear();
        GL11.glReadPixels(0, 0, capW, capH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readBytes);
        readInts.clear();
        readInts.get(pixelCopy, 0, capW * capH);
        restoreDefaultFbo();
        restoreGlState(saved);
        maybeDumpLowerPng(capW, capH);

        return panel.submitScaled(pixelCopy, capW, capH, true, true);
    }

    void handleTouch(Object screen, MinecraftPanel panelState, int normX, int normY, int status)
            throws ReflectiveOperationException {
        if (screen == null)
            return;
        int w = screenWidth.getInt(screen);
        int h = screenHeight.getInt(screen);
        if (w <= 0 || h <= 0)
            return;
        int gx = Math.max(0, Math.min(w - 1, normX * w / 65536));
        int gy = Math.max(0, Math.min(h - 1, normY * h / 65536));

        if (status == 2) {
            waitingForLift = true;
            if (touchDown) {
                touchDown = false;
                slotDragging = false;
                overlayPress = false;
                creativeScrolling = false;
                if (!skipNextMouseUp) {
                    int sx = getContainerShiftX(screen, panelState, w);
                    mouseMovedOrUp.invoke(screen, lastGuiX - sx, lastGuiY, activeMouseBtn);
                }
                skipNextMouseUp = false;
                dirty = true;
            }
            return;
        }
        if (status == 0) {
            if (touchDown && !waitingForLift) {
                touchDown = false;
                if (overlayPress) {
                    overlayPress = false;
                    slotDragging = false;
                    handleContainerOverlayClick(screen, panelState, w, lastGuiX, lastGuiY);
                } else if (creativeScrolling) {
                    creativeScrolling = false;
                    slotDragging = false;
                } else if (skipNextMouseUp) {
                    skipNextMouseUp = false;
                    slotDragging = false;
                } else {
                    if (slotDragging) {
                        slotDragging = false;
                    } else {
                        handleSlotTap(screen, lastGuiX, lastGuiY);
                    }
                    int sx = getContainerShiftX(screen, panelState, w);
                    mouseMovedOrUp.invoke(screen, lastGuiX - sx, lastGuiY, activeMouseBtn);
                }
                dirty = true;
                bookDirty = true;
            }
            waitingForLift = false;
            return;
        }
        if (status == 1) {
            if (waitingForLift)
                return;
            if (!touchDown) {
                touchDown = true;
                touchDownMs = System.currentTimeMillis();
                lastGuiX = gx;
                lastGuiY = gy;
                dragStartY = gy;
                lastDragY = gy;
                slotDragging = false;
                overlayPress = false;

                // Defer overlay button actions (X, ALL/:2/x1, Recipe Book) until finger lift (status == 0)
                if (isOverContainerOverlay(screen, panelState, w, gx, gy)) {
                    overlayPress = true;
                    dirty = true;
                    return;
                }

                // Direct touch scrollbar dragging in GuiContainerCreative (vanilla checks Mouse.isButtonDown(0))
                if (guiCreativeClass.isInstance(screen)) {
                    int gLeft = containerLeft.getInt(screen);
                    int gTop = containerTop.getInt(screen);
                    if (inside(gx, gy, gLeft + 170, gTop + 14, 22, 120)) {
                        creativeScrolling = true;
                        updateCreativeScroll(screen, gy, gTop);
                        dirty = true;
                        return;
                    }
                }

                boolean isCont = guiContainerClass.isInstance(screen);
                int sx = getContainerShiftX(screen, panelState, w);
                activeMouseBtn = (isCont && splitMode != 0) ? 1 : 0;
                if (isCont) {
                    int gLeft = containerLeft.getInt(screen) + sx;
                    int gTop = containerTop.getInt(screen);
                    int xSz = containerXSize.getInt(screen);
                    int ySz = containerYSize.getInt(screen);
                    if (inside(gx, gy, gLeft, gTop, xSz, ySz)) {
                        Object player = playerField.get(minecraft);
                        int[] center = (panelState != null)
                            ? panelState.slotCenterAt(player, gx - gLeft, gy - gTop) : null;
                        if (center != null) {
                            selectedSlotX = gLeft + center[0];
                            selectedSlotY = gTop + center[1];
                        } else {
                            selectedSlotX = gx;
                            selectedSlotY = gy;
                        }
                        if (splitMode == 2 && panelState != null) {
                            if (panelState.takeExactlyOneAt(player, gx - gLeft, gy - gTop)) {
                                skipNextMouseUp = true;
                                dirty = true;
                                bookDirty = true;
                                return;
                            }
                        }
                    }
                }
                mouseClicked.invoke(screen, gx - sx, gy, activeMouseBtn);
                dirty = true;
                bookDirty = true;
            } else if (gx != lastGuiX || gy != lastGuiY) {
                int dy = gy - lastDragY;
                if (creativeScrolling && guiCreativeClass.isInstance(screen)) {
                    updateCreativeScroll(screen, gy, containerTop.getInt(screen));
                } else if (guiCreativeClass.isInstance(screen) && Math.abs(gy - dragStartY) > 6) {
                    // Allow vertical swipe scrolling anywhere on the Creative inventory grid too!
                    slotDragging = true;
                    scrollCreativeBy(screen, -dy);
                } else if (Math.abs(gy - dragStartY) > 6 && tryScrollSlot(screen, gx, gy, -dy)) {
                    slotDragging = true;
                } else if (!overlayPress) {
                    int sx = getContainerShiftX(screen, panelState, w);
                    mouseClickMove.invoke(screen, gx - sx, gy, activeMouseBtn, System.currentTimeMillis() - touchDownMs);
                }
                lastGuiX = gx;
                lastGuiY = gy;
                lastDragY = gy;
                dirty = true;
            }
        }
    }

    private void updateCreativeScroll(Object screen, int gy, int gTop) {
        try {
            float scroll = (gy - (gTop + 18) - 7.5F) / 95.0F;
            if (scroll < 0.0F) scroll = 0.0F;
            if (scroll > 1.0F) scroll = 1.0F;
            creativeScrollField.setFloat(screen, scroll);
            Object container = containerInventorySlotsField.get(screen);
            if (container != null) {
                creativeScrollTo.invoke(container, scroll);
            }
        } catch (Throwable t) {
            System.err.println("[RGDS Controls] updateCreativeScroll failed: " + t);
        }
    }

    private void scrollCreativeBy(Object screen, int deltaY) {
        try {
            float cur = creativeScrollField.getFloat(screen);
            float scroll = cur + deltaY / 95.0F;
            if (scroll < 0.0F) scroll = 0.0F;
            if (scroll > 1.0F) scroll = 1.0F;
            creativeScrollField.setFloat(screen, scroll);
            Object container = containerInventorySlotsField.get(screen);
            if (container != null) {
                creativeScrollTo.invoke(container, scroll);
            }
        } catch (Throwable t) {
            System.err.println("[RGDS Controls] scrollCreativeBy failed: " + t);
        }
    }

    private boolean isOverContainerOverlay(Object screen, MinecraftPanel panelState, int w, int gx, int gy)
            throws ReflectiveOperationException {
        if (panelState == null || !guiContainerClass.isInstance(screen))
            return false;
        if (inside(gx, gy, w - 36, 10, 26, 26)) return true;
        if (inside(gx, gy, w - 80, 10, 38, 26)) return true;
        Object player = playerField.get(minecraft);
        int grid = panelState.craftingGrid(player, screen);
        if (grid == 0) return false;
        int shiftX = getContainerShiftX(screen, panelState, w);
        int gLeft = containerLeft.getInt(screen) + shiftX;
        int gTop = containerTop.getInt(screen);
        int bookBtnX = grid == 3 ? gLeft + 5 : gLeft + 104;
        int bookBtnY = grid == 3 ? gTop + 34 : gTop + 61;
        if (inside(gx, gy, bookBtnX, bookBtnY, 20, 18)) return true;
        if (!recipeBookOpen) return false;
        int bookX = Math.max(TAB_W + 2, gLeft - BOOK_W - 4);
        int bookY = gTop;
        return inside(gx, gy, bookX - TAB_W, bookY, BOOK_W + TAB_W, BOOK_H);
    }

    private boolean handleContainerOverlayClick(Object screen, MinecraftPanel panelState, int w, int gx, int gy)
            throws ReflectiveOperationException {
        if (panelState == null || !guiContainerClass.isInstance(screen))
            return false;
        Object player = playerField.get(minecraft);
        // Top-right close X button (26x26 square, 10px margin from top & right matching Inventory button)
        if (inside(gx, gy, w - 36, 10, 26, 26)) {
            panelState.closeContainer(player);
            return true;
        }
        // 3-way split toggle button ("ALL" -> ":2" -> "x1", 38x26) next to X
        if (inside(gx, gy, w - 80, 10, 38, 26)) {
            splitMode = (splitMode + 1) % 3;
            return true;
        }
        int grid = panelState.craftingGrid(player, screen);
        if (grid == 0)
            return false;

        int shiftX = getContainerShiftX(screen, panelState, w);
        int gLeft = containerLeft.getInt(screen) + shiftX;
        int gTop = containerTop.getInt(screen);
        int bookBtnX = grid == 3 ? gLeft + 5 : gLeft + 104;
        int bookBtnY = grid == 3 ? gTop + 34 : gTop + 61;
        if (inside(gx, gy, bookBtnX, bookBtnY, 20, 18)) {
            recipeBookOpen = !recipeBookOpen;
            return true;
        }
        if (!recipeBookOpen)
            return false;

        int bookX = Math.max(TAB_W + 2, gLeft - BOOK_W - 4);
        int bookY = gTop;

        // 5 category tabs on left edge
        for (int t = 0; t < RecipeBook.TAB_COUNT; t++) {
            if (inside(gx, gy, bookX - TAB_W, bookY + 3 + t * 27, TAB_W, 25)) {
                recipeBook.setTab(t);
                return true;
            }
        }
        // Craftable-only filter toggle (top-right of book panel)
        if (inside(gx, gy, bookX + BOOK_W - 28, bookY + 6, 22, 16)) {
            recipeBook.toggleCraftableOnly();
            return true;
        }
        // Pagination buttons
        if (inside(gx, gy, bookX + 14, bookY + 138, 22, 18)) {
            recipeBook.prevPage();
            return true;
        }
        if (inside(gx, gy, bookX + BOOK_W - 36, bookY + 138, 22, 18)) {
            recipeBook.nextPage();
            return true;
        }
        // 5x4 recipe slots (23px pitch fits cleanly in 126px width)
        for (int row = 0; row < RecipeBook.ROWS; row++) {
            for (int col = 0; col < RecipeBook.COLS; col++) {
                int sx = bookX + 6 + col * 23;
                int sy = bookY + 28 + row * 24;
                if (inside(gx, gy, sx, sy, 21, 21)) {
                    int idx = recipeBook.page() * RecipeBook.PAGE_SIZE + row * RecipeBook.COLS + col;
                    RecipeBook.Entry entry = recipeBook.entry(idx);
                    if (entry != null) {
                        panelState.fillRecipe(player, grid, recipeBook, entry);
                    }
                    return true;
                }
            }
        }
        // Consume clicks inside book panel so they don't drop held item outside inventory
        return inside(gx, gy, bookX, bookY, BOOK_W, BOOK_H);
    }

    private int getContainerShiftX(Object screen, MinecraftPanel panelState, int w)
            throws ReflectiveOperationException {
        if (!recipeBookOpen || !guiContainerClass.isInstance(screen) || panelState == null)
            return 0;
        Object player = playerField.get(minecraft);
        if (panelState.craftingGrid(player, screen) == 0)
            return 0;
        int xSize = containerXSize.getInt(screen);
        int baseLeft = containerLeft.getInt(screen);
        int minLeft = TAB_W + 2 + BOOK_W + 4;
        int targetLeft = Math.min(Math.max(0, w - xSize - 2), minLeft);
        return targetLeft - baseLeft;
    }

    private Object findSlot(Object screen) {
        for (Class<?> c = screen.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (guiSlotClass.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object slot = f.get(screen);
                        if (slot != null)
                            return slot;
                    } catch (IllegalAccessException ignored) {
                    }
                }
            }
        }
        return null;
    }

    private boolean insideSlot(Object slot, int gx, int gy) throws IllegalAccessException {
        return gy >= slotTop.getInt(slot) && gy <= slotBottom.getInt(slot) &&
               gx >= slotLeft.getInt(slot) && gx <= slotRight.getInt(slot);
    }

    private boolean tryScrollSlot(Object screen, int gx, int gy, int deltaY) throws ReflectiveOperationException {
        if (deltaY == 0)
            return false;
        Object slot = findSlot(screen);
        if (slot == null || !insideSlot(slot, gx, gy))
            return false;
        slotScrollBy.invoke(slot, deltaY);
        return true;
    }

    private void handleSlotTap(Object screen, int gx, int gy) throws ReflectiveOperationException {
        Object slot = findSlot(screen);
        if (slot == null || !insideSlot(slot, gx, gy))
            return;
        int idx = (Integer) slotIndexAt.invoke(slot, gx, gy);
        if (idx < 0)
            return;
        long now = System.currentTimeMillis();
        boolean dbl = idx == lastSlotIndex && (now - lastSlotTapMs) < 400;
        lastSlotIndex = idx;
        lastSlotTapMs = now;
        if (dbl && selectWorldClass.isInstance(screen)) {
            beginWorldLoad(lastPanel);
        }
        slotElementClicked.invoke(slot, idx, dbl, gx, gy);
    }

    boolean render(Object screen, MinecraftPanel panelState, LowerPanel panel,
                   int mouseX, int mouseY, float partialTicks)
            throws ReflectiveOperationException {
        if (fboFailed)
            return false;
        if (panel != null)
            lastPanel = panel;
        int w = screenWidth.getInt(screen);
        int h = screenHeight.getInt(screen);
        if (w <= 0 || h <= 0)
            return false;

        if (disconnectedClass.isInstance(screen) || errorClass.isInstance(screen)) {
            endWorldLoad();
        }
        boolean isLoadScreen = downloadTerrainClass.isInstance(screen) || workingClass.isInstance(screen);
        if (isWorldLoading() || isLoadScreen) {
            // Submit lower dirt first (switches FBO), then paint upper dirt cleanly on top FBO
            if (panel != null) {
                renderLoadingDirt(panel);
            }
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDepthMask(false);
            drawDirtBackground(w, h);
            GL11.glDepthMask(true);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            return true;
        }

        boolean inWorld = worldField.get(minecraft) != null;
        boolean isContainer = guiContainerClass.isInstance(screen);
        if (!inWorld) {
            drawUpperTitlePanorama(screen, w, h, partialTicks);
        } else if (!isContainer) {
            drawUpperPausedOverlay(w, h);
        } else {
            drawUpperContainerDim(w, h);
        }
        maybeDumpUpperPng(displayWField.getInt(minecraft), displayHField.getInt(minecraft));

        long now = System.nanoTime();
        boolean isMain = mainMenuClass.isInstance(screen);
        long interval = isMain ? 40_000_000L : 250_000_000L;
        if (!dirty && now - nextCaptureNs < 0)
            return true;
        dirty = false;
        nextCaptureNs = now + interval;

        int dw = displayWField.getInt(minecraft);
        int dh = displayHField.getInt(minecraft);
        int capW = (dw > 0 && dw <= 2048) ? dw : w;
        int capH = (dh > 0 && dh <= 2048) ? dh : h;
        if (!ensureFbo(capW, capH)) {
            fboFailed = true;
            return false;
        }

        Object player = playerField.get(minecraft);
        int grid = (isContainer && panelState != null) ? panelState.craftingGrid(player, screen) : 0;
        int shiftX = (grid != 0) ? getContainerShiftX(screen, panelState, w) : 0;
        if (grid != 0 && recipeBookOpen && bookDirty) {
            bookDirty = false;
            recipeBook.refresh(grid, panelState.mainInventory(player));
        }

        Object held = (isContainer && panelState != null) ? panelState.cursorStack(player) : null;
        if (held == null) {
            selectedSlotX = -1;
            selectedSlotY = -1;
        }

        int drawMx = touchDown ? lastGuiX : -1;
        int drawMy = touchDown ? lastGuiY : -1;
        if (isContainer) {
            if (held != null && selectedSlotX >= 0 && (!touchDown || !slotDragging)) {
                // Keep held item stationary in the exact center of the selected slot (Bedrock-style)
                drawMx = selectedSlotX;
                drawMy = selectedSlotY;
            } else if (!touchDown && guiInventoryClass.isInstance(screen)) {
                // Eyes of player doll in GuiInventory are at (guiLeft + 51, guiTop + 25) -> look straight ahead
                drawMx = containerLeft.getInt(screen) + shiftX + 51;
                drawMy = containerTop.getInt(screen) + 25;
            }
        }

        GlState saved = saveGlState();
        bindFramebuffer.invoke(mirrorFb, true);
        GL11.glClearColor(0.0F, 0.0F, 0.0F, 1.0F);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, w, h, 0.0, 1000.0, 3000.0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(0.0F, 0.0F, -2000.0F);

        try {
            if (isMain) {
                drawMainMenuLower(screen, w, h, drawMx, drawMy, partialTicks);
            } else {
                drawDirtBackground(w, h);
                if (shiftX > 0) {
                    // Fill the left strip (0..shiftX) with vanilla drawWorldBackground dim so backdrop is seamless!
                    drawGradient(0, 0, shiftX, h, 0xC0101010, 0xD0101010);
                }
                if (isContainer) {
                    // Restore vanilla depth/culling/normalize so GuiInventory 3D player doll has clean normals!
                    GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
                    GL11.glEnable(GL11.GL_DEPTH_TEST);
                    GL11.glEnable(GL11.GL_CULL_FACE);
                    GL11.glEnable(GL11.GL_NORMALIZE);
                }
                if (shiftX != 0) {
                    GL11.glPushMatrix();
                    GL11.glTranslatef(shiftX, 0.0F, 0.0F);
                }
                int localMx = (drawMx >= 0) ? (drawMx - shiftX) : drawMx;
                drawScreen.invoke(screen, localMx, drawMy, partialTicks);
                if (shiftX != 0) {
                    GL11.glPopMatrix();
                }
                if (isContainer) {
                    GL11.glDisable(GL11.GL_NORMALIZE);
                    drawContainerOverlays(screen, w, grid, shiftX, held != null);
                }
            }
        } finally {
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
        }

        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        readBytes.clear();
        GL11.glReadPixels(0, 0, capW, capH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readBytes);
        readInts.clear();
        readInts.get(pixelCopy, 0, capW * capH);
        restoreDefaultFbo();
        restoreGlState(saved);
        maybeDumpLowerPng(capW, capH);

        int n = ++captures;
        if (n == 2 || n == 30)
            System.out.println("[RGDS Controls] GUI frame " + n + " " + capW + "x" + capH +
                " center=" + Integer.toHexString(pixelCopy[(capH / 2) * capW + capW / 2]));
        if (isMain) {
            boolean varied = false;
            int total = capW * capH;
            for (int i = 1; i < total; i += 29) {
                if (((pixelCopy[i] ^ pixelCopy[0]) & 0xffffff) != 0) { varied = true; break; }
            }
            if (!varied) {
                System.err.println("[RGDS Controls] Blank menu capture. Restoring upper GUI.");
                return false;
            }
        }
        if (!loggedFirstFrame) {
            loggedFirstFrame = true;
            int nonBlack = 0;
            int total = capW * capH;
            for (int i = 0; i < total; i++) {
                if ((pixelCopy[i] & 0x00FFFFFF) != 0)
                    nonBlack++;
            }
            System.out.println("[RGDS Controls] GuiMirror captured " + capW + "x" + capH +
                               " nonBlack=" + nonBlack + "/" + total +
                               " samples=" + Integer.toHexString(pixelCopy[0]) + "," +
                               Integer.toHexString(pixelCopy[total / 2]));
        }

        return panel == null || panel.submitScaled(pixelCopy, capW, capH, true, true);
    }

    private void drawContainerOverlays(Object screen, int w, int grid, int shiftX, boolean hasHeld)
            throws ReflectiveOperationException {
        Object texMgr = getTextureManager.invoke(minecraft);
        Object font = fontField.get(minecraft);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_BLEND);

        // Top-right close X button (26x26 square, same box style & 10px margin as Inventory/ALL)
        drawBox(w - 36, 10, 26, 26, 0xFF707070, 0xFFD0D0D0, 0xFF2B2B2B);
        int xw = (Integer) getStringWidth.invoke(font, "X");
        drawStringWithShadow.invoke(font, "X", w - 36 + (26 - xw) / 2, 19, 0xFFFFFF);

        // 3-way stack mode toggle button ("ALL" / ":2" / "x1", 38x26) next to X
        int modeFill = splitMode == 2 ? 0xFF3E7A3E : (splitMode == 1 ? 0xFF3A5F8A : 0xFF707070);
        int modeHi = splitMode == 2 ? 0xFF8CFF8C : (splitMode == 1 ? 0xFF8CC8FF : 0xFFD0D0D0);
        int modeCol = splitMode == 2 ? 0xAAFFAA : (splitMode == 1 ? 0xAADDFF : 0xFFFFFF);
        String modeLabel = splitMode == 2 ? "x1" : (splitMode == 1 ? ":2" : "ALL");
        drawBox(w - 80, 10, 38, 26, modeFill, modeHi, 0xFF2B2B2B);
        int mw = (Integer) getStringWidth.invoke(font, modeLabel);
        drawStringWithShadow.invoke(font, modeLabel, w - 80 + (38 - mw) / 2, 19, modeCol);

        // Bedrock-style green selection highlight frame snapped cleanly to the 18x18 slot border
        if (hasHeld && selectedSlotX >= 0 && selectedSlotY >= 0) {
            int fx = selectedSlotX - 9;
            int fy = selectedSlotY - 9;
            drawSolidRect(fx, fy, 18, 2, 0xFF55FF55);
            drawSolidRect(fx, fy + 16, 18, 2, 0xFF55FF55);
            drawSolidRect(fx, fy, 2, 18, 0xFF55FF55);
            drawSolidRect(fx + 16, fy, 2, 18, 0xFF55FF55);
        }

        if (grid == 0)
            return;

        int gLeft = containerLeft.getInt(screen) + shiftX;
        int gTop = containerTop.getInt(screen);

        // Green Recipe Book toggle button right next to the crafting grid (1.12+ style)
        int bookBtnX = grid == 3 ? gLeft + 5 : gLeft + 104;
        int bookBtnY = grid == 3 ? gTop + 34 : gTop + 61;
        drawBox(bookBtnX, bookBtnY, 20, 18, recipeBookOpen ? 0xFF8EC28E : 0xFFC6C6C6, 0xFFFFFFFF, 0xFF555555);
        drawGreenBookIcon(bookBtnX + 3, bookBtnY + 2);

        if (!recipeBookOpen)
            return;

        int bookX = Math.max(TAB_W + 2, gLeft - BOOK_W - 4);
        int bookY = gTop;

        // 5 category tabs on the left edge of Recipe Book
        for (int t = 0; t < RecipeBook.TAB_COUNT; t++) {
            boolean active = recipeBook.tab() == t;
            int tx = bookX - TAB_W + (active ? 0 : 2);
            int ty = bookY + 3 + t * 27;
            int tw = active ? TAB_W + 2 : TAB_W - 2;
            drawBox(tx, ty, tw, 25, active ? 0xFFC6C6C6 : 0xFF8B8B8B, 0xFFFFFFFF, 0xFF373737);
            if (tabIcons[t] != null)
                drawItem3D(font, texMgr, tabIcons[t], tx + 3, ty + 5, false);
        }

        // Main Recipe Book frame (1.12+ style: light grey border, dark grey interior)
        drawBox(bookX, bookY, BOOK_W, BOOK_H, 0xFFC6C6C6, 0xFFFFFFFF, 0xFF555555);
        drawBox(bookX + 4, bookY + 4, BOOK_W - 8, BOOK_H - 8, 0xFF373737, 0xFF202020, 0xFF8B8B8B);

        // Header: Category title + Craftable-only filter toggle
        String title = TAB_NAMES[recipeBook.tab()];
        drawStringWithShadow.invoke(font, title, bookX + 8, bookY + 10, 0xFFFFFF);

        boolean onlyCraft = recipeBook.craftableOnly();
        int fx = bookX + BOOK_W - 28, fy = bookY + 6;
        drawBox(fx, fy, 22, 16, onlyCraft ? 0xFF4C8C4C : 0xFF707070, 0xFFFFFFFF, 0xFF2B2B2B);
        drawItem3DScaled(font, texMgr, craftTableIcon, fx + 5, fy + 2, 0.75F);

        // 5x4 Recipe Grid with real 3D icons & red/normal borders
        int base = recipeBook.page() * RecipeBook.PAGE_SIZE;
        for (int row = 0; row < RecipeBook.ROWS; row++) {
            for (int col = 0; col < RecipeBook.COLS; col++) {
                RecipeBook.Entry entry = recipeBook.entry(base + row * RecipeBook.COLS + col);
                if (entry == null)
                    continue;
                int sx = bookX + 6 + col * 23;
                int sy = bookY + 28 + row * 24;
                if (entry.craftable) {
                    drawBox(sx, sy, 21, 21, 0xFF8B8B8B, 0xFFD0D0D0, 0xFF373737);
                } else {
                    drawBox(sx, sy, 21, 21, 0xFF5E2A2A, 0xFFB84040, 0xFF3A1414);
                }
                drawItem3D(font, texMgr, entry.output, sx + 2, sy + 2, false);
            }
        }

        // Pagination bar
        drawMcButton(texMgr, bookX + 14, bookY + 138, 22, 18);
        drawMcButton(texMgr, bookX + BOOK_W - 36, bookY + 138, 22, 18);
        drawStringWithShadow.invoke(font, "<", bookX + 22, bookY + 143, recipeBook.page() > 0 ? 0xFFFFFF : 0x808080);
        drawStringWithShadow.invoke(font, ">", bookX + BOOK_W - 27, bookY + 143,
                                    recipeBook.page() + 1 < recipeBook.pages() ? 0xFFFFFF : 0x808080);
        String pageStr = (recipeBook.page() + 1) + "/" + recipeBook.pages();
        int pw = (Integer) getStringWidth.invoke(font, pageStr);
        drawStringWithShadow.invoke(font, pageStr, bookX + (BOOK_W - pw) / 2, bookY + 143, 0xFFFFFF);
    }

    // Authentic 14x14 Minecraft 1.12+ Knowledge Book pixel sprite (angled green cover, cream pages, gold clasp)
    private static final String[] KNOWLEDGE_BOOK_SPRITE = {
        ".....OOOO.....",
        "...OOLLLLOO...",
        "..OLLGGGGGLO..",
        ".OLGGLGGGGLGO.",
        ".OGGGGGGGYGGO.",
        "OOGGGGGGYGGGO.",
        "ODGGGGGGGGDGO.",
        "ODDDDDDDDDDGO.",
        "ODPPPPPPPPDGO.",
        "ODPCCCCCCPDGO.",
        ".ODPPPPPPDGO..",
        "..ODDDDDDGO...",
        "...OOOOOOO....",
        ".............."
    };

    private void maybeDumpUpperPng(int dw, int dh) {
        File trigger = new File("/tmp/rgds-dump-upper");
        if (!trigger.exists() || dw <= 0 || dh <= 0) return;
        trigger.delete();
        try {
            ByteBuffer buf = ByteBuffer.allocateDirect(dw * dh * 4);
            GL11.glReadPixels(0, 0, dw, dh, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            BufferedImage img = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < dh; y++) {
                int srcRow = (dh - 1 - y) * dw * 4;
                for (int x = 0; x < dw; x++) {
                    int i = srcRow + x * 4;
                    int r = buf.get(i) & 0xFF;
                    int g = buf.get(i + 1) & 0xFF;
                    int b = buf.get(i + 2) & 0xFF;
                    img.setRGB(x, y, (r << 16) | (g << 8) | b);
                }
            }
            ImageIO.write(img, "png", new File("/tmp/rgds-upper.png"));
            System.out.println("[RGDS Controls] Dumped upper screen " + dw + "x" + dh + " to /tmp/rgds-upper.png");
        } catch (Throwable t) {
            System.err.println("[RGDS Controls] Upper dump failed: " + t);
        }
    }

    private void maybeDumpLowerPng(int capW, int capH) {
        File trigger = new File("/tmp/rgds-dump-lower");
        if (!trigger.exists()) return;
        trigger.delete();
        try {
            BufferedImage img = new BufferedImage(capW, capH, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < capH; y++) {
                int srcRow = (capH - 1 - y) * capW;
                for (int x = 0; x < capW; x++) {
                    int abgr = pixelCopy[srcRow + x];
                    int r = abgr & 0xFF;
                    int g = (abgr >>> 8) & 0xFF;
                    int b = (abgr >>> 16) & 0xFF;
                    img.setRGB(x, y, (r << 16) | (g << 8) | b);
                }
            }
            ImageIO.write(img, "png", new File("/tmp/rgds-lower.png"));
            System.out.println("[RGDS Controls] Dumped lower screen " + capW + "x" + capH + " to /tmp/rgds-lower.png");
        } catch (Throwable t) {
            System.err.println("[RGDS Controls] Lower dump failed: " + t);
        }
    }

    private void drawGreenBookIcon(int x, int y) {
        for (int py = 0; py < KNOWLEDGE_BOOK_SPRITE.length; py++) {
            String row = KNOWLEDGE_BOOK_SPRITE[py];
            for (int px = 0; px < row.length(); px++) {
                int c;
                switch (row.charAt(px)) {
                    case 'O': c = 0xFF152915; break; // dark outline
                    case 'D': c = 0xFF1E4D1E; break; // spine / shadow green
                    case 'G': c = 0xFF398C32; break; // main emerald cover
                    case 'L': c = 0xFF63C952; break; // highlight green
                    case 'Y': c = 0xFFE8C846; break; // gold clasp / emblem
                    case 'P': c = 0xFFF2ECD2; break; // bright cream pages
                    case 'C': c = 0xFFC7BE9E; break; // shaded page edge
                    default: continue;
                }
                drawSolidRect(x + px, y + py, 1, 1, c);
            }
        }
    }

    private void drawItem3D(Object font, Object texMgr, Object stack, int x, int y, boolean overlay)
            throws ReflectiveOperationException {
        if (stack == null)
            return;
        GL11.glPushMatrix();
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL12.GL_RESCALE_NORMAL);
        enableItemLighting.invoke(null);
        renderItemZLevel.setFloat(renderItem, 100.0F);
        renderItemAndEffect.invoke(renderItem, font, texMgr, stack, x, y);
        if (overlay)
            renderItemOverlay.invoke(renderItem, font, texMgr, stack, x, y);
        renderItemZLevel.setFloat(renderItem, 0.0F);
        disableItemLighting.invoke(null);
        GL11.glDisable(GL12.GL_RESCALE_NORMAL);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glPopMatrix();
    }

    private void drawItem3DScaled(Object font, Object texMgr, Object stack, int x, int y, float scale)
            throws ReflectiveOperationException {
        if (stack == null)
            return;
        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0.0F);
        GL11.glScalef(scale, scale, 1.0F);
        drawItem3D(font, texMgr, stack, 0, 0, false);
        GL11.glPopMatrix();
    }

    private void drawMcButton(Object texMgr, int x, int y, int w, int h) throws ReflectiveOperationException {
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        bindTexture.invoke(texMgr, widgetsTex);
        // Clean 9-slice stretch of vanilla 200x20 button at (0, 66) in widgets.png — zero seams at any size
        int b = 3;
        int mw = Math.max(0, w - 2 * b);
        int mh = Math.max(0, h - 2 * b);
        drawStretchedRect(x, y, b, b, 0, 66, b, b);
        drawStretchedRect(x + b, y, mw, b, b, 66, 200 - 2 * b, b);
        drawStretchedRect(x + w - b, y, b, b, 200 - b, 66, b, b);

        drawStretchedRect(x, y + b, b, mh, 0, 66 + b, b, 20 - 2 * b);
        drawStretchedRect(x + b, y + b, mw, mh, b, 66 + b, 200 - 2 * b, 20 - 2 * b);
        drawStretchedRect(x + w - b, y + b, b, mh, 200 - b, 66 + b, b, 20 - 2 * b);

        drawStretchedRect(x, y + h - b, b, b, 0, 86 - b, b, b);
        drawStretchedRect(x + b, y + h - b, mw, b, b, 86 - b, 200 - 2 * b, b);
        drawStretchedRect(x + w - b, y + h - b, b, b, 200 - b, 86 - b, b, b);
    }

    private static void drawStretchedRect(int x, int y, int w, int h, int u, int v, int uw, int vh) {
        if (w <= 0 || h <= 0) return;
        float f = 1.0F / 256.0F;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u * f, (v + vh) * f); GL11.glVertex3f(x, y + h, 0);
        GL11.glTexCoord2f((u + uw) * f, (v + vh) * f); GL11.glVertex3f(x + w, y + h, 0);
        GL11.glTexCoord2f((u + uw) * f, v * f); GL11.glVertex3f(x + w, y, 0);
        GL11.glTexCoord2f(u * f, v * f); GL11.glVertex3f(x, y, 0);
        GL11.glEnd();
    }

    private static void drawBox(int x, int y, int w, int h, int fill, int hi, int lo) {
        drawSolidRect(x, y, w, h, fill);
        drawSolidRect(x, y, w, 1, hi);
        drawSolidRect(x, y, 1, h, hi);
        drawSolidRect(x, y + h - 1, w, 1, lo);
        drawSolidRect(x + w - 1, y, 1, h, lo);
    }

    private static void drawSolidRect(int x, int y, int w, int h, int argb) {
        float a = (argb >>> 24) / 255.0F;
        float r = ((argb >> 16) & 255) / 255.0F;
        float g = ((argb >> 8) & 255) / 255.0F;
        float b = (argb & 255) / 255.0F;
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex3f(x, y + h, 0);
        GL11.glVertex3f(x + w, y + h, 0);
        GL11.glVertex3f(x + w, y, 0);
        GL11.glVertex3f(x, y, 0);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static boolean inside(int x, int y, int left, int top, int width, int height) {
        return x >= left && y >= top && x < left + width && y < top + height;
    }

    private void drawUpperContainerDim(int w, int h) {
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        drawGradient(0, 0, w, h, 0x45101010, 0x65101010);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
    }

    private void drawUpperPausedOverlay(int w, int h) throws ReflectiveOperationException {
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        drawGradient(0, 0, w, h, 0x90101010, 0xB0101010);

        Object font = fontField.get(minecraft);
        String label = "PAUSED";
        int sw = (Integer) getStringWidth.invoke(font, label);
        GL11.glPushMatrix();
        GL11.glTranslatef(w / 2.0F, h / 2.0F - 8.0F, 0.0F);
        GL11.glScalef(2.0F, 2.0F, 1.0F);
        drawStringWithShadow.invoke(font, label, -sw / 2, 0, 0xFFFFFF);
        GL11.glPopMatrix();
        GL11.glEnable(GL11.GL_DEPTH_TEST);
    }

    private void drawUpperTitlePanorama(Object screen, int w, int h, float partialTicks)
            throws ReflectiveOperationException {
        if (!mainMenuClass.isInstance(screen)) {
            drawDirtBackground(w, h);
            return;
        }
        Object texMgr = getTextureManager.invoke(minecraft);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        float angle = panoramaTimerField.getInt(screen) + partialTicks;
        drawAnimatedPanorama(texMgr, w, h, angle, 35.0F);
        drawGradient(0, 0, w, h, 0x20FFFFFF, 0x40000000);

        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
    }

    private void drawMainMenuLower(Object screen, int w, int h, int mx, int my, float partialTicks)
            throws ReflectiveOperationException {
        Object texMgr = getTextureManager.invoke(minecraft);
        int timer = panoramaTimerField.getInt(screen);
        drawAnimatedPanorama(texMgr, w, h, timer + partialTicks, 0.0F);

        drawGradient(0, 0, w, h, 0x80FFFFFF, 0x00FFFFFF);
        drawGradient(0, 0, w, h, 0x00000000, 0x80000000);

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        bindTexture.invoke(texMgr, titleLogoTex);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        int logoX = w / 2 - 137;
        int logoY = 30;
        float minceraft = updateCounterField.getFloat(screen);
        if (minceraft < 1.0E-4F) {
            drawTexturedRect(logoX, logoY, 0, 0, 99, 44);
            drawTexturedRect(logoX + 99, logoY, 129, 0, 27, 44);
            drawTexturedRect(logoX + 99 + 26, logoY, 126, 0, 3, 44);
            drawTexturedRect(logoX + 99 + 26 + 3, logoY, 99, 0, 26, 44);
            drawTexturedRect(logoX + 155, logoY, 0, 45, 155, 44);
        } else {
            drawTexturedRect(logoX, logoY, 0, 0, 155, 44);
            drawTexturedRect(logoX + 155, logoY, 0, 45, 155, 44);
        }

        Object font = fontField.get(minecraft);
        String splash = (String) splashTextField.get(screen);
        if (splash != null && !splash.isEmpty()) {
            GL11.glPushMatrix();
            GL11.glTranslatef(w / 2.0F + 90.0F, 70.0F, 0.0F);
            GL11.glRotatef(-20.0F, 0.0F, 0.0F, 1.0F);
            float pulse = 1.8F - Math.abs((float) Math.sin((System.currentTimeMillis() % 1000L) / 1000.0F * (float) Math.PI * 2.0F) * 0.1F);
            int sw = (Integer) getStringWidth.invoke(font, splash);
            pulse = pulse * 100.0F / (sw + 32);
            GL11.glScalef(pulse, pulse, pulse);
            drawStringWithShadow.invoke(font, splash, -sw / 2, -8, 0xFFFF00);
            GL11.glPopMatrix();
        }

        List<String> brandings = FMLCommonHandler.instance().getBrandings(true);
        for (int i = 0; i < brandings.size(); i++) {
            String line = brandings.get(i);
            if (line != null && !line.isEmpty()) {
                drawStringWithShadow.invoke(font, line, 2, h - (10 + (brandings.size() - 1 - i) * 10), 0xFFFFFF);
            }
        }
        String copyright = "Copyright Mojang AB. Do not distribute!";
        int cw = (Integer) getStringWidth.invoke(font, copyright);
        drawStringWithShadow.invoke(font, copyright, w - cw - 2, h - 10, 0xFFFFFF);

        List<?> buttons = (List<?>) buttonList.get(screen);
        if (buttons != null) {
            for (Object button : buttons) {
                drawButton.invoke(button, minecraft, mx, my);
            }
        }
    }

    private void drawAnimatedPanorama(Object texMgr, int w, int h, float angle, float pitchOffset)
            throws ReflectiveOperationException {
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        double aspect = (double) w / (double) h;
        GL11.glFrustum(-0.05 * aspect, 0.05 * aspect, -0.05, 0.05, 0.05, 10.0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glRotatef(180.0F, 1.0F, 0.0F, 0.0F);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDepthMask(false);

        GL11.glRotatef((float) Math.sin(angle / 400.0F) * 25.0F + 20.0F + pitchOffset, 1.0F, 0.0F, 0.0F);
        GL11.glRotatef(-angle * 0.1F, 0.0F, 1.0F, 0.0F);

        for (int face = 0; face < 6; face++) {
            GL11.glPushMatrix();
            if (face == 1) GL11.glRotatef(90.0F, 0.0F, 1.0F, 0.0F);
            if (face == 2) GL11.glRotatef(180.0F, 0.0F, 1.0F, 0.0F);
            if (face == 3) GL11.glRotatef(-90.0F, 0.0F, 1.0F, 0.0F);
            if (face == 4) GL11.glRotatef(90.0F, 1.0F, 0.0F, 0.0F);
            if (face == 5) GL11.glRotatef(-90.0F, 1.0F, 0.0F, 0.0F);

            bindTexture.invoke(texMgr, panoramaTex[face]);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(0.0F, 0.0F); GL11.glVertex3f(-1.0F, -1.0F, 1.0F);
            GL11.glTexCoord2f(0.0F, 1.0F); GL11.glVertex3f(-1.0F,  1.0F, 1.0F);
            GL11.glTexCoord2f(1.0F, 1.0F); GL11.glVertex3f( 1.0F,  1.0F, 1.0F);
            GL11.glTexCoord2f(1.0F, 0.0F); GL11.glVertex3f( 1.0F, -1.0F, 1.0F);
            GL11.glEnd();
            GL11.glPopMatrix();
        }

        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_ALPHA_TEST);

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
    }

    private void drawDirtBackground(int w, int h) throws ReflectiveOperationException {
        Object texMgr = getTextureManager.invoke(minecraft);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        bindTexture.invoke(texMgr, optionsBgTex);
        GL11.glColor4f(0.25F, 0.25F, 0.25F, 1.0F);
        float tile = 32.0F;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0.0F, h / tile); GL11.glVertex3f(0, h, 0);
        GL11.glTexCoord2f(w / tile, h / tile); GL11.glVertex3f(w, h, 0);
        GL11.glTexCoord2f(w / tile, 0.0F); GL11.glVertex3f(w, 0, 0);
        GL11.glTexCoord2f(0.0F, 0.0F); GL11.glVertex3f(0, 0, 0);
        GL11.glEnd();
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static void drawTexturedRect(int x, int y, int u, int v, int w, int h) {
        float f = 1.0F / 256.0F;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u * f, (v + h) * f); GL11.glVertex3f(x, y + h, 0);
        GL11.glTexCoord2f((u + w) * f, (v + h) * f); GL11.glVertex3f(x + w, y + h, 0);
        GL11.glTexCoord2f((u + w) * f, v * f); GL11.glVertex3f(x + w, y, 0);
        GL11.glTexCoord2f(u * f, v * f); GL11.glVertex3f(x, y, 0);
        GL11.glEnd();
    }

    private static void drawGradient(int left, int top, int right, int bottom, int startColor, int endColor) {
        float sa = (startColor >>> 24) / 255.0F;
        float sr = ((startColor >> 16) & 255) / 255.0F;
        float sg = ((startColor >> 8) & 255) / 255.0F;
        float sb = (startColor & 255) / 255.0F;
        float ea = (endColor >>> 24) / 255.0F;
        float er = ((endColor >> 16) & 255) / 255.0F;
        float eg = ((endColor >> 8) & 255) / 255.0F;
        float eb = (endColor & 255) / 255.0F;
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glColor4f(sr, sg, sb, sa);
        GL11.glVertex3f(right, top, 0);
        GL11.glVertex3f(left, top, 0);
        GL11.glColor4f(er, eg, eb, ea);
        GL11.glVertex3f(left, bottom, 0);
        GL11.glVertex3f(right, bottom, 0);
        GL11.glEnd();
        GL11.glShadeModel(GL11.GL_FLAT);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private boolean ensureFbo(int w, int h) throws ReflectiveOperationException {
        if (mirrorFb != null && fboW == w && fboH == h)
            return true;
        disposeFbo();
        mirrorFb = fbCtor.newInstance(w, h, true);
        fboW = w;
        fboH = h;
        readBytes = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        readInts = readBytes.asIntBuffer();
        pixelCopy = new int[w * h];
        return true;
    }

    private void restoreDefaultFbo() throws ReflectiveOperationException {
        if (mirrorFb != null)
            unbindFramebuffer.invoke(mirrorFb);
        Object fb = getFramebuffer.invoke(minecraft);
        if (fb != null) {
            if (!rgdsBindChecked) {
                rgdsBindChecked = true;
                try {
                    Class<?> cls = Class.forName("rgds.render.ChunkVboManager");
                    rgdsBindMcFbo = cls.getMethod("bindMcFbo", Object.class, boolean.class);
                } catch (Throwable ignored) {
                }
            }
            if (rgdsBindMcFbo != null) {
                rgdsBindMcFbo.invoke(null, fb, Boolean.TRUE);
            } else {
                bindFramebuffer.invoke(fb, true);
            }
        } else {
            GL11.glViewport(0, 0, displayWField.getInt(minecraft), displayHField.getInt(minecraft));
        }
    }

    void disposeFbo() {
        if (mirrorFb != null) {
            try {
                fbDelete.invoke(mirrorFb);
            } catch (ReflectiveOperationException ignored) {
            }
            mirrorFb = null;
        }
        fboW = fboH = 0;
    }

    private static Method declaredMethod(Class<?> type, String srg, String mcp, Class<?>... args)
            throws NoSuchMethodException {
        for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(srg, args);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
            try {
                Method m = cur.getDeclaredMethod(mcp, args);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(type.getName() + "." + mcp);
    }
}
