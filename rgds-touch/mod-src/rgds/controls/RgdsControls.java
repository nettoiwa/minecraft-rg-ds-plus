/* SPDX-License-Identifier: MIT */
package rgds.controls;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;

@Mod(modid = "rgdscontrols", name = "RGDS Controls", version = "1.4.0",
     acceptedMinecraftVersions = "[1.7.10]", acceptableRemoteVersions = "*")
public final class RgdsControls {
    private static final String PREFIX = "[RGDS Controls] ";
    private final Motion motion = new Motion();
    private final TapGesture tap = new TapGesture();
    private final TouchQueue menuTouches = new TouchQueue();

    private Client client;
    private Process bridge;
    private Object lastScreen;
    private Mode mode = Mode.INACTIVE;
    private boolean disabled;
    private LowerPanel panel;
    private MinecraftPanel panelState;
    private GuiMirror guiMirror;
    private HudLayout hudLayout;
    private PerfOptimizer perfOptimizer;
    private MenuCleaner menuCleaner;
    private Object menuScreen;
    private boolean panelReady;
    private boolean swallowFirstClickDelta;
    private boolean prevLeftKey, prevRightKey;
    private volatile boolean menuMode;

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (event.getSide().isClient() && System.getProperty("rgds.port") != null) {
            FMLCommonHandler.instance().bus().register(this);
            MinecraftForge.EVENT_BUS.register(this);
        }
    }

    private enum Mode { INACTIVE, WORLD, CURSOR, MENU }

    @SubscribeEvent
    public void clientTick(TickEvent.ClientTickEvent event) {
        if (!disabled && event.phase == TickEvent.Phase.END && perfOptimizer != null) {
            perfOptimizer.tick();
        }
    }

    @SubscribeEvent
    public void render(TickEvent.RenderTickEvent event) {
        if (disabled || event.phase != TickEvent.Phase.START || !Mouse.isCreated()) {
            return;
        }

        try {
            if (client == null) {
                client = new Client();
                try {
                    hudLayout = new HudLayout(client.game);
                } catch (ReflectiveOperationException error) {
                    System.err.println(PREFIX + "Top HUD layout unavailable: " + error);
                }
                try {
                    perfOptimizer = new PerfOptimizer(client.game);
                } catch (ReflectiveOperationException error) {
                    System.err.println(PREFIX + "Perf optimizer unavailable: " + error);
                }
                try {
                    menuCleaner = new MenuCleaner(client.game);
                } catch (ReflectiveOperationException error) {
                    System.err.println(PREFIX + "Menu cleaner unavailable: " + error);
                }
                startBridge(Paths.get(System.getProperty("rgds.port")));
            }
            Object screen = client.screen.get(client.game);
            Object player = client.player.get(client.game);
            updatePanel(screen, player);

            boolean liveBridge = bridge != null && bridge.isAlive();
            Mode next = Mode.INACTIVE;
            if (Display.isActive()) {
                if (screen != null && screen == menuScreen && panel != null && liveBridge && guiMirror != null) {
                    next = Mode.MENU;
                } else if (screen != null && !Mouse.isGrabbed()) {
                    next = Mode.CURSOR;
                } else if (screen == null && player != null && Mouse.isGrabbed() &&
                           client.inGameFocus.getBoolean(client.game)) {
                    next = Mode.WORLD;
                }
            }

            boolean changed = next != mode || screen != lastScreen;
            Mode prevMode = mode;
            mode = next;
            lastScreen = screen;

            if (next == Mode.MENU) {
                menuMode = true;
                if (changed) {
                    guiMirror.screenChanged(screen);
                    motion.poll(false, true);
                    tap.setMode(TapGesture.PASS, true);
                }
                long packed;
                while ((packed = menuTouches.poll()) != 0L) {
                    int nx = (int) ((packed >>> 32) & 0xFFFFL);
                    int ny = (int) ((packed >>> 16) & 0xFFFFL);
                    int st = (int) (packed & 0xFFFFL);
                    guiMirror.handleTouch(screen, panelState, nx, ny, st);
                    Object after = client.screen.get(client.game);
                    if (after != screen) {
                        lastScreen = after;
                        guiMirror.screenChanged(after);
                        if (after == null) {
                            menuScreen = null;
                            menuMode = false;
                            menuTouches.clear();
                            tap.waitForLift();
                            guiMirror.invalidateWorld();
                        } else {
                            menuScreen = after;
                        }
                        motion.poll(false, true);
                        return;
                    }
                }
                return;
            }

            if (prevMode == Mode.MENU) {
                menuMode = false;
                menuTouches.clear();
                tap.waitForLift();
                if (guiMirror != null)
                    guiMirror.invalidateWorld();
            }

            boolean panelWorld = next == Mode.WORLD && panelReady && liveBridge && guiMirror != null;
            if (changed && next == Mode.WORLD) {
                Mouse.setCursorPosition(Display.getWidth() / 2, Display.getHeight() / 2);
                Mouse.getDX();
                Mouse.getDY();
                swallowFirstClickDelta = true;
            }
            if (next == Mode.WORLD) {
                // Camera is driven exclusively by touchscreen via setAngles();
                // drain any spurious XWayland/uinput Mouse DX/DY warp on first button press.
                Mouse.getDX();
                Mouse.getDY();
                swallowFirstClickDelta = false;
            }
            tap.setMode(panelWorld ? TapGesture.WORLD : TapGesture.PASS, changed);
            if (panelState != null) {
                panelState.updateHeldAction(panelWorld ? tap.heldAction() : -1);
                if (next == Mode.WORLD && Keyboard.isCreated()) {
                    boolean lk = Keyboard.isKeyDown(Keyboard.KEY_LEFT);
                    boolean rk = Keyboard.isKeyDown(Keyboard.KEY_RIGHT);
                    if (lk && !prevLeftKey) panelState.stepHotbar(player, -1);
                    if (rk && !prevRightKey) panelState.stepHotbar(player, 1);
                    prevLeftKey = lk;
                    prevRightKey = rk;
                } else {
                    prevLeftKey = false;
                    prevRightKey = false;
                }
            }
            long point = tap.take();
            if (point >= 0L && panelWorld) {
                int normX = (int) ((point >>> 16) & 0xFFFFL);
                int normY = (int) (point & 0xFFFFL);
                int action = GuiMirror.worldPanelAction(normX, normY);
                if (action >= 0) {
                    panelState.worldAction(player, action, guiMirror);
                    guiMirror.invalidateWorld();
                    Object opened = client.screen.get(client.game);
                    if (opened != screen) {
                        lastScreen = opened;
                        menuScreen = opened;
                        guiMirror.screenChanged(opened);
                        motion.poll(false, true);
                        return;
                    }
                }
            }
            long delta = motion.poll(next == Mode.WORLD || next == Mode.CURSOR, changed);
            if (delta == 0) {
                return;
            }
            int dx = (int) (delta >> 32);
            int dy = (int) delta;
            if (mode == Mode.WORLD) {
                Object settings = client.settings.get(client.game);
                float sensitivity = client.sensitivity.getFloat(settings) * 0.6F + 0.2F;
                float scale = sensitivity * sensitivity * sensitivity * 8.0F;
                int vertical = client.invert.getBoolean(settings) ? dy : -dy;
                client.setAngles.invoke(player, dx * scale, vertical * scale);
            } else if (mode == Mode.CURSOR) {
                Mouse.setCursorPosition(clamp(Mouse.getX() + dx, Display.getWidth()),
                                        clamp(Mouse.getY() - dy, Display.getHeight()));
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException error) {
            disabled = true;
            disablePanel();
            if (bridge != null) {
                bridge.destroy();
            }
            System.err.println(PREFIX + "Touch disabled: " + error);
        }
    }

    private void updatePanel(Object screen, Object player) {
        if (screen != menuScreen)
            menuScreen = null;
        if (panel == null || guiMirror == null)
            return;
        try {
            long now = System.nanoTime();
            boolean live = bridge != null && bridge.isAlive();
            if (!panel.ensureConnected(now)) {
                panelReady = false;
                return;
            }
            panelReady = panel.isReady();
            if (screen != null && live) {
                menuScreen = screen;
                if (screen != lastScreen)
                    guiMirror.screenChanged(screen);
                return;
            }
            if (screen == null && player == null && live && guiMirror.isWorldLoading()) {
                guiMirror.renderLoadingDirt(panel);
                return;
            }
            if (screen == null && player != null && live) {
                if (guiMirror.isWorldLoading()) {
                    guiMirror.endWorldLoad();
                    guiMirror.invalidateWorld();
                }
                if (lastScreen != null)
                    guiMirror.invalidateWorld();
                if (guiMirror.renderWorldPanel(player, panelState, panel)) {
                    panelReady = panel.isReady();
                } else {
                    disablePanel();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            System.err.println(PREFIX + "Lower panel disabled: " + error);
            disablePanel();
        }
    }

    private void disablePanel() {
        panelReady = false;
        menuMode = false;
        menuScreen = null;
        if (guiMirror != null) {
            guiMirror.disposeFbo();
            guiMirror = null;
        }
        if (panel != null) {
            panel.dispose();
            panel = null;
        }
    }

    @SubscribeEvent
    public void overlay(RenderGameOverlayEvent.Pre event) {
        if (!panelReady)
            return;
        if (hudLayout != null) {
            hudLayout.pre(event);
        } else if (event.type == RenderGameOverlayEvent.ElementType.HOTBAR) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void overlayPost(RenderGameOverlayEvent.Post event) {
        if (hudLayout != null) {
            hudLayout.post();
        }
    }

    @SubscribeEvent
    public void actionPre(GuiScreenEvent.ActionPerformedEvent.Pre event) {
        if (guiMirror == null || panel == null || client == null)
            return;
        try {
            Object gui = client.eventGui.get(event);
            Object btn = GuiScreenEvent.ActionPerformedEvent.class.getField("button").get(event);
            if (guiMirror.isWorldLaunchAction(gui, btn)) {
                guiMirror.beginWorldLoad(panel);
            }
        } catch (ReflectiveOperationException ignored) {
        }
    }

    @SubscribeEvent
    public void initGui(GuiScreenEvent.InitGuiEvent.Post event) {
        if (menuCleaner == null || client == null)
            return;
        try {
            Object gui = client.eventGui.get(event);
            menuCleaner.cleanScreen(gui, event.buttonList);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    @SubscribeEvent
    public void inventory(GuiScreenEvent.DrawScreenEvent.Pre event) {
        if (panel == null || bridge == null || !bridge.isAlive() || client == null || guiMirror == null)
            return;
        Object gui;
        try {
            gui = client.eventGui.get(event);
            if (gui == null)
                return;
        } catch (ReflectiveOperationException ignored) {
            return;
        }
        if (panel.ensureConnected(System.nanoTime())) {
            if (menuScreen != gui) {
                menuScreen = gui;
                guiMirror.screenChanged(gui);
            }
            try {
                if (guiMirror.render(gui, panelState, panel, event.mouseX, event.mouseY, event.renderPartialTicks)) {
                    panelReady = panel.isReady();
                    event.setCanceled(true);
                } else {
                    disablePanel();
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                System.err.println(PREFIX + "Menu mirror failed: " + error);
                disablePanel();
            }
        }
    }

    private static int clamp(int value, int limit) {
        return Math.max(0, Math.min(value, limit - 1));
    }

    private void startBridge(Path port) throws IOException {
        Path config = port.resolve("conf/rgds-touch.conf");
        String gainX = "100";
        String gainY = "100";
        String swap = "0";
        boolean usePanel = false;
        String rotation = "0";
        if (Files.isRegularFile(config)) {
            List<String> lines = Files.readAllLines(config);
            for (String line : lines) {
                String[] pair = line.trim().split("=", 2);
                if (pair.length != 2) {
                    continue;
                }
                switch (pair[0]) {
                    case "gain_x": gainX = pair[1]; break;
                    case "gain_y": gainY = pair[1]; break;
                    case "swap_axes": swap = pair[1]; break;
                    case "panel": usePanel = "on".equals(pair[1]); break;
                    case "panel_rotation": rotation = pair[1]; break;
                    default: break;
                }
            }
        }

        if (usePanel) {
            try {
                int angle = Integer.parseInt(rotation);
                if (angle != 0 && angle != 90 && angle != 180 && angle != 270)
                    throw new IllegalArgumentException("panel_rotation must be 0, 90, 180 or 270");
                panelState = new MinecraftPanel(client.game.getClass());
                guiMirror = new GuiMirror(client.game);
                boolean virtual = Boolean.getBoolean("rgds.panel.virtual");
                panel = new LowerPanel(port, virtual ? 15 : 16, 1, angle);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                System.err.println(PREFIX + "Lower panel unavailable: " + error);
            }
        }
        Path binary = port.resolve("rgds-touch/rgds-touch");
        if (!Files.isExecutable(binary) && !binary.toFile().setExecutable(true, false)) {
            throw new IOException("Cannot execute " + binary);
        }
        String owner = ManagementFactory.getRuntimeMXBean().getName().split("@", 2)[0];
        boolean extended = panel != null;
        ProcessBuilder builder = new ProcessBuilder(binary.toString(), owner, gainX, gainY, swap,
                                                    extended ? "panel" : "stream");
        builder.redirectError(port.resolve("rgds-touch.log").toFile());
        bridge = builder.start();
        bridge.getOutputStream().close();
        Runtime.getRuntime().addShutdownHook(new Thread(this::stopBridge, "RGDS touch shutdown"));
        Thread reader = new Thread(() -> readBridge(extended), "RGDS touch input");
        reader.setDaemon(true);
        reader.start();
    }

    private void readBridge(boolean extended) {
        try (DataInputStream events = new DataInputStream(bridge.getInputStream())) {
            while (true) {
                int dx = Integer.reverseBytes(events.readInt());
                int dy = Integer.reverseBytes(events.readInt());
                if (extended) {
                    int x = Integer.reverseBytes(events.readInt());
                    int y = Integer.reverseBytes(events.readInt());
                    int status = Integer.reverseBytes(events.readInt());
                    if (menuMode) {
                        menuTouches.offer(x, y, status);
                    } else if (tap.accept(x, y, status)) {
                        motion.add(dx, dy);
                    }
                } else {
                    motion.add(dx, dy);
                }
            }
        } catch (EOFException expected) {
            System.err.println(PREFIX + "Touch stream closed. See rgds-touch.log.");
        } catch (IOException error) {
            System.err.println(PREFIX + "Touch stream error: " + error);
            bridge.destroy();
        }
    }

    private void stopBridge() {
        bridge.destroy();
        try {
            if (!bridge.waitFor(250, TimeUnit.MILLISECONDS)) {
                bridge.destroyForcibly();
            }
        } catch (InterruptedException interrupted) {
            bridge.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    private static final class TouchQueue {
        private final long[] ring = new long[64];
        private int head, tail;

        synchronized void offer(int x, int y, int status) {
            long packed = (1L << 48) | ((x & 0xFFFFL) << 32) | ((y & 0xFFFFL) << 16) | (status & 0xFFFFL);
            int next = (tail + 1) & 63;
            if (next == head)
                head = (head + 1) & 63;
            ring[tail] = packed;
            tail = next;
        }

        synchronized long poll() {
            if (head == tail)
                return 0L;
            long value = ring[head];
            head = (head + 1) & 63;
            return value;
        }

        synchronized void clear() {
            head = tail = 0;
        }
    }

    private static final class Client {
        final Object game;
        final Field screen, player, inGameFocus, settings, sensitivity, invert;
        final Field eventGui;
        final Method setAngles;

        Client() throws ReflectiveOperationException {
            Class<?> type = Class.forName("net.minecraft.client.Minecraft");
            game = method(type, "func_71410_x", "getMinecraft").invoke(null);
            screen = field(type, "field_71462_r", "currentScreen");
            player = field(type, "field_71439_g", "thePlayer");
            inGameFocus = field(type, "field_71415_G", "inGameHasFocus");
            settings = field(type, "field_71474_y", "gameSettings");
            sensitivity = field(settings.getType(), "field_74341_c", "mouseSensitivity");
            invert = field(settings.getType(), "field_74338_d", "invertMouse");
            setAngles = method(player.getType(), "func_70082_c", "setAngles", float.class, float.class);
            eventGui = GuiScreenEvent.class.getField("gui");
        }

        private static Field field(Class<?> type, String srg, String mcp) throws NoSuchFieldException {
            try {
                return type.getField(srg);
            } catch (NoSuchFieldException unused) {
                return type.getField(mcp);
            }
        }

        private static Method method(Class<?> type, String srg, String mcp, Class<?>... args)
                throws NoSuchMethodException {
            try {
                return type.getMethod(srg, args);
            } catch (NoSuchMethodException unused) {
                return type.getMethod(mcp, args);
            }
        }
    }
}
