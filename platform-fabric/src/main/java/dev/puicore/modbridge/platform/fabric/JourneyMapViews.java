package dev.puicore.modbridge.platform.fabric;

import static dev.puicore.modbridge.platform.fabric.JourneyMapBedrock.onResponse;
import static dev.puicore.modbridge.platform.fabric.JourneyMapBedrock.tell;
import static dev.puicore.modbridge.platform.fabric.JourneyMapPresentation.HUD_WIDTH;
import static dev.puicore.modbridge.platform.fabric.JourneyMapPresentation.MAP_HEIGHT;
import static dev.puicore.modbridge.platform.fabric.JourneyMapPresentation.MAP_WIDTH;
import static dev.puicore.modbridge.platform.fabric.JourneyMapPresentation.PERSONAL;
import static dev.puicore.modbridge.platform.fabric.JourneyMapPresentation.PLAYER;
import static dev.puicore.modbridge.platform.fabric.JourneyMapPresentation.SHARED;
import static dev.puicore.modbridge.platform.fabric.JourneyMapServerPlugin.api;
import static dev.puicore.modbridge.platform.fabric.JourneyMapTerrain.BLOCKS_PER_PIXEL;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import journeymap.api.v2.common.waypoint.Waypoint;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;
import org.geysermc.geyser.api.event.EventRegistrar;
import org.geysermc.geyser.api.event.bedrock.SessionLoadResourcePacksEvent;
import org.geysermc.geyser.api.pack.PackCodec;
import org.geysermc.geyser.api.pack.ResourcePack;
import org.geysermc.geyser.api.pack.option.ResourcePackOption;

/** ミニマップと全画面のビューポート。地形と JourneyMap の地点をプレイヤー別に描く。 */
final class JourneyMapViews {
    private static final int ZOOM_LIMIT = 32;
    private static final int HUD_BLOCKS_PER_TILE = 6;
    private static final int COORDINATE_LIMIT = 29_999_984;
    private static final int VIEW_UPDATE_TICKS = 5;
    private static final int TERRAIN_UPDATE_TICKS = 20;
    private static final Map<UUID, MiniMap> minimaps = new HashMap<>();
    private static final Map<Identifier, JourneyMapRules> rulesByDimension = new HashMap<>();
    private static final Set<GeyserConnection> packRecipients =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static GeyserApi subscribedGeyser;
    private static volatile ResourcePack displayPack;
    private static JourneyMapWeb web;

    private JourneyMapViews() {}

    static void install() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            registerPack();
            web = JourneyMapWeb.startConfigured();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID player = handler.getPlayer().getUUID();
            minimaps.remove(player);
            if (web != null) web.revoke(player);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            resetPack();
            minimaps.clear();
            rulesByDimension.clear();
            if (web != null) {
                web.close();
                web = null;
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(JourneyMapViews::updateMinimaps);
    }

    private static void registerPack() {
        resetPack();
        try {
            var geyser = GeyserApi.api();
            var folder = FabricLoader.getInstance().getConfigDir().resolve("modbridge");
            var path = JourneyMapPresentation.makePack(folder);
            var pack = ResourcePack.create(PackCodec.path(path));
            if (subscribedGeyser != geyser) {
                geyser.eventBus().subscribe(EventRegistrar.of(JourneyMapViews.class), SessionLoadResourcePacksEvent.class,
                        event -> {
                            ResourcePack current = displayPack;
                            if (current != null && GeyserApi.api() == geyser && packsRequired(geyser)) {
                                event.register(current, new ResourcePackOption<?>[0]);
                                packRecipients.add(event.connection());
                            }
                        });
                subscribedGeyser = geyser;
            }
            displayPack = pack;
            ModBridgeFabric.LOG.info("[modbridge] JourneyMap display resource pack ready: {}", path.getFileName());
            if (!packsRequired(geyser)) {
                ModBridgeFabric.LOG.warn("[modbridge] JourneyMap display needs Geyser gameplay.force-resource-packs");
            }
        } catch (IOException | RuntimeException failure) {
            ModBridgeFabric.LOG.error("[modbridge] JourneyMap display resource pack unavailable", failure);
        }
    }

    private static void resetPack() {
        displayPack = null;
        packRecipients.clear();
    }

    private static boolean packsRequired(GeyserApi geyser) {
        // 固定版 Geyser の公開 API は、パックを必須にする現在の設定を公開していない。
        return geyser instanceof GeyserImpl impl && impl.config().gameplay().forceResourcePacks();
    }

    static boolean allowed(ServerPlayer player, JourneyMapRules rules) {
        return displayPack != null && allowsSurface(player, rules) && packsRequired(GeyserApi.api());
    }

    private static boolean allowsSurface(ServerPlayer player, JourneyMapRules rules) {
        return rules.surfaceMap() && !player.level().dimensionType().hasCeiling();
    }

    static boolean hasDisplayPack(GeyserConnection connection) {
        return connection != null && packRecipients.contains(connection);
    }

