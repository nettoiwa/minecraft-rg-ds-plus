/* SPDX-License-Identifier: MIT */
package rgds.render;

import cpw.mods.fml.relauncher.CoreModManager;
import java.io.File;
import java.util.List;

/**
 * Startup acceleration hooks for Minecraft Forge 1.7.10 on Anbernic RG DS Plus:
 * 1. Registers known non-mod classpath libraries (and vanilla 1.7.10.jar) in FML's
 *    ignored coremod/library list so ModDiscoverer skips ~10-12s of redundant ASM
 *    scanning over icu4j, guava, netty, lwjgl, and vanilla classes.
 * 2. Skips the redundant first SoundHandler.onResourceManagerReload() call during
 *    Minecraft.startGame(), avoiding double OpenAL initialization and double sounds.json
 *    parsing (-2..3s).
 * 3. Paired with MinecraftServer.initialWorldChunkLoad() ASM radius patch (192 -> 96,
 *    625 -> 169 chunks matching 6-chunk render distance, -8..9s per world load).
 */
public final class RgdsStartupOptimizer {
    public static final boolean FAST_STARTUP =
        Boolean.parseBoolean(System.getProperty("rgds.startup.fast", "true"));
    public static final boolean SKIP_LIBS_SCAN =
        Boolean.parseBoolean(System.getProperty("rgds.startup.skipLibsScan", String.valueOf(FAST_STARTUP)));
    public static final boolean SKIP_DOUBLE_SOUND =
        Boolean.parseBoolean(System.getProperty("rgds.startup.skipDoubleSound", String.valueOf(FAST_STARTUP)));
    public static final boolean FAST_SPAWN_LOAD =
        Boolean.parseBoolean(System.getProperty("rgds.startup.fastSpawnLoad", String.valueOf(FAST_STARTUP)));

    private static int soundReloadCount = 0;

    private RgdsStartupOptimizer() {}

    /**
     * Called from RgdsRenderPlugin.injectData() before ModDiscoverer.findClasspathMods().
     * Adds non-mod classpath JARs to CoreModManager.getLoadedCoremods() so FML's
     * ModDiscoverer skips opening and ASM-scanning every class inside them.
     */
    public static void registerKnownLibraries() {
        if (!SKIP_LIBS_SCAN) return;
        try {
            List<String> loaded = CoreModManager.getLoadedCoremods();
            if (loaded == null) return;
            String cp = System.getProperty("java.class.path", "");
            if (cp.isEmpty()) return;
            String[] entries = cp.split(File.pathSeparator);
            int added = 0;
            for (String entry : entries) {
                if (entry == null || entry.isEmpty()) continue;
                String norm = entry.replace('\\', '/');
                int slash = norm.lastIndexOf('/');
                String name = (slash >= 0) ? norm.substring(slash + 1) : norm;
                if (!name.endsWith(".jar")) continue;
                // Never skip Forge itself (provides mcp/FML/Forge metadata) or anything in mods/
                if (name.startsWith("forge-")) continue;
                if (norm.contains("/mods/")) continue;
                boolean isLibrary = norm.contains("/libraries/")
                    || norm.contains("/forge-libraries/")
                    || "1.7.10.jar".equals(name);
                if (isLibrary && !loaded.contains(name)) {
                    loaded.add(name);
                    added++;
                }
            }
            System.out.println("[RGDS Startup] Registered " + added
                + " non-mod classpath JARs in FML skip list (fastSpawn=" + FAST_SPAWN_LOAD
                + " skipDoubleSound=" + SKIP_DOUBLE_SOUND + ")");
        } catch (Throwable t) {
            System.err.println("[RGDS Startup] registerKnownLibraries failed: " + t);
        }
    }

    /**
     * Returns true on the very first SoundHandler.onResourceManagerReload() call
     * (fired inside Minecraft.startGame() before FML reloads resources a second time).
     */
    public static boolean shouldSkipFirstSoundReload() {
        if (!SKIP_DOUBLE_SOUND) return false;
        if (soundReloadCount == 0) {
            soundReloadCount = 1;
            System.out.println("[RGDS Startup] Skipped redundant initial SoundHandler/OpenAL init");
            return true;
        }
        soundReloadCount++;
        return false;
    }
}
