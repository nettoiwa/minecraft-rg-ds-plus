/* SPDX-License-Identifier: MIT */
package rgds.render;

/** Implemented on net.minecraft.world.ChunkCache via ASM for zero-reflection meshing. */
public interface IRgdsChunkCache {
    boolean rgdsIsExtendedEmpty();

    int rgdsGetMeta(int x, int y, int z);

    Object rgdsGetTileEntity(int x, int y, int z);
}
