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
record JourneyMapRules(boolean enabled, boolean waypoints, boolean personal, boolean coordinates, boolean surfaceMap) {
    private static final JourneyMapRules DISABLED = new JourneyMapRules(false, false, false, false, false);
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
            // 地図アイテムは他のプレイヤーにも渡せるので、全員への公開が許される範囲で作る。
            boolean surface = "ALL".equals(value(effective, "surfaceMapping", value(global, "surfaceMapping", "ALL")));
            return new JourneyMapRules(enabled, waypoints, waypoints && personal, enabled && coordinates, enabled && surface);
        } catch (IOException | JsonParseException | IllegalStateException failure) {
            ModBridgeFabric.LOG.warn("[modbridge] JourneyMap settings unavailable for {}", dimension, failure);
            return DISABLED;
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
