package dev.puicore.modbridge.platform.fabric;

import static net.minecraft.commands.Commands.literal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import journeymap.api.v2.common.JourneyMapPlugin;
import journeymap.api.v2.common.waypoint.Waypoint;
import journeymap.api.v2.common.waypoint.WaypointFactory;
import journeymap.api.v2.server.IServerAPI;
import journeymap.api.v2.server.IServerPlugin;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;

@JourneyMapPlugin(apiVersion = "2.0.0")
public final class JourneyMapBedrock implements IServerPlugin {
    private static final String MOD_ID = "modbridge";
    private static final String COMMAND = "jmbe";
    private static final int PAGE_SIZE = 12;
    private static final int PERSONAL_LIMIT = 128;
    private static final long FORM_LIFETIME = Duration.ofMinutes(2).toNanos();
    private static volatile IServerAPI api;

    @Override
    public String getModId() {
        return MOD_ID;
    }

    @Override
    public void initialize(IServerAPI serverApi) {
        api = serverApi;
        ModBridgeFabric.LOG.info("[modbridge] JourneyMap server API connected");
    }

    static void install() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(literal(COMMAND)
                        .requires(source -> source.getEntity() instanceof ServerPlayer player
                                && api != null && connection(player) != null)
                        .executes(context -> open(context.getSource().getPlayerOrException()))));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (api != null && connection(player) != null && rules(player).enabled()) {
                tell(player, "地図とウェイポイントを開くには /" + COMMAND);
            }
        });
    }

    private static int open(ServerPlayer player) {
        GeyserConnection connection = connection(player);
        if (connection == null || api == null) return 0;
        var rules = rules(player);
        var form = SimpleForm.builder().title("JourneyMap");
        var actions = new ArrayList<Runnable>();
        if (rules.surfaceMap()) {
            form.button("周辺の地図を作る");
            actions.add(() -> makeMap(player));
        }
        if (rules.personal()) {
            form.button("現在地をウェイポイントに登録").button("個人ウェイポイント");
            actions.add(() -> askName(player, connection));
            actions.add(() -> showWaypoints(player, connection, false, 0));
        }
        if (rules.waypoints()) {
            form.button("共有ウェイポイント");
            actions.add(() -> showWaypoints(player, connection, true, 0));
        }
        if (actions.isEmpty()) {
            tell(player, "このディメンションでは JourneyMap を利用できません。");
            return 0;
        }
        form.validResultHandler(onResponse(player, connection, response -> {
            int selected = response.clickedButtonId();
            if (selected >= 0 && selected < actions.size()) {
                actions.get(selected).run();
            }
        }));
        return connection.sendForm(form.build()) ? 1 : 0;
    }

    private static void askName(ServerPlayer player, GeyserConnection connection) {
        if (!rules(player).personal()) return;
        var form = CustomForm.builder().title("現在地を登録").input("ウェイポイント名（32文字まで）");
        form.validResultHandler(onResponse(player, connection, response ->
                tell(player, addWaypoint(player, response.asInput(0)))));
        connection.sendForm(form.build());
    }

    static String addWaypoint(ServerPlayer player, String rawName) {
        if (!rules(player).personal()) return "このディメンションでは個人ウェイポイントを登録できません。";
        String name = rawName == null ? "" : rawName.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 32
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '§')) {
            return "表示できる文字で1〜32文字の名前を入力してください。";
        }
        var owner = player.getUUID();
        if (api.getWaypoints(owner).size() >= PERSONAL_LIMIT) {
            return "ウェイポイントが上限に達しています。";
        }
        Waypoint waypoint = WaypointFactory.createWaypoint(MOD_ID, player.blockPosition(), name,
                player.level().dimension(), true);
        api.addPlayerWaypoint(owner, waypoint);
        return api.getWaypoint(owner, waypoint.getGuid()) != null ? "ウェイポイントを登録しました。"
                : "サーバーがウェイポイントの登録を受け付けませんでした。";
    }

    private static List<Waypoint> waypoints(ServerPlayer player, boolean shared) {
        return shared ? api.getGlobalWaypoints() : api.getWaypoints(player.getUUID());
    }

    private static void showWaypoints(ServerPlayer player, GeyserConnection connection, boolean shared, int requestedPage) {
        if (!allowed(player, shared)) return;
        List<Waypoint> points = waypoints(player, shared).stream()
                .sorted(Comparator.comparing(Waypoint::getName).thenComparing(Waypoint::getGuid))
                .toList();
        int lastPage = Math.max(0, (points.size() - 1) / PAGE_SIZE);
        int page = Math.min(requestedPage, lastPage);
        int from = page * PAGE_SIZE;
        var visible = points.subList(from, Math.min(from + PAGE_SIZE, points.size()));
        var form = SimpleForm.builder().title(shared ? "共有ウェイポイント" : "個人ウェイポイント");
        if (points.isEmpty()) form.content("ウェイポイントはまだありません。");
        visible.forEach(point -> form.button(shortName(point)));
        int previous = visible.size();
        int next = previous + (page > 0 ? 1 : 0);
        int back = next + (page < lastPage ? 1 : 0);
        if (page > 0) form.button("前のページ");
        if (page < lastPage) form.button("次のページ");
        form.button("戻る");
        form.validResultHandler(onResponse(player, connection, response -> {
            int selected = response.clickedButtonId();
            if (selected >= 0 && selected < visible.size()) {
                showWaypoint(player, connection, shared, visible.get(selected).getGuid(), page);
            } else if (selected == back) {
                open(player);
            } else if (selected == previous && page > 0) {
                showWaypoints(player, connection, shared, page - 1);
            } else if (selected == next && page < lastPage) {
                showWaypoints(player, connection, shared, page + 1);
            }
        }));
        connection.sendForm(form.build());
    }

    private static void showWaypoint(ServerPlayer player, GeyserConnection connection, boolean shared, String guid, int page) {
        if (!allowed(player, shared)) return;
        Waypoint point = shared ? api.getGlobalWaypoint(guid) : api.getWaypoint(player.getUUID(), guid);
        if (point == null) {
            showWaypoints(player, connection, shared, page);
            return;
        }
        Identifier dimension = Identifier.tryParse(point.getPrimaryDimension());
        boolean showCoordinates = rules(player).coordinates() && dimension != null && JourneyMapRules.read(dimension).coordinates();
        var form = SimpleForm.builder().title(shortName(point))
                .content(showCoordinates ? dimension + "\nX " + point.getX() + "  Y " + point.getY() + "  Z " + point.getZ()
                        : "座標は非表示です。")
                .button("戻る");
        if (!shared) form.button("このウェイポイントを削除");
        form.validResultHandler(onResponse(player, connection, response -> {
            switch (response.clickedButtonId()) {
                case 0 -> showWaypoints(player, connection, shared, page);
                case 1 -> {
                    if (!shared && allowed(player, false)) {
                        api.deletePlayerWaypoint(player.getUUID(), guid);
                        showWaypoints(player, connection, false, page);
                    }
                }
                default -> { }
            }
        }));
        connection.sendForm(form.build());
    }

    private static String shortName(Waypoint point) {
        String name = point.getName();
        int length = Math.min(64, name.codePointCount(0, name.length()));
        return name.substring(0, name.offsetByCodePoints(0, length));
    }

    private static void makeMap(ServerPlayer player) {
        var rules = rules(player);
        if (!rules.surfaceMap()) return;
        ItemStack blank = player.getMainHandItem();
        if (player.isSpectator() || !blank.is(Items.MAP)) {
            tell(player, "空っぽの地図を手に持ってから、もう一度選んでください。");
            return;
        }
        var inventory = player.getInventory();
        int remainderSlot = blank.getCount() == 1 ? inventory.getSelectedSlot() : inventory.getFreeSlot();
        if (remainderSlot < 0) {
            tell(player, "地図を入れるためにインベントリを1枠空けてください。");
            return;
        }
        BlockPos pos = player.blockPosition();
        var level = player.level();
        ItemStack map = MapItem.create(level, pos.getX(), pos.getZ(), (byte) 0, true, false);
        var data = MapItem.getSavedData(map, level);
        map.set(DataComponents.CUSTOM_NAME, Component.literal("JourneyMap 周辺地図"));
        // 地図は他のプレイヤーへ渡せるため、共有ウェイポイントだけを描く。
        if (rules.waypoints()) {
            api.getGlobalWaypoints().stream()
                    .filter(point -> visibleOnMap(point, data))
                    .limit(MapItemSavedData.TRACKED_DECORATION_LIMIT - 1)
                    .forEach(point -> MapItemSavedData.addTargetDecoration(map, point.getBlockPos(),
                            MOD_ID + ":" + point.getGuid(), MapDecorationTypes.RED_MARKER));
        }
        blank.shrink(1);
        inventory.setItem(remainderSlot, blank);
        inventory.setSelectedItem(map);
        inventory.setChanged();
        player.containerMenu.broadcastChanges();
        tell(player, "周辺地図を作りました。手に持つと移動した範囲が描かれます。");
    }

    static boolean visibleOnMap(Waypoint point, MapItemSavedData data) {
        long dx = (long) point.getX() - data.centerX;
        long dz = (long) point.getZ() - data.centerZ;
        return point.isEnabled() && point.showOnMap() && point.getDimensions().contains(data.dimension.identifier().toString())
                && dx >= -64 && dx < 64 && dz >= -64 && dz < 64;
    }

    private static <R> Consumer<R> onResponse(ServerPlayer player, GeyserConnection connection, Consumer<R> action) {
        var level = player.level();
        var server = level.getServer();
        long opened = System.nanoTime();
        var used = new AtomicBoolean();
        return response -> {
            if (!used.compareAndSet(false, true)) return;
            server.execute(() -> {
                if (System.nanoTime() - opened < FORM_LIFETIME
                        && server.getPlayerList().getPlayer(player.getUUID()) == player
                        && player.isAlive() && player.level() == level && connection(player) == connection) {
                    action.accept(response);
                }
            });
        };
    }

    private static GeyserConnection connection(ServerPlayer player) {
        var geyser = GeyserApi.api();
        return geyser == null ? null : geyser.connectionByUuid(player.getUUID());
    }

    private static JourneyMapRules rules(ServerPlayer player) {
        return JourneyMapRules.read(player.level().dimension().identifier());
    }

    private static boolean allowed(ServerPlayer player, boolean shared) {
        var rules = rules(player);
        return shared ? rules.waypoints() : rules.personal();
    }

    private static void tell(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal(message));
    }
}
