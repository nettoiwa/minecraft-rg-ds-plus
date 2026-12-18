/* SPDX-License-Identifier: MIT */
package rgds.render;

/** Implemented on net.minecraft.world.chunk.storage.ExtendedBlockStorage via ASM. */
public interface IRgdsLightStorage {
    boolean rgdsIsEmpty();

    byte[] rgdsSkyNibble();

    byte[] rgdsBlkNibble();

    Object rgdsGetBlock(int lx, int ly, int lz);
}
