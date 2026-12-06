package me.lothcat.farmingplus;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;


public final class FarmingplusBootstrap implements PluginBootstrap {

    @Override
    public void bootstrap(BootstrapContext context) {
        URL url = FarmingplusBootstrap.class.getResource("/custom_datapack");   // leading slash matters
        if (url == null) return;                                            // no bundled datapack

        context.getLifecycleManager().registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY, event -> {
            try {
                event.registrar().discoverPack(url.toURI(), "provided");
            } catch (URISyntaxException | IOException e) {
                throw new RuntimeException(e);
            }
        });
    }
}
