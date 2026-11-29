package dev.puicore.modbridge.platform.fabric;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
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
    // 固定 Geyser はボスバー名を 256 文字に制限する。1 本に 21×5 マスを 2 桁ずつ載せると、
    // 接頭辞と向きの 1 桁を合わせて 219 文字。4 本を縦に並べて 21×20 マスにし、円形に切り抜く。
    static final int HUD_WIDTH = 21;
    static final int HUD_BAND_ROWS = 5;
    static final int HUD_BANDS = 4;
    static final int HUD_HEIGHT = HUD_BAND_ROWS * HUD_BANDS;
    /** 地図の帯に続く、時刻・座標・バイオームの表示用の 1 本。 */
    static final int HUD_BARS = HUD_BANDS + 1;
    // 上の情報欄の文字数。UI は接頭辞に続くこの文字数を上に、残りを下に表示する。
    private static final int TIME_SLOT_LENGTH = 16;
    // 円の中心は自分の矢印（中央マスの中心）、半径は UI 上の 40px。hud_screen.json の枠画像と合わせる。
    private static final int HUD_RADIUS = 40;
    private static final int FRAME_IMAGE_SIZE = 672;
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
    // Geyser はボスバー名の先頭に書式の初期化コード「§r」を足す。UI の '%.Ns' はバイト数で切るため、
    // ボスバー名を読む式は 3 バイト後ろへずらす。フォームの本文には付かない。
    private static final int BOSS_NAME_SHIFT = 3;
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

    /** 地図アイテムと同じ明るさの段階。平らな面 220/255、暗い面 180/255、明るい面はそのまま。 */
    static int shadedRgb(int color, int shade) {
        int rgb = terrainRgb(color);
        int level = color == 0 || shade == JourneyMapTerrain.SHADE_LIGHT ? 255
                : shade == JourneyMapTerrain.SHADE_DARK ? 180 : 220;
        return ((rgb >> 16 & 255) * level / 255) << 16 | ((rgb >> 8 & 255) * level / 255) << 8 | (rgb & 255) * level / 255;
    }

    /** ミニマップをボスバー 1 本ずつの文字列に分ける。 */
    static String[] encodeHud(int[] colors, int[] markers) {
        int perBand = HUD_WIDTH * HUD_BAND_ROWS;
        int center = HUD_HEIGHT / 2 * HUD_WIDTH + HUD_WIDTH / 2;
        var bands = new String[HUD_BANDS];
        for (int band = 0; band < HUD_BANDS; band++) {
            var frame = new StringBuilder(PREFIX_LENGTH + 1 + perBand * 2);
            frame.append(FRAME_PREFIX).append((char) ('a' + band)).append('_');
            // 自分の矢印は中央のマスに固定し、向きだけをマスの直前の 1 桁で送る。
            frame.append(center / perBand == band ? arrow(markers[center]) : '0');
            for (int index = band * perBand; index < (band + 1) * perBand; index++) {
                boolean inside = insideCircle(index % HUD_WIDTH, index / HUD_WIDTH);
                appendTile(frame, inside ? colors[index] : 0, inside ? markers[index] : 0);
            }
            bands[band] = frame.toString();
        }
        return bands;
    }

    /** マスの四隅がすべて円に入るときだけ描く。枠の外へはみ出すマスを出さない。 */
    private static boolean insideCircle(int column, int row) {
        double centerX = (HUD_WIDTH / 2 + 0.5) * HUD_TILE;
        double centerY = (HUD_HEIGHT / 2 + 0.5) * HUD_TILE;
        double x = Math.max(Math.abs(column * HUD_TILE - centerX), Math.abs((column + 1) * HUD_TILE - centerX));
        double y = Math.max(Math.abs(row * HUD_TILE - centerY), Math.abs((row + 1) * HUD_TILE - centerY));
        return x * x + y * y <= HUD_RADIUS * HUD_RADIUS;
    }

    /** 上の情報欄（時刻）と下の情報欄（座標・バイオーム）を 1 本のボスバー名にまとめる。 */
    static String encodeInfo(String time, String position) {
        String clipped = time.length() > TIME_SLOT_LENGTH ? time.substring(0, TIME_SLOT_LENGTH) : time;
        int left = (TIME_SLOT_LENGTH - clipped.length()) / 2;
        String slot = " ".repeat(left) + clipped + " ".repeat(TIME_SLOT_LENGTH - clipped.length() - left);
        String text = FRAME_PREFIX + (char) ('a' + HUD_BANDS) + "_" + slot + position;
        return text.length() > 256 ? text.substring(0, 256) : text;
    }

    static String encodeMap(int[] colors, int[] markers) {
        var frame = new StringBuilder(PREFIX_LENGTH + colors.length * 3);
        frame.append(MAP_PREFIX);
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
                writeUi(zip, "ui/hud_screen.json", "#bossName", HUD_WIDTH, HUD_BAND_ROWS, HUD_TILE, false,
                        BOSS_NAME_SHIFT);
                writeUi(zip, "ui/server_form.json", "#form_text", MAP_WIDTH, MAP_HEIGHT, MAP_TILE, true, 0);
                writePng(zip, "textures/modbridge/journeymap_label.png", draw(canvas -> fill(canvas, 0x101828)));
                // 検証用。2 文字で画像を選べるかを実機で確かめる（起動引数で有効にしたときだけ表示される）。
                for (String name : new String[] {"ab", "b7", "42"}) {
                    writePng(zip, TEXTURES + "test_" + name + ".png", draw(canvas -> fill(canvas, 0x30e060)));
                }
                writePng(zip, "textures/modbridge/journeymap_disc.png", draw(FRAME_IMAGE_SIZE, JourneyMapPresentation::disc));
                writePng(zip, "textures/modbridge/journeymap_ring.png", draw(FRAME_IMAGE_SIZE, JourneyMapPresentation::ring));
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
            boolean arrowPerTile, int shift) throws IOException {
        JsonObject ui;
        try (var input = new InputStreamReader(openTemplate(file), StandardCharsets.UTF_8)) {
            ui = JsonParser.parseReader(input).getAsJsonObject();
        }
        int tokenLength = arrowPerTile ? 3 : 2;
        // 文字列の中の位置に、UI が読むときのずれを足す。
        int header = shift + PREFIX_LENGTH;
        int first = header + (arrowPerTile ? 0 : 1);
        JsonObject canvas = ui.getAsJsonObject("modbridge_journeymap_canvas");
        canvas.add("size", pair(width * size, height * size));
        var controls = new JsonArray();
        for (int index = 0; index < width * height; index++) {
            int offset = first + index * tokenLength;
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
            var arrow = image("arrow", bindingName, "arrow_", header,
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
            int end = first + width * height * tokenLength;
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
        return draw(IMAGE_SIZE, draw);
    }

    private static BufferedImage draw(int size, Consumer<Graphics2D> draw) {
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var canvas = image.createGraphics();
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    size == IMAGE_SIZE ? RenderingHints.VALUE_ANTIALIAS_OFF : RenderingHints.VALUE_ANTIALIAS_ON);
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

    // 枠の画像は UI の 84×84px に引き伸ばされる。中心は画像の中心、円の半径は UI 上の 40px。
    private static final double FRAME_SCALE = FRAME_IMAGE_SIZE / 84.0;

    private static void disc(Graphics2D canvas) {
        double radius = HUD_RADIUS * FRAME_SCALE;
        canvas.setColor(new Color(0x12, 0x1c, 0x24, 224));
        canvas.fill(new Ellipse2D.Double(FRAME_IMAGE_SIZE / 2.0 - radius, FRAME_IMAGE_SIZE / 2.0 - radius,
                radius * 2, radius * 2));
    }

    /** JourneyMap の円形ミニマップと同じ、青い縁・十字の線・四方の印。 */
    private static void ring(Graphics2D canvas) {
        double center = FRAME_IMAGE_SIZE / 2.0;
        double radius = HUD_RADIUS * FRAME_SCALE;
        canvas.setColor(new Color(255, 255, 255, 56));
        canvas.setStroke(new BasicStroke(2f));
        canvas.draw(new Line2D.Double(center - radius, center, center + radius, center));
        canvas.draw(new Line2D.Double(center, center - radius, center, center + radius));
        canvas.setColor(new Color(0x23, 0x2c, 0x9a));
        canvas.setStroke(new BasicStroke((float) (1.6 * FRAME_SCALE)));
        canvas.draw(new Ellipse2D.Double(center - radius, center - radius, radius * 2, radius * 2));
        double mark = 2.4 * FRAME_SCALE;
        for (int side = 0; side < 4; side++) {
            double x = center + Math.sin(side * Math.PI / 2) * radius;
            double y = center - Math.cos(side * Math.PI / 2) * radius;
            canvas.setColor(new Color(0x16, 0x1c, 0x66));
            canvas.fill(new Ellipse2D.Double(x - mark, y - mark, mark * 2, mark * 2));
            // 北だけ明るくして、上が北だと分かるようにする。
            canvas.setColor(side == 0 ? new Color(0xff, 0xff, 0xff) : new Color(0x9a, 0xa4, 0xe8));
            canvas.fill(new Ellipse2D.Double(x - mark / 2, y - mark / 2, mark, mark));
        }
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
