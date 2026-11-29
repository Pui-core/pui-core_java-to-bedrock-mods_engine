package dev.puicore.modbridge.platform.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;

/** JourneyMap API 2.0 はサーバーの表示設定を公開していないため、6.0 の設定ファイルを参照する。 */
record JourneyMapRules(boolean enabled, boolean waypoints, boolean personal, boolean coordinates, boolean surfaceMap,
        boolean minimap, boolean playerRadar, boolean villagerRadar, boolean animalRadar, boolean mobRadar,
        int radarDistance, int radarHeight) {
    private static final JourneyMapRules DISABLED =
            new JourneyMapRules(false, false, false, false, false, false, false, false, false, false, 0, 0);
    // JourneyMap クライアントの既定と同じく、上下に離れた相手は地図に出さない。
    private static final int RADAR_HEIGHT_LIMIT = 16;
    private static final String PREFIX = "journeymap.server.";
    private static final String SUFFIX = ".config";

    static JourneyMapRules read(Identifier dimension) {
        if (dimension.getPath().contains("/")) return DISABLED;
        Path directory = FabricLoader.getInstance().getGameDir().resolve("journeymap/server/6.0");
        try {
            JsonObject global = read(directory.resolve(PREFIX + "global" + SUFFIX));
            String dimensionFile = dimension.getNamespace() + "~" + dimension.getPath();
            Path override = directory.resolve(PREFIX + dimensionFile + SUFFIX).normalize();
            if (!override.startsWith(directory.normalize())) return DISABLED;
            JsonObject dimensionConfig = readIfPresent(override);
            JsonObject defaults = readIfPresent(directory.resolve(PREFIX + "default" + SUFFIX));
            JsonObject effective = flag(dimensionConfig, "enabled", false) ? dimensionConfig
                    : flag(defaults, "enabled", false) ? defaults : global;
            boolean enabled = flag(global, "journeymapEnabled", true);
            boolean waypoints = enabled && flag(global, "allowWaypoints", true);
            boolean personal = !flag(effective, "globalWaypointsOnly", flag(global, "globalWaypointsOnly", false));
            boolean coordinates = !flag(effective, "hideCoordinates", flag(global, "hideCoordinates", false));
            // 統合版の地形表示は JourneyMap が全員に地表マッピングを許可する範囲に絞る。
            boolean surface = "ALL".equals(value(effective, "surfaceMapping", value(global, "surfaceMapping", "ALL")));
            boolean mini = flag(effective, "minimapEnabled", flag(global, "minimapEnabled", true));
            // レーダーも全員に許可された範囲に絞る。OP だけに見せる設定、地下のプレイヤーを隠す設定、
            // OP を隠す設定では、相手を見分けずに他プレイヤーの表示をやめる。
            boolean radar = enabled && "ALL".equals(value(effective, "radarEnabled", value(global, "radarEnabled", "ALL")));
            boolean players = radar && radarFlag(effective, global, "playerRadarEnabled")
                    && "ALL".equals(value(global, "worldPlayerRadar", "ALL"))
                    && "ALL".equals(value(global, "seeUndergroundPlayers", "ALL"))
                    && !flag(global, "hideOps", false);
            int distance = Math.max(0, number(global, "radarLateralDistance", 512));
            int height = Math.clamp(number(global, "radarVerticalDistance", 320), 0, RADAR_HEIGHT_LIMIT);
            return new JourneyMapRules(enabled, waypoints, waypoints && personal, enabled && coordinates, enabled && surface,
                    enabled && surface && mini, players, radar && radarFlag(effective, global, "villagerRadarEnabled"),
                    radar && radarFlag(effective, global, "animalRadarEnabled"),
                    radar && radarFlag(effective, global, "mobRadarEnabled"), distance, height);
        } catch (IOException | JsonParseException | IllegalStateException failure) {
            ModBridgeFabric.LOG.warn("[modbridge] JourneyMap settings unavailable for {}", dimension, failure);
            return DISABLED;
        }
    }

    /**
     * ウェイポイントへのテレポートを許すか。JourneyMap のサーバー設定に従い、読めないときは許さない。
     * 移動元と移動先の両方のディメンションの設定が許すときだけ許す。
     *
     * @param op 操作するプレイヤーが OP か
     */
    static boolean teleportAllowed(boolean op, Identifier from, Identifier to) {
        Path directory = FabricLoader.getInstance().getGameDir().resolve("journeymap/server/6.0");
        try {
            JsonObject global = read(directory.resolve(PREFIX + "global" + SUFFIX));
            if (!flag(global, "journeymapEnabled", true) || !flag(global, "allowWaypoints", true)) {
                return false;
            }
            boolean crossDimension = !from.equals(to);
            return teleportAllowed(directory, global, from, op, crossDimension)
                    && (!crossDimension || teleportAllowed(directory, global, to, op, true));
        } catch (IOException | JsonParseException | IllegalStateException failure) {
            ModBridgeFabric.LOG.warn("[modbridge] JourneyMap teleport settings unavailable", failure);
            return false;
        }
    }

    private static boolean teleportAllowed(Path directory, JsonObject global, Identifier dimension, boolean op,
            boolean crossDimension) throws IOException {
        JsonObject effective = effective(directory, global, dimension);
        if (effective == null || !flag(effective, "teleportEnabled", flag(global, "teleportEnabled", false))) {
            return false;
        }
        String mode = value(effective, "teleport", value(global, "teleport", "NONE"));
        boolean permitted = "ALL".equals(mode) || ("OPS".equals(mode) && op);
        return permitted && (!crossDimension
                || flag(effective, "crossDimTeleport", flag(global, "crossDimTeleport", false)));
    }

    /**
     * ディメンションに効く設定。ディメンション別、既定、全体の順で、有効になっているものを使う。
     * 設定ファイル名にできないディメンションは null。
     */
    private static JsonObject effective(Path directory, JsonObject global, Identifier dimension) throws IOException {
        if (dimension.getPath().contains("/")) return null;
        String dimensionFile = dimension.getNamespace() + "~" + dimension.getPath();
        Path override = directory.resolve(PREFIX + dimensionFile + SUFFIX).normalize();
        if (!override.startsWith(directory.normalize())) return null;
        JsonObject dimensionConfig = readIfPresent(override);
        JsonObject defaults = readIfPresent(directory.resolve(PREFIX + "default" + SUFFIX));
        return flag(dimensionConfig, "enabled", false) ? dimensionConfig
                : flag(defaults, "enabled", false) ? defaults : global;
    }

    private static boolean radarFlag(JsonObject effective, JsonObject global, String key) {
        return flag(effective, key, flag(global, key, true));
    }

    private static int number(JsonObject config, String key, int fallback) {
        try {
            return Integer.parseInt(value(config, key, String.valueOf(fallback)));
        } catch (NumberFormatException invalid) {
            throw new JsonParseException("Invalid JourneyMap setting: " + key);
        }
    }

    private static JsonObject readIfPresent(Path file) throws IOException {
        return Files.notExists(file) ? new JsonObject() : read(file);
    }

    private static JsonObject read(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static String value(JsonObject config, String key, String fallback) {
        var value = config.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive()) throw new JsonParseException("Invalid JourneyMap setting: " + key);
        return value.getAsString();
    }

    private static boolean flag(JsonObject config, String key, boolean fallback) {
        return switch (value(config, key, String.valueOf(fallback))) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new JsonParseException("Invalid JourneyMap setting: " + key);
        };
    }
}
