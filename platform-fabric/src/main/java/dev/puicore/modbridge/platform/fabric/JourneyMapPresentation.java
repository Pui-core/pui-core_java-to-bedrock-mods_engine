package dev.puicore.modbridge.platform.fabric;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import net.minecraft.world.level.material.MapColor;

/** 探索タイルから Bedrock の画像コントロールが読む色と目印の PNG を用意する。 */
final class JourneyMapPresentation {
    /** 地図データの印。標準のボスバーとフォームから地図用の文字列を見分ける。 */
    static final String FRAME_PREFIX = "PMBJM5";
    static final String MAP_TITLE = "JourneyMap 地図";
    // 固定 Geyser はボスバー名を 256 文字に制限する。1 本に 23×5 マスを 2 桁ずつ載せると、
    // 接頭辞・詰め物・向きの 1 桁を合わせて 242 文字。4 本を縦に並べて 23×20 マスにする。
    static final int HUD_WIDTH = 23;
    static final int HUD_BAND_ROWS = 5;
    static final int HUD_BANDS = 4;
    static final int HUD_HEIGHT = HUD_BAND_ROWS * HUD_BANDS;
    static final int MAP_WIDTH = 19;
    static final int MAP_HEIGHT = 15;
    /** 目印の番号。1〜8 は自分の向き（北から45度刻み）。 */
    static final int PLAYER = 1;
    static final int PERSONAL = 9;
    static final int SHARED = 10;
    static final int OTHER_PLAYER = 11;
    static final int HOSTILE = 12;
    static final int ANIMAL = 13;
    static final int VILLAGER = 14;
    private static final int IMAGE_SIZE = 16;
    private static final int HUD_TILE = 4;
    private static final int MAP_TILE = 8;
    private static final int PREFIX_LENGTH = FRAME_PREFIX.length() + 2;
    // 実機では接頭辞の直後（8〜10 文字目）を読む画像だけが正しく選ばれなかった。
    // 画像が読む文字は 11 文字目以降に置き、間を '0' で埋める。
    private static final int DATA_START = 12;
    private static final String MAP_PREFIX = FRAME_PREFIX + "m_";
    // 画像名の末尾 1 文字。大文字と小文字を区別しない環境でも重ならない 36 文字に限る。
    private static final String SYMBOLS = "0123456789abcdefghijklmnopqrstuvwxyz";
    // 下の層は地図色 1〜35、上の層は 36〜63 と目印 6 種を選ぶ。'0' は透明。
    private static final int BASE_COLORS = SYMBOLS.length() - 1;
    private static final int COLOR_COUNT = 64;
    private static final int FIRST_MARK_SYMBOL = COLOR_COUNT - BASE_COLORS;
    private static final String TEXTURES = "textures/modbridge/journeymap/";
    private static final int[] BASE_SUBSTITUTE = new int[COLOR_COUNT];

    static {
        // 目印は上の層を使う。上の層の色のマスに目印が重なるときは、下の層で最も近い色を敷く。
        for (int color = BASE_COLORS + 1; color < COLOR_COUNT; color++) {
            int best = 1;
            for (int candidate = 2; candidate <= BASE_COLORS; candidate++) {
                if (distance(terrainRgb(color), terrainRgb(candidate)) < distance(terrainRgb(color), terrainRgb(best))) {
                    best = candidate;
                }
            }
            BASE_SUBSTITUTE[color] = best;
        }
    }

    private JourneyMapPresentation() {}

    static int terrainRgb(int color) {
        return color == 0 ? 0x182128 : MapColor.byId(color).col;
    }

