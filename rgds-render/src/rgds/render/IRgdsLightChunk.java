/* SPDX-License-Identifier: MIT */
package rgds.render;

/** Implemented on net.minecraft.world.chunk.Chunk via ASM for zero-reflection light & mesh access. */
public interface IRgdsLightChunk {
    Object[] rgdsStorageArrays();

    int[] rgdsHeightMap();

    void rgdsSetModified();

    boolean rgdsIsEmptyChunk();

    int rgdsGetSavedLight(Object skyBlockType, int lx, int y, int lz);

    void rgdsSetLight(Object skyBlockType, int lx, int y, int lz, int val);

    Object rgdsGetBlock(int lx, int y, int lz);

    int rgdsGetOpacity(int lx, int y, int lz);
}
