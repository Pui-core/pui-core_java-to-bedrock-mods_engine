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
import java.util.HexFormat;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import net.minecraft.world.level.material.MapColor;

/** 探索タイルから Bedrock の画像コントロールが読む色と目印の PNG を用意する。 */
final class JourneyMapPresentation {
    static final String FRAME_PREFIX = "PMBJM4_";
    static final String MAP_TITLE = "JourneyMap 地図";
    // 固定 Geyser はボスバー名を 256 文字に制限する。9×9×3 桁と接頭辞で 250 文字。
    static final int HUD_WIDTH = 9;
    static final int MAP_WIDTH = 19;
    static final int MAP_HEIGHT = 15;
    static final int PLAYER = 1;
    static final int PERSONAL = 9;
    static final int SHARED = 10;
    private static final int IMAGE_SIZE = 16;
    private static final int TILE_TOKEN_LENGTH = 3;
    private static final int PALETTE_BANK_SIZE = 32;
    private static final char TRANSPARENT_TILE = 'w';
    private static final String TEXTURES = "textures/modbridge/journeymap/";
    private static final HexFormat HEX = HexFormat.of();

    private JourneyMapPresentation() {}

    static int terrainRgb(int color) {
        return color == 0 ? 0x182128 : MapColor.byId(color).col;
    }

    static String encode(int[] colors, int[] markers) {
        var frame = new StringBuilder(FRAME_PREFIX.length() + colors.length * TILE_TOKEN_LENGTH);
        frame.append(FRAME_PREFIX);
        for (int index = 0; index < colors.length; index++) {
            int color = colors[index];
            char token = terrainToken(color);
            boolean high = color >= PALETTE_BANK_SIZE;
            frame.append(high ? TRANSPARENT_TILE : token);
            frame.append(high ? token : TRANSPARENT_TILE);
            frame.append(HEX.toLowHexDigit(markers[index]));
        }
        return frame.toString();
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
                writeUi(zip, "ui/hud_screen.json", "#bossName", HUD_WIDTH, HUD_WIDTH, 7);
                writeUi(zip, "ui/server_form.json", "#form_text", MAP_WIDTH, MAP_HEIGHT, 8);
                writePng(zip, "textures/modbridge/journeymap_background.png", draw(canvas -> fill(canvas, 0x121c24)));
                for (int color = 0; color < 64; color++) {
                    int rgb = terrainRgb(color);
                    String bank = color < PALETTE_BANK_SIZE ? "terrain_low_" : "terrain_high_";
                    writePng(zip, TEXTURES + bank + terrainToken(color) + ".png",
                            draw(canvas -> fill(canvas, rgb)));
                }
                var transparent = draw(canvas -> {});
                writePng(zip, TEXTURES + "terrain_low_" + TRANSPARENT_TILE + ".png", transparent);
                writePng(zip, TEXTURES + "terrain_high_" + TRANSPARENT_TILE + ".png", transparent);
                writePng(zip, TEXTURES + "marker_0.png", transparent);
                for (int direction = 0; direction < 8; direction++) {
                    double angle = direction * Math.PI / 4;
                    writePng(zip, TEXTURES + "marker_" + HEX.toLowHexDigit(PLAYER + direction) + ".png",
                            draw(canvas -> arrow(canvas, angle)));
                }
                writePng(zip, TEXTURES + "marker_9.png", draw(canvas -> {
                    canvas.setColor(new Color(0x49273e));
                    canvas.fillPolygon(new int[] {8, 16, 8, 0}, new int[] {0, 8, 16, 8}, 4);
                    canvas.setColor(new Color(0xff98d2));
                    canvas.fillPolygon(new int[] {8, 14, 8, 2}, new int[] {2, 8, 14, 8}, 4);
                }));
                writePng(zip, TEXTURES + "marker_a.png", draw(canvas -> {
                    canvas.setColor(new Color(0x123c39));
                    canvas.fillOval(0, 0, 16, 16);
                    canvas.setColor(new Color(0x7ef0de));
                    canvas.fillOval(2, 2, 12, 12);
                    canvas.setColor(new Color(0x123c39));
                    canvas.fillOval(6, 6, 4, 4);
                }));
            }
            Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING);
            return archive;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeUi(ZipOutputStream zip, String file, String bindingName, int width, int height, int size)
            throws IOException {
        JsonObject ui;
        try (var input = new InputStreamReader(openTemplate(file), StandardCharsets.UTF_8)) {
            ui = JsonParser.parseReader(input).getAsJsonObject();
        }
        JsonObject canvas = ui.getAsJsonObject("modbridge_journeymap_canvas");
        canvas.add("size", pair(width * size, height * size));
        var controls = new JsonArray();
        for (int index = 0; index < width * height; index++) {
            int offset = FRAME_PREFIX.length() + index * TILE_TOKEN_LENGTH;
            int x = index % width * size;
            int y = index / width * size;
            // 目印と同様に、選択する画像名は動的な一文字だけで決める。
            controls.add(image("terrain_low_" + index, bindingName, "terrain_low_", offset, x, y, size, 0));
            controls.add(image("terrain_high_" + index, bindingName, "terrain_high_", offset + 1, x, y, size, 1));
            controls.add(image("marker_" + index, bindingName, "marker_", offset + 2, x, y, size, 2));
        }
        canvas.add("controls", controls);
        var caption = ui.getAsJsonObject("modbridge_journeymap_caption");
        if (caption != null) {
            int end = FRAME_PREFIX.length() + width * height * TILE_TOKEN_LENGTH;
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

    private static char terrainToken(int color) {
        return Character.forDigit(color % PALETTE_BANK_SIZE, PALETTE_BANK_SIZE);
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