    /** ミニマップをボスバー 1 本ずつの文字列に分ける。 */
    static String[] encodeHud(int[] colors, int[] markers) {
        int perBand = HUD_WIDTH * HUD_BAND_ROWS;
        int center = HUD_HEIGHT / 2 * HUD_WIDTH + HUD_WIDTH / 2;
        var bands = new String[HUD_BANDS];
        for (int band = 0; band < HUD_BANDS; band++) {
            var frame = new StringBuilder(DATA_START + perBand * 2);
            frame.append(FRAME_PREFIX).append((char) ('a' + band)).append('_');
            frame.repeat('0', DATA_START - 1 - PREFIX_LENGTH);
            // 自分の矢印は中央のマスに固定し、向きだけをマスの直前の 1 桁で送る。
            frame.append(center / perBand == band ? arrow(markers[center]) : '0');
            for (int index = band * perBand; index < (band + 1) * perBand; index++) {
                appendTile(frame, colors[index], markers[index]);
            }
            bands[band] = frame.toString();
        }
        return bands;
    }

    static String encodeMap(int[] colors, int[] markers) {
        var frame = new StringBuilder(DATA_START + colors.length * 3);
        frame.append(MAP_PREFIX);
        frame.repeat('0', DATA_START - PREFIX_LENGTH);
        for (int index = 0; index < colors.length; index++) {
            appendTile(frame, colors[index], markers[index]);
            frame.append(arrow(markers[index]));
        }
        return frame.toString();
    }

    private static void appendTile(StringBuilder frame, int color, int marker) {
        boolean known = color > 0 && color < COLOR_COUNT;
        boolean marked = marker >= PERSONAL && marker <= VILLAGER;
        boolean upper = known && color > BASE_COLORS;
        int base = !known ? 0 : !upper ? color : marked ? BASE_SUBSTITUTE[color] : 0;
        int over = marked ? FIRST_MARK_SYMBOL + marker - PERSONAL : upper ? color - BASE_COLORS : 0;
        frame.append(SYMBOLS.charAt(base)).append(SYMBOLS.charAt(over));
    }

    private static char arrow(int marker) {
        return marker >= PLAYER && marker < PLAYER + 8 ? SYMBOLS.charAt(marker) : '0';
    }

    private static int distance(int a, int b) {
        int red = (a >> 16 & 255) - (b >> 16 & 255);
        int green = (a >> 8 & 255) - (b >> 8 & 255);
        int blue = (a & 255) - (b & 255);
        return red * red + green * green + blue * blue;
    }

