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

/**
 * 探索タイルを、Bedrock の画像コントロールが読む文字列と PNG に変える。
 *
 * <p>1 マスは 2 文字で、UI は {@code t_} に続くその 2 文字を画像名にする。画像は地図色と陰影の組、
 * または目印の一部分。ミニマップはボスバーの名前欄、全画面地図はフォームの本文で送る。
 */
final class JourneyMapPresentation {
    /** 地図データの印。標準のボスバーとフォームから地図用の文字列を見分ける。 */
    static final String FRAME_PREFIX = "JM5_";
    static final String MAP_TITLE = "JourneyMap 地図";
    // 固定 Geyser はボスバー名を「§r」込みで 256 文字に制限する。1 本は印 4 文字、帯の番号 4 文字、
    // 41×3 マスの 246 文字で、ちょうど 254 文字。14 本を縦に並べて 41×42 マスにし、円形に切り抜く。
    static final int HUD_WIDTH = 41;
    static final int HUD_BAND_ROWS = 3;
    static final int HUD_BANDS = 14;
    static final int HUD_HEIGHT = HUD_BAND_ROWS * HUD_BANDS;
    /** 地図の帯に続く、自分の向き・時刻・座標・バイオームを送る 1 本。 */
    static final int HUD_BARS = HUD_BANDS + 1;
    // 全画面地図。フォームの本文には長さの制限がないので、1 枚の文字列で送る。
    static final int MAP_WIDTH = 53;
    static final int MAP_HEIGHT = 39;
    /** 目印の番号。1〜8 は自分の向き（北から45度刻み）。 */
    static final int PLAYER = 1;
    static final int PERSONAL = 9;
    static final int SHARED = 10;
    static final int OTHER_PLAYER = 11;
    static final int HOSTILE = 12;
    static final int ANIMAL = 13;
    static final int VILLAGER = 14;
    static final int DEATH = 15;
    /** モブの種類ごとの顔のアイコン。目印の番号はここから種類の数だけ続く。 */
    static final int FIRST_ICON = 16;
    /** 個人ウェイポイントの色つきの目印。JourneyMap のウェイポイントの色を、近い 8 色に寄せて選ぶ。 */
    static final int FIRST_WAYPOINT_COLOR = 32;
    private static final int[] WAYPOINT_COLORS =
            {0xff4a4a, 0xff9a30, 0xffe040, 0x50e060, 0x40e0e0, 0x4a7cff, 0xc060ff, 0xffffff};
    // ミニマップで重なったときに上に残す順。
    // 重なったときに上に残す順。モブのアイコンは、その種類の区分と同じ順位で置く。
    private static final int[] STAMP_ORDER = {ANIMAL, VILLAGER, HOSTILE, OTHER_PLAYER, SHARED, DEATH, PERSONAL};

    private static final int IMAGE_SIZE = 16;
    private static final int HUD_TILE = 2;
    private static final int MAP_TILE = 5;
    private static final int HEADER_LENGTH = 8;
    // 帯の番号は 2 進数。立っている桁だけ大文字を置き、UI は桁ごとの余白を出し入れして縦位置を決める。
    private static final String BAND_BITS = "ACEG";
    private static final String INFO_HEADER = FRAME_PREFIX + "inf_";
    private static final String MAP_HEADER = FRAME_PREFIX + "map_";
    // 上の情報欄の文字数。UI は印に続くこの文字数を上に、次の 1 桁を自分の向きに、残りを下に表示する。
    private static final int TIME_SLOT_LENGTH = 16;
    // Geyser はボスバー名の先頭に書式の初期化コード「§r」を足す。UI の '%.Ns' はバイト数で切るため、
    // ボスバー名を読む式は 3 バイト後ろへずらす。フォームの本文には付かない。hud_screen.json も同じ前提。
    private static final int BOSS_NAME_SHIFT = 3;
    // 画像名に使う文字。大文字と小文字を区別しない環境でも重ならない 36 文字に限る。
    private static final String SYMBOLS = "0123456789abcdefghijklmnopqrstuvwxyz";
    // 地図色は 0〜61 の 62 色。画像名は 936 通りしかないので、使わない番号の分は画像を作らない。
    private static final int COLOR_COUNT = 62;
    private static final int SHADES = 3;
    // 画像の番号。0 は透明、1 からが地図色×陰影、続いて目印。
    // 格子の線は「なし・上の辺・左の辺」の 3 通り。両方にかかる角のマスは上の辺だけにする。
    private static final int GRIDS = 3;
    private static final int FIRST_STAMP = 560;
    private static final int FIRST_ARROW_STAMP = 630;
    private static final int FIRST_ICON_STAMP = 710;
    private static final int FIRST_COLOR_STAMP = 850;
    private static final int IMAGE_LIMIT = 26 * 36;
    private static final String TEXTURES = "textures/modbridge/journeymap/";
    // 円の中心は自分のいるマスの中心、半径は UI 上の 41px。hud_screen.json の枠画像と合わせる。
    private static final int HUD_RADIUS = 41;
    private static final int FRAME_IMAGE_SIZE = 704;
    private static final double FRAME_SCALE = FRAME_IMAGE_SIZE / 88.0;

