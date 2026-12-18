/* SPDX-License-Identifier: MIT */
package rgds.render;

/** Implemented on net.minecraft.client.renderer.RenderBlocks via ASM for zero-reflection meshing. */
public interface IRgdsRenderBlocks {
    boolean rgdsRenderBlock(Object block, int x, int y, int z);

    void rgdsSetAllFaces(boolean v);

    void rgdsSetFlipTexture(boolean v);
}
