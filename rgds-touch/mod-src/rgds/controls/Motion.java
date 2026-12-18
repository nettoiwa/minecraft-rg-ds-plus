/* SPDX-License-Identifier: MIT */
package rgds.controls;

final class Motion {
    private boolean enabled;
    private int x, y;

    synchronized void add(int dx, int dy) {
        if (enabled) {
            x = bounded((long) x + dx);
            y = bounded((long) y + dy);
        }
    }

    private static int bounded(long value) {
        return (int) Math.max(-4096, Math.min(4096, value));
    }

    synchronized long poll(boolean receive, boolean changed) {
        long packed = receive && !changed ? ((long) x << 32) | (y & 0xffffffffL) : 0;
        enabled = receive;
        x = y = 0;
        return packed;
    }
}
