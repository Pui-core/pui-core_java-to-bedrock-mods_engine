package dev.puicore.modbridge.platform.fabric;

import journeymap.api.v2.common.JourneyMapPlugin;
import journeymap.api.v2.server.IServerAPI;
import journeymap.api.v2.server.IServerPlugin;
import net.fabricmc.loader.api.FabricLoader;

@JourneyMapPlugin(apiVersion = "2.0.0", dependencies = "geyser-fabric")
public final class JourneyMapServerPlugin implements IServerPlugin {
    static final String MOD_ID = "modbridge";
    private static final String JOURNEYMAP_VERSION = "26.3-6.0.11";
    private static volatile IServerAPI api;

    @Override
    public String getModId() {
        return MOD_ID;
    }

    @Override
    public void initialize(IServerAPI serverApi) {
        if (supportsInstalledVersion()) {
            api = serverApi;
            ModBridgeFabric.LOG.info("[modbridge] JourneyMap server API connected");
        }
    }

    static boolean supportsInstalledVersion() {
        return FabricLoader.getInstance().getModContainer("journeymap")
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString().equals(JOURNEYMAP_VERSION))
                .orElse(false);
    }

    static IServerAPI api() {
        return api;
    }
}
