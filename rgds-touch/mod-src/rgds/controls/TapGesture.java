/* SPDX-License-Identifier: MIT */
package rgds.controls;

final class TapGesture {
    static final int PASS = 0, WORLD = 1;
    private int mode;
    private boolean waitingForLift, down, moved, camera;
    private int x, y;
    private long pending = -1L;
    private int heldAction = -1;

    synchronized void setMode(int mode, boolean reset) {
        if (this.mode != mode || reset) {
            this.mode = mode;
            waitingForLift = down;
            moved = false;
            pending = -1L;
            heldAction = -1;
        }
    }

    synchronized boolean accept(int normX, int normY, int status) {
        if (status == 2) {
            waitingForLift = true;
            down = false;
            heldAction = -1;
        } else if (status == 0) {
            if (mode == WORLD && !camera && down && !waitingForLift && !moved && heldAction < 0)
                pending = ((long) (x & 0xFFFF) << 16) | (y & 0xFFFF);
            down = false;
            waitingForLift = false;
            heldAction = -1;
        } else if (status == 1) {
            if (!down) {
                x = normX;
                y = normY;
                down = true;
                moved = false;
                int act = GuiMirror.worldPanelAction(normX, normY);
                boolean camBtn = (act == PanelImage.ATTACK || act == PanelImage.USE);
                camera = act < 0 || camBtn;
                if (mode == WORLD && (camBtn || act == PanelImage.JUMP)) {
                    heldAction = act;
                } else {
                    heldAction = -1;
                }
            } else if (Math.abs(normX - x) > 1200 || Math.abs(normY - y) > 1600) {
                moved = true;
            }
        }
        return mode == PASS || (mode == WORLD && camera && !waitingForLift && status == 1);
    }

    synchronized void waitForLift() {
        waitingForLift = down;
        moved = false;
        pending = -1L;
        heldAction = -1;
    }

    synchronized int heldAction() {
        return mode == WORLD ? heldAction : -1;
    }

    synchronized long take() {
        long result = pending;
        pending = -1L;
        return result;
    }
}