    private JourneyMapPresentation() {}

    static int terrainRgb(int color) {
        return color == 0 ? 0x182128 : MapColor.byId(color).col;
    }

    /** 地図アイテムと同じ明るさの段階。平らな面 220/255、暗い面 180/255、明るい面はそのまま。 */
    static int shadedRgb(int color, int shade) {
        int rgb = terrainRgb(color);
        int light = shade & 3;
        int level = color == 0 || light == JourneyMapTerrain.SHADE_LIGHT ? 255
                : light == JourneyMapTerrain.SHADE_DARK ? 180 : 220;
        return ((rgb >> 16 & 255) * level / 255) << 16 | ((rgb >> 8 & 255) * level / 255) << 8 | (rgb & 255) * level / 255;
    }

    /**
     * 地形の画像番号。陰影の値は下位 2 ビットが明るさ、その上の 2 ビットがチャンク境界の線
     * （1: 上の辺、2: 左の辺）。
     */
    private static int terrainImage(int color, int shade) {
        if (color <= 0 || color >= COLOR_COUNT) return 0;
        int light = Math.min(shade & 3, SHADES - 1);
        int grid = shade >> 2 & 3;
        return 1 + ((color - 1) * SHADES + light) * GRIDS + (grid == 3 ? 1 : grid);
    }

    /**
     * ミニマップをボスバー 1 本ずつの文字列に分ける。最後の 1 本は情報欄。
     *
     * @param arrow 自分の向き。北を 0 として時計回りに 16 分割
     */
    static String[] encodeHud(int[] colors, int[] shades, int[] markers, int arrow, String time, String position) {
        // 自分の矢印は情報欄のボスバーで送るので、地図には置かない。
        int[] images = compose(colors, shades, markers, HUD_WIDTH, true, false);
        int perBand = HUD_WIDTH * HUD_BAND_ROWS;
        var bars = new String[HUD_BARS];
        for (int band = 0; band < HUD_BANDS; band++) {
            var frame = new StringBuilder(HEADER_LENGTH + perBand * 2);
            frame.append(FRAME_PREFIX);
            for (int bit = 0; bit < BAND_BITS.length(); bit++) {
                frame.append((band >> bit & 1) != 0 ? BAND_BITS.charAt(bit) : '_');
            }
            for (int index = band * perBand; index < (band + 1) * perBand; index++) {
                appendImage(frame, images[index]);
            }
            bars[band] = frame.toString();
        }
        String clipped = time.length() > TIME_SLOT_LENGTH ? time.substring(0, TIME_SLOT_LENGTH) : time;
        int left = (TIME_SLOT_LENGTH - clipped.length()) / 2;
        // 時刻は数字で始まるので、UI では印だけを取り除いて「§r」に続く文字列として読む。向きはその後ろに置く。
        String info = INFO_HEADER + " ".repeat(left) + clipped
                + " ".repeat(TIME_SLOT_LENGTH - clipped.length() - left) + SYMBOLS.charAt(arrow & 15) + position;
        bars[HUD_BANDS] = info.length() > 254 ? info.substring(0, 254) : info;
        return bars;
    }

    static String encodeMap(int[] colors, int[] shades, int[] markers) {
        var frame = new StringBuilder(HEADER_LENGTH + colors.length * 2);
        frame.append(MAP_HEADER);
        for (int image : compose(colors, shades, markers, MAP_WIDTH, false, true)) {
            appendImage(frame, image);
        }
        return frame.toString();
    }

    /**
     * マスごとの画像番号を決める。1 マスは数 px しかないので、目印は周囲 3×3 マスに 1 枚の絵を分けて置く。
     *
     * @param circle 円の外のマスを描かない（ミニマップ）
     * @param arrows 自分の矢印も目印として置く（全画面地図）
     */
    private static int[] compose(int[] colors, int[] shades, int[] markers, int width, boolean circle, boolean arrows) {
        int height = colors.length / width;
        int[] images = new int[colors.length];
        for (int index = 0; index < images.length; index++) {
            if (!circle || insideCircle(index % width, index / width)) {
                images[index] = terrainImage(colors[index], shades[index]);
            }
        }
        for (int layer = 0; layer <= STAMP_ORDER.length; layer++) {
            for (int index = 0; index < markers.length; index++) {
                int marker = markers[index];
                int first;
                if (layer < STAMP_ORDER.length) {
                    if (category(marker) != STAMP_ORDER[layer]) continue;
                    first = marker >= FIRST_WAYPOINT_COLOR ? FIRST_COLOR_STAMP + (marker - FIRST_WAYPOINT_COLOR) * 9
                            : marker >= FIRST_ICON ? FIRST_ICON_STAMP + (marker - FIRST_ICON) * 9
                            : FIRST_STAMP + (marker - PERSONAL) * 9;
                } else {
                    // 自分の矢印は最後に置き、ほかの目印より上に残す。
                    if (!arrows || marker < PLAYER || marker >= PLAYER + 8) continue;
                    first = FIRST_ARROW_STAMP + (marker - PLAYER) * 9;
                }
                for (int part = 0; part < 9; part++) {
                    int column = index % width + part % 3 - 1;
                    int row = index / width + part / 3 - 1;
                    if (column >= 0 && column < width && row >= 0 && row < height
                            && (!circle || insideCircle(column, row))) {
                        images[row * width + column] = first + part;
                    }
                }
            }
        }
        return images;
    }