    static Path makePack(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path archive = directory.resolve("journeymap-display.mcpack");
        Path temporary = Files.createTempFile(directory, "journeymap-display-", ".tmp");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
                addEntry(zip, "manifest.json");
                try (var manifest = openTemplate("manifest.json")) {
                    manifest.transferTo(zip);
                }
                zip.closeEntry();
                writeUi(zip, "ui/hud_screen.json", "#bossName", HUD_WIDTH, HUD_BAND_ROWS, HUD_TILE, false);
                writeUi(zip, "ui/server_form.json", "#form_text", MAP_WIDTH, MAP_HEIGHT, MAP_TILE, true);
                writePng(zip, "textures/modbridge/journeymap_background.png", draw(canvas -> fill(canvas, 0x121c24)));
                var transparent = draw(canvas -> {});
                writePng(zip, TEXTURES + "base_0.png", transparent);
                writePng(zip, TEXTURES + "over_0.png", transparent);
                writePng(zip, TEXTURES + "arrow_0.png", transparent);
                for (int color = 1; color < COLOR_COUNT; color++) {
                    int rgb = terrainRgb(color);
                    String name = color <= BASE_COLORS ? "base_" + SYMBOLS.charAt(color)
                            : "over_" + SYMBOLS.charAt(color - BASE_COLORS);
                    writePng(zip, TEXTURES + name + ".png", draw(canvas -> fill(canvas, rgb)));
                }
                for (int direction = 0; direction < 8; direction++) {
                    double angle = direction * Math.PI / 4;
                    writePng(zip, TEXTURES + "arrow_" + SYMBOLS.charAt(PLAYER + direction) + ".png",
                            draw(canvas -> arrow(canvas, angle)));
                }
                writeMark(zip, PERSONAL, canvas -> {
                    canvas.setColor(new Color(0x49273e));
                    canvas.fillPolygon(new int[] {8, 16, 8, 0}, new int[] {0, 8, 16, 8}, 4);
                    canvas.setColor(new Color(0xff98d2));
                    canvas.fillPolygon(new int[] {8, 14, 8, 2}, new int[] {2, 8, 14, 8}, 4);
                });
                writeMark(zip, SHARED, canvas -> {
                    dot(canvas, 0x123c39, 0x7ef0de);
                    canvas.setColor(new Color(0x123c39));
                    canvas.fillOval(6, 6, 4, 4);
                });
                writeMark(zip, OTHER_PLAYER, canvas -> {
                    canvas.setColor(new Color(0x1c2530));
                    canvas.fillRect(0, 0, 16, 16);
                    canvas.setColor(new Color(0xffffff));
                    canvas.fillRect(2, 2, 12, 12);
                });
                writeMark(zip, HOSTILE, canvas -> dot(canvas, 0x4a0d0d, 0xff3b30));
                writeMark(zip, ANIMAL, canvas -> dot(canvas, 0x1d3d12, 0x9dff4a));
                writeMark(zip, VILLAGER, canvas -> dot(canvas, 0x33204d, 0xc88cff));
            }
            Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING);
            return archive;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeMark(ZipOutputStream zip, int marker, Consumer<Graphics2D> shape) throws IOException {
        writePng(zip, TEXTURES + "over_" + SYMBOLS.charAt(FIRST_MARK_SYMBOL + marker - PERSONAL) + ".png", draw(shape));
    }

    /**
     * マスごとの画像コントロールを並べる。全画面地図はマスごとに自分の矢印の層を持ち、
     * ミニマップは先頭の 1 桁で向きを受ける矢印を中央に 1 つだけ置く。
     */
    private static void writeUi(ZipOutputStream zip, String file, String bindingName, int width, int height, int size,
            boolean arrowPerTile) throws IOException {
        JsonObject ui;
        try (var input = new InputStreamReader(openTemplate(file), StandardCharsets.UTF_8)) {
            ui = JsonParser.parseReader(input).getAsJsonObject();
        }
        int tokenLength = arrowPerTile ? 3 : 2;
        JsonObject canvas = ui.getAsJsonObject("modbridge_journeymap_canvas");
        canvas.add("size", pair(width * size, height * size));
        var controls = new JsonArray();
        for (int index = 0; index < width * height; index++) {
            int offset = DATA_START + index * tokenLength;
            int x = index % width * size;
            int y = index / width * size;
            // 実機で表示できた目印と同じく、画像名は固定の名前と動的な 1 文字だけで決める。
            controls.add(image("base_" + index, bindingName, "base_", offset, x, y, size, 0));
            controls.add(image("over_" + index, bindingName, "over_", offset + 1, x, y, size, 1));
            if (arrowPerTile) {
                controls.add(image("arrow_" + index, bindingName, "arrow_", offset + 2, x, y, size, 2));
            }
        }
        if (!arrowPerTile) {
            // 中央のマスは、縦の中央から始まる帯の先頭行にある。矢印はその帯だけに表示する。
            int arrowSize = size * 2;
            var arrow = image("arrow", bindingName, "arrow_", DATA_START - 1,
                    width / 2 * size + (size - arrowSize) / 2, (size - arrowSize) / 2, arrowSize, 3);
            char centerBand = (char) ('a' + HUD_BANDS / 2);
            var shown = new JsonObject();
            shown.addProperty("binding_type", "view");
            shown.addProperty("source_property_name",
                    "(not ((" + bindingName + " - '" + FRAME_PREFIX + centerBand + "_') = " + bindingName + "))");
            shown.addProperty("target_property_name", "#visible");
            arrow.getAsJsonObject("arrow").getAsJsonArray("bindings").add(shown);
            controls.add(arrow);
        }
        canvas.add("controls", controls);
        var caption = ui.getAsJsonObject("modbridge_journeymap_caption");
        if (caption != null) {
            int end = DATA_START + width * height * tokenLength;
            caption.getAsJsonArray("bindings").get(1).getAsJsonObject()
                    .addProperty("source_property_name", "(" + bindingName + " - " + prefix(bindingName, end) + ")");
        }
        addEntry(zip, file);
        zip.write(new Gson().toJson(ui).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static JsonObject image(String name, String source, String asset, int tokenOffset,
            int x, int y, int size, int layer) {
        var image = new JsonObject();
        image.addProperty("type", "image");
        image.addProperty("texture", "#texture");
        image.addProperty("allow_debug_missing_texture", false);
        image.addProperty("anchor_from", "top_left");
        image.addProperty("anchor_to", "top_left");
        image.addProperty("layer", layer);
        image.add("size", pair(size, size));
        image.add("offset", pair(x, y));
        var capture = new JsonObject();
        capture.addProperty("binding_name", source);
        capture.addProperty("binding_condition", "always_when_visible");
        if (source.equals("#bossName")) {
            capture.addProperty("binding_type", "collection");
            capture.addProperty("binding_collection_name", "boss_bars");
        }
        var select = new JsonObject();
        select.addProperty("binding_type", "view");
        select.addProperty("binding_condition", "always_when_visible");
        select.addProperty("source_property_name", "('" + TEXTURES + asset + "' + " + character(source, tokenOffset) + ")");
        select.addProperty("target_property_name", "#texture");
        var bindings = new JsonArray();
        bindings.add(capture);
        bindings.add(select);
        image.add("bindings", bindings);
        var control = new JsonObject();
        control.add(name, image);
        return control;
    }

    private static String character(String source, int offset) {
        // 接頭辞を含む隣り合う二つの切り出しを引いて、指定位置の一文字を得る。
        return "(" + prefix(source, offset + 1) + " - " + prefix(source, offset) + ")";
    }

    private static String prefix(String source, int length) {
        return "('%." + length + "s' * " + source + ")";
    }

    private static JsonArray pair(int a, int b) {
        var pair = new JsonArray();
        pair.add(a);
        pair.add(b);
        return pair;
    }

    private static InputStream openTemplate(String name) throws IOException {
        var input = JourneyMapPresentation.class.getResourceAsStream("/journeymap-display/" + name);
        if (input == null) {
            throw new IOException("JourneyMap パックのファイルが見つかりません: " + name);
        }
        return input;
    }

    private static void addEntry(ZipOutputStream zip, String name) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
        zip.putNextEntry(entry);
    }

    private static void writePng(ZipOutputStream zip, String file, BufferedImage image) throws IOException {
        addEntry(zip, file);
        ImageIO.write(image, "png", zip);
        zip.closeEntry();
    }

    private static BufferedImage draw(Consumer<Graphics2D> draw) {
        var image = new BufferedImage(IMAGE_SIZE, IMAGE_SIZE, BufferedImage.TYPE_INT_ARGB);
        var canvas = image.createGraphics();
        try {
            draw.accept(canvas);
        } finally {
            canvas.dispose();
        }
        return image;
    }

    private static void fill(Graphics2D canvas, int rgb) {
        canvas.setColor(new Color(rgb));
        canvas.fillRect(0, 0, IMAGE_SIZE, IMAGE_SIZE);
    }

    private static void dot(Graphics2D canvas, int edge, int fill) {
        canvas.setColor(new Color(edge));
        canvas.fillOval(0, 0, 16, 16);
        canvas.setColor(new Color(fill));
        canvas.fillOval(2, 2, 12, 12);
    }

    private static void arrow(Graphics2D canvas, double angle) {
        canvas.translate(8, 8);
        canvas.rotate(angle);
        int[] x = {0, -6, 0, 6};
        int[] y = {-7, 6, 3, 6};
        canvas.setColor(new Color(0xffe579));
        canvas.fillPolygon(x, y, x.length);
        canvas.setColor(new Color(0x342521));
        canvas.drawPolygon(x, y, x.length);
    }
}
