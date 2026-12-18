/* SPDX-License-Identifier: MIT */
package rgds.render;

import cpw.mods.fml.relauncher.IFMLLoadingPlugin;
import java.util.Map;

@IFMLLoadingPlugin.MCVersion("1.7.10")
@IFMLLoadingPlugin.TransformerExclusions({"rgds.render."})
@IFMLLoadingPlugin.SortingIndex(1001)
public final class RgdsRenderPlugin implements IFMLLoadingPlugin {
    @Override
    public String[] getASMTransformerClass() {
        return new String[] { "rgds.render.RgdsRenderTransformer" };
    }

    @Override
    public String getModContainerClass() {
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {
        RgdsStartupOptimizer.registerKnownLibraries();
    }

    @Override
    public String getAccessTransformerClass() {
        return null;
    }
}