    static void toggle(ServerPlayer player) {
        var rules = JourneyMapBedrock.rules(player);
        if (!allowed(player, rules) || !rules.minimap()) {
            return;
        }
        MiniMap map = minimaps.computeIfAbsent(player.getUUID(), ignored -> new MiniMap());
        map.enabled = !map.enabled;
        if (!map.enabled) {
            map.hide();
        }
        tell(player, map.enabled ? "ミニマップを表示します。" : "ミニマップを非表示にしました。");
    }

    static boolean isShown(ServerPlayer player) {
        MiniMap map = minimaps.get(player.getUUID());
        return map == null || map.enabled;
    }

    static boolean canOpenWeb(ServerPlayer player, JourneyMapRules rules) {
        return web != null && rules.minimap() && allowsSurface(player, rules)
                && player.isAlive() && !player.isSpectator();
    }

    static int openWeb(ServerPlayer player, GeyserConnection connection) {
        var rules = JourneyMapBedrock.rules(player);
        if (connection == null || !canOpenWeb(player, rules)) {
            tell(player, "現在地のWebミニマップは利用できません。");
            return 0;
        }
        tell(player, "ブラウザーでWebミニマップを開く\n" + web.open(player.getUUID(), connection));
        return 1;
    }

    private static void updateMinimaps(MinecraftServer server) {
        if ((displayPack == null && web == null) || api() == null) {
            return;
        }
        int terrainPhase = Math.floorMod(server.getTickCount(), TERRAIN_UPDATE_TICKS);
        if (terrainPhase == 0) {
            rulesByDimension.clear();
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            int playerPhase = Math.floorMod(player.getUUID().hashCode(), TERRAIN_UPDATE_TICKS);
            if (playerPhase % VIEW_UPDATE_TICKS != terrainPhase % VIEW_UPDATE_TICKS) {
                continue;
            }
            UUID id = player.getUUID();
            var connection = JourneyMapBedrock.connection(player);
            boolean nativeDisplay = hasDisplayPack(connection);
            boolean webDisplay = web != null && web.isOpen(id, connection);
            if (!nativeDisplay && !webDisplay) {
                MiniMap previous = minimaps.get(id);
                if (previous != null) previous.hide();
                continue;
            }
            var dimension = player.level().dimension().identifier();
            var rules = rulesByDimension.computeIfAbsent(dimension, JourneyMapRules::read);
            MiniMap map = minimaps.computeIfAbsent(id, ignored -> new MiniMap());
            if (!allowsSurface(player, rules) || player.isSpectator() || !player.isAlive()) {
                map.hide();
                map.scannedLevel = null;
                if (webDisplay) web.publish(id, null);
                continue;
            }
            boolean drawWeb = webDisplay && rules.minimap();
            if (webDisplay && !drawWeb) web.publish(id, null);
            boolean scanNative = nativeDisplay && allowed(player, rules);
            if (!scanNative && !drawWeb) {
                map.hide();
                continue;
            }
            JourneyMapTerrain terrain = JourneyMapTerrain.forPlayer(player);
            if (playerPhase == terrainPhase || map.scannedLevel != player.level()) {
                terrain.explore(player);
                map.scannedLevel = player.level();
            }
            if (drawWeb) {
                var viewport = centered(player, MAP_WIDTH, MAP_WIDTH);
                web.publish(id, render(player, terrain, rules, viewport));
            }
            if (!scanNative || !rules.minimap() || !map.enabled) {
                map.hide();
                continue;
            }
            var viewport = centered(player, HUD_WIDTH, HUD_WIDTH).zoom(HUD_BLOCKS_PER_TILE);
            map.show(player, render(player, terrain, rules, viewport).encode());
        }
    }

    static int showMap(ServerPlayer player, GeyserConnection connection) {
        return showMap(player, connection, centered(player, MAP_WIDTH, MAP_HEIGHT));
    }

    private static int showMap(ServerPlayer player, GeyserConnection connection, Viewport viewport) {
        JourneyMapRules rules = JourneyMapBedrock.rules(player);
        if (!hasDisplayPack(connection) || !allowed(player, rules) || player.isSpectator() || !player.isAlive()) {
            tell(player, "このディメンションでは地図を表示できません。");
            return 0;
        }
        JourneyMapTerrain terrain = JourneyMapTerrain.forPlayer(player);
        terrain.explore(player);
        String tiles = render(player, terrain, rules, viewport).encode();
        var instructions = new StringBuilder(tiles).append("北が上  •  1 マス = ").append(viewport.scale()).append(" ブロック");
        if (rules.coordinates()) instructions.append("   X ").append(viewport.x()).append("  Z ").append(viewport.z());
        var form = SimpleForm.builder().title(JourneyMapPresentation.MAP_TITLE).content(instructions.toString());
        var actions = new ArrayList<Runnable>();
        add(form, actions, "北へ", () -> showMap(player, connection, viewport.pan(0, -1)));
        add(form, actions, "南へ", () -> showMap(player, connection, viewport.pan(0, 1)));
        add(form, actions, "西へ", () -> showMap(player, connection, viewport.pan(-1, 0)));
        add(form, actions, "東へ", () -> showMap(player, connection, viewport.pan(1, 0)));
        if (viewport.scale() > BLOCKS_PER_PIXEL) {
            add(form, actions, "拡大", () -> showMap(player, connection, viewport.zoom(viewport.scale() / 2)));
        }
        if (viewport.scale() < ZOOM_LIMIT) {
            add(form, actions, "縮小", () -> showMap(player, connection, viewport.zoom(viewport.scale() * 2)));
        }
        add(form, actions, "現在地に戻る", () -> showMap(player, connection));
        add(form, actions, "メニューに戻る", () -> JourneyMapBedrock.open(player));
        form.validResultHandler(onResponse(player, connection, response -> {
            int index = response.clickedButtonId();
            if (index >= 0 && index < actions.size()) {
                actions.get(index).run();
            }
        }));
        return connection.sendForm(form.build()) ? 1 : 0;
    }

