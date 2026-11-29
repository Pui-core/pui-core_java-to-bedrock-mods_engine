package dev.puicore.modbridge.platform.fabric;

import static dev.puicore.modbridge.platform.fabric.JourneyMapServerPlugin.MOD_ID;
import static dev.puicore.modbridge.platform.fabric.JourneyMapServerPlugin.api;
import static net.minecraft.commands.Commands.literal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import journeymap.api.v2.common.waypoint.Waypoint;
import journeymap.api.v2.common.waypoint.WaypointFactory;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;

final class JourneyMapBedrock {
    private static final String COMMAND = "jmbe";
    private static final int PAGE_SIZE = 12;
    private static final int PERSONAL_LIMIT = 128;
    private static final String DEATH_GROUP = "journeymap_death";
    private static final String DEATH_NAME_KEY = "jm.waypoint.deathpoint";
    private static final int COORDINATE_LIMIT = 29_999_984;
    private static final int HEIGHT_LIMIT = 4096;
    private static final long FORM_LIFETIME = Duration.ofMinutes(2).toNanos();

    static void install() {
        JourneyMapViews.install();
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(literal(COMMAND)
                        .requires(source -> source.getEntity() instanceof ServerPlayer player
                                && api() != null && connection(player) != null)
                        .executes(context -> open(context.getSource().getPlayerOrException()))
                        .then(literal("web").executes(context -> {
                            var player = context.getSource().getPlayerOrException();
                            return JourneyMapViews.openWeb(player, connection(player));
                        }))
                        .then(literal("map").executes(context -> {
                            var player = context.getSource().getPlayerOrException();
                            var connection = connection(player);
                            return connection == null ? 0 : JourneyMapViews.showMap(player, connection);
                        }))));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (api() != null && connection(player) != null && rules(player).enabled()) {
                tell(player, "地図とウェイポイントを開くには /" + COMMAND);
            }
        });
    }

    static int open(ServerPlayer player) {
        GeyserConnection connection = connection(player);
        if (connection == null || api() == null) return 0;
        var rules = rules(player);
        var form = SimpleForm.builder().title("JourneyMap");
        var actions = new ArrayList<Runnable>();
        if (JourneyMapViews.hasDisplayPack(connection) && JourneyMapViews.allowed(player, rules)) {
            form.button("全画面地図");
            actions.add(() -> JourneyMapViews.showMap(player, connection));
            if (rules.minimap()) {
                form.button(JourneyMapViews.isShown(player) ? "ミニマップを隠す" : "ミニマップを表示");
                actions.add(() -> JourneyMapViews.toggle(player));
                if (JourneyMapViews.isShown(player)) {
                    int scale = JourneyMapViews.minimapScale(player);
                    if (JourneyMapViews.canZoom(player, true)) {
                        form.button("ミニマップを拡大（1 マス " + scale / 2 + " ブロックへ）");
                        actions.add(() -> zoomAndReopen(player, true));
                    }
                    if (JourneyMapViews.canZoom(player, false)) {
                        form.button("ミニマップを縮小（1 マス " + scale * 2 + " ブロックへ）");
                        actions.add(() -> zoomAndReopen(player, false));
                    }
                }
            }
        }
        if (JourneyMapViews.canOpenWeb(player, rules)) {
            form.button("Webミニマップのリンクを表示");
            actions.add(() -> JourneyMapViews.openWeb(player, connection));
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

    /** 続けて押せるよう、縮尺を変えたらメニューを開き直す。 */
    private static void zoomAndReopen(ServerPlayer player, boolean closer) {
        JourneyMapViews.zoom(player, closer);
        open(player);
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
        String name = validName(rawName);
        if (name == null) {
            return "表示できる文字で1〜32文字の名前を入力してください。";
        }
        var owner = player.getUUID();
        var api = api();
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
        return shared ? api().getGlobalWaypoints() : api().getWaypoints(player.getUUID());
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
        Waypoint point = shared ? api().getGlobalWaypoint(guid) : api().getWaypoint(player.getUUID(), guid);
        if (point == null) {
            showWaypoints(player, connection, shared, page);
            return;
        }
        Identifier dimension = Identifier.tryParse(point.getPrimaryDimension());
        boolean showCoordinates = showsCoordinates(player, point);
        var form = SimpleForm.builder().title(shortName(point))
                .content(showCoordinates ? dimension + "\nX " + point.getX() + "  Y " + point.getY() + "  Z " + point.getZ()
                        : "座標は非表示です。")
                .button("戻る");
        var actions = new ArrayList<Runnable>();
        actions.add(() -> showWaypoints(player, connection, shared, page));
        if (canTeleport(player, point)) {
            form.button("ここへテレポート");
            actions.add(() -> teleport(player, shared, guid));
        }
        if (!shared) {
            form.button("編集").button("このウェイポイントを削除");
            actions.add(() -> {
                if (allowed(player, false)) editWaypoint(player, connection, guid, page);
            });
            actions.add(() -> {
                if (allowed(player, false)) {
                    api().deletePlayerWaypoint(player.getUUID(), guid);
                    showWaypoints(player, connection, false, page);
                }
            });
        }
        form.validResultHandler(onResponse(player, connection, response -> {
            int selected = response.clickedButtonId();
            if (selected >= 0 && selected < actions.size()) {
                actions.get(selected).run();
            }
        }));
        connection.sendForm(form.build());
    }

    /** JourneyMap のテレポートの設定（有効・対象・ディメンション間）が許すときだけ出す。 */
    private static boolean canTeleport(ServerPlayer player, Waypoint point) {
        ServerLevel target = levelOf(player, point);
        if (target == null) return false;
        // 範囲の外の座標を持つ地点へは飛ばさない。JourneyMap のクライアントや API は範囲を制限しない。
        if (Math.abs((long) point.getX()) > COORDINATE_LIMIT || Math.abs((long) point.getZ()) > COORDINATE_LIMIT
                || point.getY() < target.getMinY() || point.getY() > target.getMaxY() + 1) {
            return false;
        }
        boolean op = player.level().getServer().getPlayerList().isOp(player.nameAndId());
        return JourneyMapRules.teleportAllowed(op, player.level().dimension().identifier(),
                target.dimension().identifier());
    }

    private static ServerLevel levelOf(ServerPlayer player, Waypoint point) {
        for (ServerLevel level : player.level().getServer().getAllLevels()) {
            if (level.dimension().identifier().toString().equals(point.getPrimaryDimension())) {
                return level;
            }
        }
        return null;
    }

    private static void teleport(ServerPlayer player, boolean shared, String guid) {
        if (!allowed(player, shared)) return;
        Waypoint point = shared ? api().getGlobalWaypoint(guid) : api().getWaypoint(player.getUUID(), guid);
        // 押した時点の設定で判定し直す。
        if (point == null || !canTeleport(player, point)) {
            tell(player, "このウェイポイントへはテレポートできません。");
            return;
        }
        player.teleportTo(levelOf(player, point), point.getX() + 0.5, point.getY(), point.getZ() + 0.5, Set.of(),
                player.getYRot(), player.getXRot(), false);
    }

    /** 自分のいるディメンションと、ウェイポイントのディメンションの両方が座標の表示を許すときだけ見せる。 */
    private static boolean showsCoordinates(ServerPlayer player, Waypoint point) {
        Identifier dimension = Identifier.tryParse(point.getPrimaryDimension());
        return rules(player).coordinates() && dimension != null && JourneyMapRules.read(dimension).coordinates();
    }

    /** JourneyMap のウェイポイント編集画面にあたる。名前・座標・地図への表示を変える。 */
    private static void editWaypoint(ServerPlayer player, GeyserConnection connection, String guid, int page) {
        Waypoint point = api().getWaypoint(player.getUUID(), guid);
        if (point == null) {
            showWaypoints(player, connection, false, page);
            return;
        }
        boolean coordinates = showsCoordinates(player, point);
        var form = CustomForm.builder().title("ウェイポイントを編集")
                .input("名前（32文字まで）", "", DEATH_NAME_KEY.equals(point.getName()) ? "死亡地点" : editableName(point))
                .toggle("地図に表示する", point.isEnabled() && point.showOnMap());
        if (coordinates) {
            form.input("X", "", String.valueOf(point.getX()))
                    .input("Y", "", String.valueOf(point.getY()))
                    .input("Z", "", String.valueOf(point.getZ()));
        }
        form.validResultHandler(onResponse(player, connection, response -> {
            if (!allowed(player, false)) return;
            Waypoint current = api().getWaypoint(player.getUUID(), guid);
            if (current == null || showsCoordinates(player, current) != coordinates) return;
            String name = validName(response.asInput(0));
            if (name == null) {
                tell(player, "表示できる文字で1〜32文字の名前を入力してください。");
                return;
            }
            Integer x = current.getX();
            Integer y = current.getY();
            Integer z = current.getZ();
            if (coordinates) {
                x = coordinate(response.asInput(2), COORDINATE_LIMIT);
                y = coordinate(response.asInput(3), HEIGHT_LIMIT);
                z = coordinate(response.asInput(4), COORDINATE_LIMIT);
                if (x == null || y == null || z == null) {
                    tell(player, "座標は整数で入力してください。");
                    return;
                }
            }
            // サーバー API に更新の操作はないので、同じ ID のまま入れ直す。
            // 入れ直しに失敗したら元の内容で戻し、ウェイポイントを失わないようにする。
            String oldName = current.getName();
            boolean oldEnabled = current.isEnabled();
            boolean oldOnMap = current.showOnMap();
            int oldX = current.getX();
            int oldY = current.getY();
            int oldZ = current.getZ();
            boolean shown = response.asToggle(1);
            api().deletePlayerWaypoint(player.getUUID(), guid);
            boolean updated = false;
            try {
                current.setName(name);
                current.setEnabled(shown);
                // 地図は「有効」かつ「地図に表示」の地点だけを描く。
                if (shown) current.setShowOnMap(true);
                current.setPos(x, y, z);
                api().addPlayerWaypoint(player.getUUID(), current);
                updated = api().getWaypoint(player.getUUID(), guid) != null;
            } catch (RuntimeException failure) {
                ModBridgeFabric.LOG.warn("[modbridge] JourneyMap waypoint update failed", failure);
            }
            if (!updated) {
                current.setName(oldName);
                current.setEnabled(oldEnabled);
                current.setShowOnMap(oldOnMap);
                current.setPos(oldX, oldY, oldZ);
                try {
                    api().addPlayerWaypoint(player.getUUID(), current);
                } catch (RuntimeException failure) {
                    ModBridgeFabric.LOG.error("[modbridge] JourneyMap waypoint could not be restored: {}", guid, failure);
                }
            }
            tell(player, updated ? "ウェイポイントを更新しました。" : "サーバーがウェイポイントの更新を受け付けませんでした。");
            showWaypoints(player, connection, false, page);
        }));
        connection.sendForm(form.build());
    }

    private static Integer coordinate(String text, int limit) {
        try {
            int value = Integer.parseInt(text == null ? "" : text.strip());
            return value >= -limit && value <= limit ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    /** 編集欄の初期値。そのまま送っても通るよう、使えない文字を除いて 32 文字に切る。 */
    private static String editableName(Waypoint point) {
        var name = new StringBuilder();
        point.getName().codePoints().filter(c -> !Character.isISOControl(c) && c != '§').limit(32)
                .forEach(name::appendCodePoint);
        return name.toString().strip();
    }

    private static String validName(String rawName) {
        String name = rawName == null ? "" : rawName.strip();
        boolean valid = !name.isEmpty() && name.codePointCount(0, name.length()) <= 32
                && name.codePoints().noneMatch(c -> Character.isISOControl(c) || c == '§');
        return valid ? name : null;
    }

    /** JourneyMap が登録する死亡地点。名前は翻訳キーのまま保存され、本家はクライアント側で訳して表示する。 */
    static boolean isDeathPoint(Waypoint point) {
        return DEATH_GROUP.equals(point.getGroupId());
    }

    private static String shortName(Waypoint point) {
        String name = DEATH_NAME_KEY.equals(point.getName()) ? "死亡地点" : point.getName();
        int length = Math.min(64, name.codePointCount(0, name.length()));
        return name.substring(0, name.offsetByCodePoints(0, length));
    }

    static <R> Consumer<R> onResponse(ServerPlayer player, GeyserConnection connection, Consumer<R> action) {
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

    static GeyserConnection connection(ServerPlayer player) {
        var geyser = GeyserApi.api();
        return geyser == null ? null : geyser.connectionByUuid(player.getUUID());
    }

    static JourneyMapRules rules(ServerPlayer player) {
        return JourneyMapRules.read(player.level().dimension().identifier());
    }

    private static boolean allowed(ServerPlayer player, boolean shared) {
        var rules = rules(player);
        return shared ? rules.waypoints() : rules.personal();
    }

    static void tell(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal(message));
    }
}
