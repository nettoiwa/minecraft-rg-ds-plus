/* SPDX-License-Identifier: MIT */
package rgds.render;

/** Implemented on net.minecraft.world.World via ASM for zero-reflection light & chunk access. */
public interface IRgdsLightWorld {
    boolean rgdsIsRemote();

    boolean rgdsHasNoSky();

    boolean rgdsChunkExists(int cx, int cz);

    Object rgdsGetChunk(int cx, int cz);

    int[] rgdsLightQueue();

    void rgdsMarkRangeRender(int x1, int y1, int z1, int x2, int y2, int z2);

    int rgdsBlockLightVal(Object block, int x, int y, int z);

    int rgdsBlockLightOpacity(Object block, int x, int y, int z);
}
