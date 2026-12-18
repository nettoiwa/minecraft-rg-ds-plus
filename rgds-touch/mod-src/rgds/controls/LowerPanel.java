/* SPDX-License-Identifier: MIT */
package rgds.controls;

import java.nio.file.Path;


final class LowerPanel {
    private final PanelImage image = new PanelImage();
    private final int type, connector, rotation;
    private boolean connected, presented, failed, running;
    private int attempts, lastHash;
    private long nextUpdate;

    private final Object nativeLock = new Object();
    private final Object presentLock = new Object();
    private int[] pendingPixels;
    private int pendingW, pendingH;
    private boolean pendingFlipY, pendingSwapRB, hasPending, loggedPresent;
    private Thread presenter;

    LowerPanel(Path port, int type, int connector, int rotation) {
        this.type = type;
        this.connector = connector;
        this.rotation = rotation;
        System.load(port.resolve("rgds-touch/rgds-panel.so").toAbsolutePath().toString());
        Runtime.getRuntime().addShutdownHook(new Thread(this::dispose, "RGDS panel shutdown"));
    }

    synchronized void invalidate() {
        if (connected) {
            nextUpdate = 0;
            lastHash = 0;
        }
    }

    synchronized boolean due(long now) {
        return !failed && now - nextUpdate >= 0;
    }

    synchronized boolean ensureConnected(long now) {
        if (failed)
            return false;
        if (connected)
            return true;
        if (now - nextUpdate < 0)
            return false;
        connected = open(type, connector, rotation);
        if (!connected) {
            failed = ++attempts == 4;
            if (failed)
                System.err.println("[RGDS Controls] Secondary KMS scanout unavailable; leaving the upper HUD enabled.");
            nextUpdate = now + 2_000_000_000L;
            return false;
        }
        System.out.println("[RGDS Controls] Secondary KMS scanout acquired.");
        presented = false;
        return true;
    }

    synchronized boolean isReady() {
        return connected && presented && !failed;
    }

    synchronized boolean update(PanelImage.State state, long now) {
        if (!ensureConnected(now))
            return false;
        nextUpdate = now + 120_000_000L;
        int hash = state.signature();
        if (presented && lastHash == hash)
            return true;
        lastHash = hash;
        image.draw(state);
        return submitScaled(image.pixels, PanelImage.WIDTH, PanelImage.HEIGHT, false, false);
    }

    boolean submitScaled(int[] pixels, int width, int height, boolean flipY, boolean swapRB) {
        synchronized (this) {
            if (!connected || failed)
                return false;
            if (!presented) {
                if (!presentScaled(pixels, width, height, flipY, swapRB)) {
                    System.err.println("[RGDS Controls] First KMS commit failed. Restoring upper GUI.");
                    dispose();
                    return false;
                }
                presented = true;
                System.out.println("[RGDS Controls] KMS double buffer verified " + width + "x" + height);
                startPresenter();
                return true;
            }
        }
        int needed = width * height;
        synchronized (presentLock) {
            if (!running)
                return false;
            if (pendingPixels == null || pendingPixels.length < needed)
                pendingPixels = new int[needed];
            System.arraycopy(pixels, 0, pendingPixels, 0, needed);
            pendingW = width;
            pendingH = height;
            pendingFlipY = flipY;
            pendingSwapRB = swapRB;
            hasPending = true;
            presentLock.notify();
        }
        return true;
    }

    private void startPresenter() {
        synchronized (presentLock) {
            if (running)
                return;
            running = true;
            presenter = new Thread(this::presentLoop, "RGDS panel present");
            presenter.setDaemon(true);
            presenter.start();
        }
    }

    private void presentLoop() {
        int[] work = null;
        while (true) {
            int w, h;
            boolean flipY, swapRB;
            synchronized (presentLock) {
                while (running && !hasPending) {
                    try {
                        presentLock.wait();
                    } catch (InterruptedException ignored) {
                        if (!running)
                            return;
                    }
                }
                if (!running)
                    return;
                int[] swap = work;
                work = pendingPixels;
                pendingPixels = swap;
                w = pendingW;
                h = pendingH;
                flipY = pendingFlipY;
                swapRB = pendingSwapRB;
                hasPending = false;
            }
            if (work == null || w <= 0 || h <= 0)
                continue;
            boolean ok;
            synchronized (nativeLock) {
                synchronized (presentLock) { if (!running) return; }
                ok = presentScaled(work, w, h, flipY, swapRB);
            }
            if (!ok) {
                System.err.println("[RGDS Controls] Secondary KMS scanout lost; restoring the upper HUD.");
                dispose();
                return;
            }
            if (!loggedPresent) {
                loggedPresent = true;
                System.out.println("[RGDS Controls] KMS background swap verified " + w + "x" + h);
            }
        }
    }

    synchronized void dispose() {
        failed = true;
        presented = false;
        synchronized (presentLock) {
            running = false;
            hasPending = false;
            presentLock.notifyAll();
        }
        if (connected) {
            synchronized (nativeLock) { close(); }
            connected = false;
        }
    }

    private static native boolean open(int type, int connector, int rotation);
    private static native boolean present(int[] image);
    private static native boolean presentScaled(int[] image, int srcW, int srcH, boolean flipY, boolean swapRB);
    private static native void close();
}