    private static void add(SimpleForm.Builder form, List<Runnable> actions, String label, Runnable action) {
        form.button(label);
        actions.add(action);
    }

    private static Viewport centered(ServerPlayer player, int width, int height) {
        return new Viewport(player.getBlockX(), player.getBlockZ(), BLOCKS_PER_PIXEL, width, height);
    }

    private static Frame render(ServerPlayer player, JourneyMapTerrain terrain, JourneyMapRules rules, Viewport viewport) {
        int[] colors = new int[viewport.width() * viewport.height()];
        int[] markers = new int[colors.length];
        for (int row = 0; row < viewport.height(); row++) {
            int z = viewport.z() + (row - viewport.height() / 2) * viewport.scale();
            for (int column = 0; column < viewport.width(); column++) {
                int x = viewport.x() + (column - viewport.width() / 2) * viewport.scale();
                colors[row * viewport.width() + column] = terrain.colorAt(x, z);
            }
        }
        String dimension = player.level().dimension().identifier().toString();
        if (rules.waypoints()) {
            for (Waypoint point : api().getGlobalWaypoints()) {
                markWaypoint(point, dimension, viewport, markers, SHARED);
            }
        }
        if (rules.personal()) {
            for (Waypoint point : api().getWaypoints(player.getUUID())) {
                markWaypoint(point, dimension, viewport, markers, PERSONAL);
            }
        }
        int angle = Math.floorMod(Math.round((player.getYRot() + 180f) / 45f), 8);
        viewport.mark(markers, player.getBlockX(), player.getBlockZ(), PLAYER + angle);
        return new Frame(viewport.width(), colors, markers);
    }

    private static void markWaypoint(Waypoint point, String dimension, Viewport viewport, int[] markers, int marker) {
        if (point.isEnabled() && point.showOnMap() && dimension.equals(point.getPrimaryDimension())) {
            viewport.mark(markers, point.getX(), point.getZ(), marker);
        }
    }

    record Frame(int width, int[] colors, int[] markers) {
        String encode() {
            return JourneyMapPresentation.encode(colors, markers);
        }
    }

    private record Viewport(int x, int z, int scale, int width, int height) {
        Viewport pan(int dx, int dz) {
            return new Viewport(clamp(x + dx * scale * width / 2), clamp(z + dz * scale * height / 2), scale, width, height);
        }

        Viewport zoom(int newScale) {
            return new Viewport(x, z, newScale, width, height);
        }

        void mark(int[] colors, int blockX, int blockZ, int marker) {
            int column = Math.floorDiv(blockX - x + scale / 2, scale) + width / 2;
            int row = Math.floorDiv(blockZ - z + scale / 2, scale) + height / 2;
            if (column >= 0 && column < width && row >= 0 && row < height) {
                colors[row * width + column] = marker;
            }
        }

        private static int clamp(int value) {
            return Math.clamp(value, -COORDINATE_LIMIT, COORDINATE_LIMIT);
        }
    }

    private static final class MiniMap {
        private boolean enabled = true;
        private ServerBossEvent overlay;
        private ServerPlayer owner;
        private ServerLevel level;
        private ServerLevel scannedLevel;
        private String text;

        void show(ServerPlayer player, String next) {
            if (owner != player || level != player.level()) {
                hide();
            }
            if (overlay == null) {
                overlay = new ServerBossEvent(UUID.randomUUID(), Component.literal(next), BossEvent.BossBarColor.WHITE,
                        BossEvent.BossBarOverlay.PROGRESS);
                overlay.setProgress(0);
                overlay.addPlayer(player);
                owner = player;
                level = player.level();
            } else if (!next.equals(text)) {
                overlay.setName(Component.literal(next));
            }
            text = next;
        }

        void hide() {
            if (overlay != null) {
                overlay.removePlayer(owner);
                overlay = null;
                owner = null;
                level = null;
                text = null;
            }
        }
    }
}
