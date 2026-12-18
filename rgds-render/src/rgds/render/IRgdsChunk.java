/* SPDX-License-Identifier: MIT */
package rgds.render;

/** Implemented on net.minecraft.client.renderer.WorldRenderer via ASM for O(1) VBO access. */
public interface IRgdsChunk {
    int rgdsGetChunkId();

    void rgdsSetChunkId(int id);

    int rgdsGetVbo(int pass);

    int rgdsGetQuads(int pass);

    void rgdsSetPass(int pass, int vbo, int quads);

    int rgdsPosX();

    int rgdsPosY();

    int rgdsPosZ();

    int rgdsPosXPlus();

    int rgdsPosZPlus();

    boolean rgdsInFrustum();

    void rgdsSetInFrustum(boolean inFrustum);

    boolean rgdsSkipPass(int pass);

    boolean rgdsNeedsUpdate();

    void rgdsClearNeedsUpdate();

    void rgdsUpdateRenderer(Object entityLivingBase);

    float rgdsDistSq(Object entity);
}
