/* SPDX-License-Identifier: MIT */
package rgds.render;

/** Implemented on net.minecraft.block.Block via ASM for zero-reflection chunk meshing. */
public interface IRgdsBlock {
    boolean rgdsIsAir();

    boolean rgdsHasTileEntity(int meta);

    int rgdsRenderPass();

    boolean rgdsCanRenderInPass(int pass);

    int rgdsRenderType();
}