    private static void appendImage(StringBuilder frame, int image) {
        frame.append(imageName(image));
    }

    /**
     * 画像名の 2 文字。1 文字目は必ず英字にする。統合版の UI は数字だけの文字列を数値として扱い、
     * 「04」が「4」になって画像名と合わなくなる。
     */
    private static String imageName(int image) {
        if (image < 0 || image >= IMAGE_LIMIT) throw new IllegalArgumentException("image " + image);
        return "" + SYMBOLS.charAt(10 + image / SYMBOLS.length()) + SYMBOLS.charAt(image % SYMBOLS.length());
    }

    /** マスの四隅がすべて円に入るときだけ描く。枠の外へはみ出すマスを出さない。 */
    private static boolean insideCircle(int column, int row) {
        double centerX = (HUD_WIDTH / 2 + 0.5) * HUD_TILE;
        double centerY = (HUD_HEIGHT / 2 + 0.5) * HUD_TILE;
        double x = Math.max(Math.abs(column * HUD_TILE - centerX), Math.abs((column + 1) * HUD_TILE - centerX));
        double y = Math.max(Math.abs(row * HUD_TILE - centerY), Math.abs((row + 1) * HUD_TILE - centerY));
        return x * x + y * y <= HUD_RADIUS * HUD_RADIUS;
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
                writeUi(zip, "ui/hud_screen.json", hudScreen(), "#bossName", HUD_WIDTH, HUD_BAND_ROWS, HUD_TILE,
                        BOSS_NAME_SHIFT);
                writeUi(zip, "ui/server_form.json", readTemplate("ui/server_form.json"), "#form_text", MAP_WIDTH,
                        MAP_HEIGHT, MAP_TILE, 0);
                writePng(zip, "textures/modbridge/journeymap_label.png", draw(canvas -> fill(canvas, 0x101828)));
                writePng(zip, "textures/modbridge/journeymap_disc.png", draw(FRAME_IMAGE_SIZE, JourneyMapPresentation::disc));
                writePng(zip, "textures/modbridge/journeymap_ring.png", draw(FRAME_IMAGE_SIZE, JourneyMapPresentation::ring));
                writeImage(zip, 0, draw(canvas -> {}));
                for (int color = 1; color < COLOR_COUNT; color++) {
                    for (int shade = 0; shade < SHADES; shade++) {
                        int rgb = shadedRgb(color, shade);
                        for (int grid = 0; grid < GRIDS; grid++) {
                            int lines = grid;
                            writeImage(zip, terrainImage(color, shade | grid << 2), draw(canvas -> {
                                fill(canvas, rgb);
                                // JourneyMap の格子と同じ、チャンク境界の薄い線。
                                canvas.setColor(new Color(0, 0, 0, 72));
                                if (lines == 1) canvas.fillRect(0, 0, IMAGE_SIZE, 2);
                                if (lines == 2) canvas.fillRect(0, 0, 2, IMAGE_SIZE);
                            }));
                        }
                    }
                }
                for (int kind = PERSONAL; kind <= DEATH; kind++) {
                    writeStamp(zip, FIRST_STAMP + (kind - PERSONAL) * 9, markShape(kind));
                }
                for (int direction = 0; direction < 8; direction++) {
                    double angle = direction * Math.PI / 4;
                    writeStamp(zip, FIRST_ARROW_STAMP + direction * 9, canvas -> {
                        badge(canvas, 0x2a2118, 0x2a2118);
                        arrow(canvas, angle);
                    });
                }
                for (int color = 0; color < WAYPOINT_COLORS.length; color++) {
                    int rgb = WAYPOINT_COLORS[color];
                    writeStamp(zip, FIRST_COLOR_STAMP + color * 9, canvas -> {
                        badge(canvas, 0x1a1a22, 0x1a1a22);
                        canvas.setColor(new Color(rgb));
                        canvas.fillPolygon(new int[] {8, 14, 8, 2}, new int[] {2, 8, 14, 8}, 4);
                    });
                }
                for (int icon = 0; icon < MOB_ICONS.length; icon++) {
                    String[] rows = MOB_ICONS[icon].rows();
                    writeStamp(zip, FIRST_ICON_STAMP + icon * 9, canvas -> face(canvas, rows));
                }
                for (int direction = 0; direction < 16; direction++) {
                    double angle = direction * Math.PI / 8;
                    writePng(zip, TEXTURES + "arrow_" + SYMBOLS.charAt(direction) + ".png", draw(IMAGE_SIZE * 4, canvas -> {
                        canvas.scale(4, 4);
                        arrow(canvas, angle);
                    }));
                }
            }
            Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING);
            return archive;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeImage(ZipOutputStream zip, int image, BufferedImage content) throws IOException {
        writePng(zip, TEXTURES + "t_" + imageName(image) + ".png", content);
    }

    /** 目印の区分。モブのアイコンは、敵対・動物・村人のどれかに属する。 */
    static int category(int marker) {
        if (marker >= FIRST_WAYPOINT_COLOR && marker < FIRST_WAYPOINT_COLOR + WAYPOINT_COLORS.length) return PERSONAL;
        return marker >= FIRST_ICON && marker < FIRST_ICON + MOB_ICONS.length ? MOB_ICONS[marker - FIRST_ICON].category()
                : marker;
    }

    /** ウェイポイントの色に最も近い色の目印。 */
    static int waypointMarker(int rgb) {
        int best = 0;
        for (int index = 1; index < WAYPOINT_COLORS.length; index++) {
            if (distance(rgb & 0xffffff, WAYPOINT_COLORS[index]) < distance(rgb & 0xffffff, WAYPOINT_COLORS[best])) {
                best = index;
            }
        }
        return FIRST_WAYPOINT_COLOR + best;
    }

    private static int distance(int a, int b) {
        int red = (a >> 16 & 255) - (b >> 16 & 255);
        int green = (a >> 8 & 255) - (b >> 8 & 255);
        int blue = (a & 255) - (b & 255);
        return red * red + green * green + blue * blue;
    }

    /**
     * モブの種類に顔のアイコンがあればその番号、なければ区分の目印を返す。
     *
     * @param type エンティティの種類の ID のパス（例: creeper）
     * @param category レーダーの設定を通った区分（HOSTILE・ANIMAL・VILLAGER）
     */
    static int mobMarker(String type, int category) {
        Integer icon = MOB_ICON_BY_TYPE.get(type);
        return icon != null && MOB_ICONS[icon].category() == category ? FIRST_ICON + icon : category;
    }

    /** 8×8 の顔の絵。文字は {@link #FACE_COLORS} の色。 */
    private record MobIcon(int category, String[] rows, String... types) {}

    // JourneyMap 本体のアイコン画像は使わず、ここで描いた絵を使う。
    private static final MobIcon[] MOB_ICONS = {
        new MobIcon(HOSTILE, new String[] {
            "gggggggg", "gkkggkkg", "gkkggkkg", "gggkkggg", "ggkkkkgg", "ggkkkkgg", "ggkggkgg", "gggggggg"}, "creeper"),
        new MobIcon(HOSTILE, new String[] {
            "zzzzzzzz", "zzzzzzzz", "zZZzzZZz", "zkkzzkkz", "zzzZZzzz", "zzZZZZzz", "zzzzzzzz", "zZzzzzZz"},
            "zombie", "husk", "drowned", "zombie_villager"),
        new MobIcon(HOSTILE, new String[] {
            "ssssssss", "ssssssss", "sddssdds", "sddssdds", "sssSSsss", "ssssssss", "sdsdsdsd", "ssssssss"},
            "skeleton", "stray", "bogged", "wither_skeleton"),
        new MobIcon(HOSTILE, new String[] {
            "dddddddd", "dkddddkd", "drrddrrd", "drrddrrd", "dddrrddd", "ddrddrdd", "dkddddkd", "dddddddd"},
            "spider", "cave_spider"),
        new MobIcon(HOSTILE, new String[] {
            "kkkkkkkk", "kkkkkkkk", "kkkkkkkk", "pPpkkpPp", "kkkkkkkk", "kkkkkkkk", "kkkkkkkk", "kkkkkkkk"}, "enderman"),
        new MobIcon(HOSTILE, new String[] {
            "dddddddd", "dPPPPPPd", "nnnnnnnn", "nkknnkkn", "nnnNNnnn", "nnnNNnnn", "nnmmmmnn", "nnnnnnnn"}, "witch"),
        new MobIcon(HOSTILE, new String[] {
            "llllllll", "lLLllLLl", "lLLllLLl", "llllllll", "lllllLLl", "llllllll", "llllllll", "llllllll"},
            "slime", "magma_cube"),
        new MobIcon(ANIMAL, new String[] {
            "bbbwwbbb", "bbbwwbbb", "bkbwwbkb", "bbbwwbbb", "bhhhhhhb", "bhkhhkhb", "bhhhhhhb", "bbhhhhbb"},
            "cow", "mooshroom"),
        new MobIcon(ANIMAL, new String[] {
            "iiiiiiii", "iiiiiiii", "ikiiiiki", "iiiiiiii", "iiIIIIii", "iiIkkIii", "iiIIIIii", "iiiiiiii"}, "pig"),
        new MobIcon(ANIMAL, new String[] {
            "wwwwwwww", "wwwwwwww", "wnnnnnnw", "wknnnnkw", "wnnnnnnw", "wnniinnw", "wnnnnnnw", "wwwwwwww"}, "sheep"),
        new MobIcon(ANIMAL, new String[] {
            "wwwwwwww", "wwwwwwww", "wkwwwwkw", "wwwwwwww", "wwyyyyww", "wwyyyyww", "wwwrrwww", "wwwrrwww"}, "chicken"),
        new MobIcon(ANIMAL, new String[] {
            "hhhhhhhh", "hhhhhhhh", "hkhhhhkh", "hhwwwwhh", "hhwwwwhh", "hhwkkwhh", "hhwwwwhh", "hhhhhhhh"}, "wolf"),
        new MobIcon(ANIMAL, new String[] {
            "NNNNNNNN", "NNNNNNNN", "NkNNNNkN", "NNNNNNNN", "NNNNNNNN", "NccccccN", "NckcckcN", "NccccccN"},
            "horse", "donkey", "mule"),
        new MobIcon(ANIMAL, new String[] {
            "oooooooo", "oyooooyo", "okooooko", "oooooooo", "oowwwwoo", "oowiiwoo", "oowwwwoo", "oooooooo"},
            "cat", "ocelot"),
        new MobIcon(VILLAGER, new String[] {
            "nnnnnnnn", "nnnnnnnn", "nNNNNNNn", "nwennewn", "nnnNNnnn", "nnnNNnnn", "nnNmmNnn", "nnnNNnnn"},
            "villager", "wandering_trader"),
    };
    private static final java.util.Map<String, Integer> MOB_ICON_BY_TYPE = new java.util.HashMap<>();
    private static final java.util.Map<Character, Integer> FACE_COLORS = java.util.Map.ofEntries(
            java.util.Map.entry('k', 0x101010), java.util.Map.entry('w', 0xf4f4f4), java.util.Map.entry('g', 0x5bbf4a),
            java.util.Map.entry('z', 0x4f8f3c), java.util.Map.entry('Z', 0x3a6b2e), java.util.Map.entry('s', 0xc8c8c8),
            java.util.Map.entry('S', 0x8a8a8a), java.util.Map.entry('d', 0x3a3a3a), java.util.Map.entry('r', 0xd83a3a),
            java.util.Map.entry('p', 0xc05cf0), java.util.Map.entry('P', 0x5a2a7a), java.util.Map.entry('n', 0xc99a6e),
            java.util.Map.entry('N', 0x6b4a2e), java.util.Map.entry('b', 0x4a3324), java.util.Map.entry('i', 0xf0a0a0),
            java.util.Map.entry('I', 0xc97070), java.util.Map.entry('y', 0xf0c838), java.util.Map.entry('o', 0xe08a2e),
            java.util.Map.entry('l', 0x7edc5a), java.util.Map.entry('L', 0x4aa034), java.util.Map.entry('e', 0x3fae4a),
            java.util.Map.entry('c', 0xefe3c8), java.util.Map.entry('h', 0xd8d8d8), java.util.Map.entry('m', 0x7a2a2a));

    static {
        for (int icon = 0; icon < MOB_ICONS.length; icon++) {
            for (String type : MOB_ICONS[icon].types()) {
                MOB_ICON_BY_TYPE.put(type, icon);
            }
        }
    }

    /** 8×8 の顔を、暗い縁つきで 16px の枠いっぱいに描く。透明な部分を残さない。 */
    private static void face(Graphics2D canvas, String[] rows) {
        canvas.setColor(new Color(0x101418));
        canvas.fillRect(0, 0, IMAGE_SIZE, IMAGE_SIZE);
        for (int row = 0; row < 8; row++) {
            for (int column = 0; column < 8; column++) {
                canvas.setColor(new Color(FACE_COLORS.get(rows[row].charAt(column))));
                // 外周の 1px を縁に残し、内側の 14px に 8 マスを敷く。
                int x = 1 + column * 14 / 8;
                int y = 1 + row * 14 / 8;
                canvas.fillRect(x, y, 1 + (column + 1) * 14 / 8 - x, 1 + (row + 1) * 14 / 8 - y);
            }
        }
    }

    /** 3×3 マスに分けて置く絵。48px に描いて 16px ずつ切り出す。 */
    private static void writeStamp(ZipOutputStream zip, int first, Consumer<Graphics2D> shape) throws IOException {
        var whole = draw(IMAGE_SIZE * 3, canvas -> {
            canvas.scale(3, 3);
            shape.accept(canvas);
        });
        for (int part = 0; part < 9; part++) {
            writeImage(zip, first + part,
                    whole.getSubimage(part % 3 * IMAGE_SIZE, part / 3 * IMAGE_SIZE, IMAGE_SIZE, IMAGE_SIZE));
        }
    }

    private static Consumer<Graphics2D> markShape(int kind) {
        return switch (kind) {
            case PERSONAL -> canvas -> {
                badge(canvas, 0x49273e, 0x49273e);
                canvas.setColor(new Color(0xff98d2));
                canvas.fillPolygon(new int[] {8, 14, 8, 2}, new int[] {2, 8, 14, 8}, 4);
            };
            case SHARED -> canvas -> {
                badge(canvas, 0x123c39, 0x7ef0de);
                canvas.setColor(new Color(0x123c39));
                canvas.fillOval(6, 6, 4, 4);
            };
            case OTHER_PLAYER -> canvas -> badge(canvas, 0x1c2530, 0xffffff);
            case HOSTILE -> canvas -> badge(canvas, 0x4a0d0d, 0xff3b30);
            case ANIMAL -> canvas -> badge(canvas, 0x1d3d12, 0x9dff4a);
            case DEATH -> canvas -> {
                // JourneyMap の死亡地点と同じく、赤いバツ印。
                badge(canvas, 0x2a0b0b, 0x2a0b0b);
                canvas.setColor(new Color(0xff3b30));
                canvas.setStroke(new BasicStroke(3f));
                canvas.drawLine(4, 4, 12, 12);
                canvas.drawLine(12, 4, 4, 12);
            };
            default -> canvas -> badge(canvas, 0x33204d, 0xc88cff);
        };
    }

    /**
     * 目印の下地。目印は 3×3 マスの地形を置き換えるので、透明な部分があると下の地形が抜けて見える。
     * 角を少し丸めた四角で、ほぼ全面を塗る。
     */
    private static void badge(Graphics2D canvas, int edge, int fill) {
        canvas.setColor(new Color(edge));
        canvas.fillRoundRect(0, 0, 16, 16, 5, 5);
        canvas.setColor(new Color(fill));
        canvas.fillRoundRect(2, 2, 12, 12, 4, 4);
    }

    /** マスごとに画像コントロールを 1 つ並べる。画像名は固定の名前と、文字列から切り出した 2 文字で決める。 */
    private static void writeUi(ZipOutputStream zip, String file, JsonObject ui, String bindingName, int width,
            int height, int size, int shift) throws IOException {
        // 文字列の中の位置に、UI が読むときのずれを足す。
        int first = shift + HEADER_LENGTH;
        JsonObject canvas = ui.getAsJsonObject("modbridge_journeymap_canvas");
        canvas.add("size", pair(width * size, height * size));
        var controls = new JsonArray();
        for (int index = 0; index < width * height; index++) {
            controls.add(image("tile_" + index, bindingName, first + index * 2, index % width * size, index / width * size, size));
        }
        canvas.add("controls", controls);
        var caption = ui.getAsJsonObject("modbridge_journeymap_caption");
        if (caption != null) {
            int end = first + width * height * 2;
            // 説明文は地図のすぐ下に置く。
            caption.add("offset", pair(0, height * size + 6));
            caption.getAsJsonArray("bindings").get(1).getAsJsonObject()
                    .addProperty("source_property_name", "(" + bindingName + " - " + prefix(bindingName, end) + ")");
        }
        addEntry(zip, file);
        zip.write(new Gson().toJson(ui).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static JsonObject readTemplate(String file) throws IOException {
        try (var input = new InputStreamReader(openTemplate(file), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(input).getAsJsonObject();
        }
    }

    // ---- ミニマップの HUD 定義 ----
    // 統合版の UI では、式に変数を使う形や「または」を 3 項並べる形が正しく評価されなかった。
    // 式はすべて各コントロールに直接書き、条件は 1 項ずつにする。

    private static final int HUD_TOP = 12;            // 上の情報欄の分
    // ボスバー 1 本分の行の高さ。統合版の並び順は作成順と限らず、行に高さがあると帯が並び順の分だけ下がる。
    private static final double HUD_ROW = 0.002;
    // グリッドは「高さ ÷ 行の高さ」本の行を先に作る。地図 14 本、情報欄 1 本と、本来のボスバーの余裕。
    private static final int HUD_MAX_ROWS = 24;
    private static final int FRAME_SIZE = 88;         // 枠の画像の表示サイズ
    private static final int ARROW_SIZE = 8;

    private static JsonObject hudScreen() {
        int width = HUD_WIDTH * HUD_TILE;
        int centerX = HUD_WIDTH / 2 * HUD_TILE + HUD_TILE / 2;
        int centerY = HUD_TOP + HUD_HEIGHT / 2 * HUD_TILE + HUD_TILE / 2;
        int timeEnd = BOSS_NAME_SHIFT + HEADER_LENGTH + TIME_SLOT_LENGTH;
        String name = "#bossName";

        var overlay = control("grid");
        overlay.addProperty("grid_dimension_binding", "#boss_grid_dimension");
        overlay.addProperty("grid_item_template", "hud.modbridge_journeymap_row");
        overlay.addProperty("grid_fill_direction", "vertical");
        overlay.addProperty("collection_name", "boss_bars");
        overlay.addProperty("anchor_from", "top_right");
        overlay.addProperty("anchor_to", "top_right");
        overlay.add("size", numbers(width, HUD_ROW * HUD_MAX_ROWS));
        overlay.add("offset", numbers(-24, 4));
        overlay.addProperty("layer", 22);
        var alive = new JsonObject();
        alive.addProperty("binding_name", "(not #on_new_death_screen)");
        alive.addProperty("binding_name_override", "#visible");
        overlay.add("bindings", list(alive));

        var row = control("panel");
        row.add("size", numbers(width, HUD_ROW));
        row.add("bindings", list(bossName(), view(has(FRAME_PREFIX), "#visible")));
        // 情報欄の行だけが、枠・矢印・情報欄を描く。地図の帯の行はマスだけを描く。
        var arrow = control("image");
        arrow.addProperty("texture", "#texture");
        arrow.add("size", numbers(ARROW_SIZE, ARROW_SIZE));
        arrow.add("offset", numbers(centerX - ARROW_SIZE / 2, centerY - ARROW_SIZE / 2));
        topLeft(arrow);
        arrow.addProperty("layer", 7);
        arrow.add("bindings", list(bossName(), view(has(INFO_HEADER), "#visible"),
                view("('" + TEXTURES + "arrow_' + (" + prefix(name, timeEnd + 1) + " - " + prefix(name, timeEnd) + "))",
                        "#texture")));
        row.add("controls", list(
                named("map_disc", frame("textures/modbridge/journeymap_disc", 1, centerX, centerY)),
                named("map_band@hud.modbridge_journeymap_band", new JsonObject()),
                named("map_ring", frame("textures/modbridge/journeymap_ring", 6, centerX, centerY)),
                named("map_arrow", arrow),
                // 時刻は数字で始まる。位置で切り出すと数値として扱われるので、印の文字列を取り除く形で読む。
                named("time_slot", infoSlot(0, "(" + prefix(name, timeEnd) + " - '" + INFO_HEADER + "')")),
                named("position_slot", infoSlot(HUD_TOP + FRAME_SIZE, "(" + name + " - " + prefix(name, timeEnd + 1) + ")"))));

        var band = control("stack_panel");
        band.addProperty("orientation", "vertical");
        topLeft(band);
        band.add("size", numbers(width, HUD_HEIGHT * HUD_TILE));
        band.add("offset", numbers(0, HUD_TOP));
        band.addProperty("layer", 2);
        band.add("bindings", list(bossName(), view(lacks(INFO_HEADER), "#visible")));
        var parts = new JsonArray();
        for (int bit = 0; bit < BAND_BITS.length(); bit++) {
            // 帯の番号の 2 進数の桁。立っていればその桁の分だけ下げる。
            var spacer = control("panel");
            spacer.add("size", numbers(width, HUD_BAND_ROWS * HUD_TILE * (1 << bit)));
            spacer.add("bindings", list(bossName(), view(has(String.valueOf(BAND_BITS.charAt(bit))), "#visible")));
            parts.add(named("band_bit_" + bit, spacer));
        }
        parts.add(named("map_tiles@hud.modbridge_journeymap_canvas", new JsonObject()));
        band.add("controls", parts);

        var canvas = control("panel");
        topLeft(canvas);

        var hidden = new JsonObject();
        var barVisible = new JsonObject();
        barVisible.addProperty("binding_name", "#bar_visible");
        barVisible.addProperty("binding_type", "collection");
        barVisible.addProperty("binding_collection_name", "boss_bars");
        hidden.add("bindings", list(barVisible, bossName(), view("(#bar_visible and " + lacks(FRAME_PREFIX) + ")", "#visible")));

        var insert = new JsonObject();
        insert.addProperty("array_name", "controls");
        insert.addProperty("operation", "insert_back");
        insert.add("value", list(named("journeymap_overlay@hud.modbridge_journeymap_overlay", new JsonObject())));
        var root = new JsonObject();
        root.add("modifications", list(insert));

        var ui = new JsonObject();
        ui.addProperty("namespace", "hud");
        ui.add("root_panel", root);
        ui.add("boss_health_panel", hidden);
        ui.add("modbridge_journeymap_overlay", overlay);
        ui.add("modbridge_journeymap_row", row);
        ui.add("modbridge_journeymap_band", band);
        ui.add("modbridge_journeymap_canvas", canvas);
        return ui;
    }

    /** 円の中心に画像の中心を合わせた枠。 */
    private static JsonObject frame(String texture, int layer, int centerX, int centerY) {
        var frame = control("image");
        frame.addProperty("texture", texture);
        frame.addProperty("keep_ratio", false);
        frame.add("size", numbers(FRAME_SIZE, FRAME_SIZE));
        frame.add("offset", numbers(centerX - FRAME_SIZE / 2, centerY - FRAME_SIZE / 2));
        topLeft(frame);
        frame.addProperty("layer", layer);
        frame.add("bindings", list(bossName(), view(has(INFO_HEADER), "#visible")));
        return frame;
    }

    /** 文字の大きさに合わせて伸びる、半透明の下地つきの情報欄。 */
    private static JsonObject infoSlot(int y, String textSource) {
        var label = control("label");
        label.addProperty("text", "#info_text");
        label.addProperty("text_alignment", "center");
        label.addProperty("font_scale_factor", 0.8);
        label.add("color", numbers(1, 1, 1));
        label.addProperty("shadow", true);
        label.addProperty("layer", 1);
        label.add("bindings", list(bossName(), view(textSource, "#info_text")));
        var slot = control("image");
        slot.addProperty("texture", "textures/modbridge/journeymap_label");
        slot.addProperty("keep_ratio", false);
        slot.addProperty("alpha", 0.7);
        var size = new JsonArray();
        size.add("100%c + 6px");
        size.add("100%c + 2px");
        slot.add("size", size);
        slot.addProperty("anchor_from", "top_middle");
        slot.addProperty("anchor_to", "top_middle");
        slot.add("offset", numbers(0, y));
        slot.addProperty("layer", 8);
        slot.add("bindings", list(bossName(), view(has(INFO_HEADER), "#visible")));
        slot.add("controls", list(named("text", label)));
        return slot;
    }

    private static JsonObject control(String type) {
        var control = new JsonObject();
        control.addProperty("type", type);
        return control;
    }

    private static void topLeft(JsonObject control) {
        control.addProperty("anchor_from", "top_left");
        control.addProperty("anchor_to", "top_left");
    }

    private static JsonObject named(String name, JsonObject body) {
        var entry = new JsonObject();
        entry.add(name, body);
        return entry;
    }

    private static JsonArray list(JsonObject... items) {
        var array = new JsonArray();
        for (JsonObject item : items) {
            array.add(item);
        }
        return array;
    }

    private static JsonArray numbers(Number... values) {
        var array = new JsonArray();
        for (Number value : values) {
            array.add(value);
        }
        return array;
    }

    private static JsonObject bossName() {
        var binding = new JsonObject();
        binding.addProperty("binding_name", "#bossName");
        binding.addProperty("binding_type", "collection");
        binding.addProperty("binding_collection_name", "boss_bars");
        return binding;
    }

    private static JsonObject view(String source, String target) {
        var binding = new JsonObject();
        binding.addProperty("binding_type", "view");
        binding.addProperty("source_property_name", source);
        binding.addProperty("target_property_name", target);
        return binding;
    }

    /** ボスバー名が指定の文字列を含む。 */
    private static String has(String text) {
        return "(not " + lacks(text) + ")";
    }

    private static String lacks(String text) {
        return "((#bossName - '" + text + "') = #bossName)";
    }

    private static JsonObject image(String name, String source, int tokenOffset, int x, int y, int size) {
        var image = new JsonObject();
        image.addProperty("type", "image");
        image.addProperty("texture", "#texture");
        image.addProperty("allow_debug_missing_texture", false);
        image.addProperty("anchor_from", "top_left");
        image.addProperty("anchor_to", "top_left");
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
        // 接頭辞を含む二つの切り出しを引いて、指定位置の 2 文字を得る。
        select.addProperty("source_property_name", "('" + TEXTURES + "t_' + (" + prefix(source, tokenOffset + 2)
                + " - " + prefix(source, tokenOffset) + "))");
        select.addProperty("target_property_name", "#texture");
        var bindings = new JsonArray();
        bindings.add(capture);
        bindings.add(select);
        image.add("bindings", bindings);
        var control = new JsonObject();
        control.add(name, image);
        return control;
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

    // 枠の画像は UI の 88×88px に引き伸ばされる。中心は画像の中心で、縁の外に四方の印の分の余白を持つ。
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
