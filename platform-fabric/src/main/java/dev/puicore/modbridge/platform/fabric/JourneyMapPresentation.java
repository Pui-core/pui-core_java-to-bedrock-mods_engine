package dev.puicore.modbridge.platform.fabric;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import net.minecraft.world.level.material.MapColor;

/** 地形の色と印だけを描く独自のグリフを、Geyser が配るパックにする。 */
final class JourneyMapPresentation {
    static final char HUD_MARKER = '\uf4fe';
    static final String MAP_TITLE = "\uf4ffJourneyMap 地図";
    static final int PLAYER = 64;
    static final int PERSONAL = 72;
    static final int SHARED = 73;
    private static final int CELL = 16;
    private static final int PAGE = 0xf400;

    private JourneyMapPresentation() {}

    static char glyph(int color) {
        return (char) (PAGE + color);
    }

    static Path makePack(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path archive = directory.resolve("journeymap-display.mcpack");
        Path temporary = Files.createTempFile(directory, "journeymap-display-", ".tmp");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
                for (String name : new String[] {"manifest.json", "ui/hud_screen.json", "ui/server_form.json"}) {
                    addEntry(zip, name);
                    try (var input = JourneyMapPresentation.class.getResourceAsStream("/journeymap-display/" + name)) {
                        if (input == null) {
                            throw new IOException("JourneyMap パックのファイルが見つかりません: " + name);
                        }
                        input.transferTo(zip);
                    }
                    zip.closeEntry();
                }
                addEntry(zip, String.format(Locale.ROOT, "font/glyph_%02X.png", PAGE >> 8));
                ImageIO.write(makeGlyphPage(), "png", zip);
                zip.closeEntry();
                addEntry(zip, "textures/modbridge/journeymap_background.png");
                var background = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
                background.setRGB(0, 0, 0xff121c24);
                ImageIO.write(background, "png", zip);
                zip.closeEntry();
            }
            Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING);
            return archive;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void addEntry(ZipOutputStream zip, String name) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTimeLocal(java.time.LocalDateTime.of(2000, 1, 1, 0, 0));
        zip.putNextEntry(entry);
    }

    private static BufferedImage makeGlyphPage() {
        var image = new BufferedImage(CELL * 16, CELL * 16, BufferedImage.TYPE_INT_ARGB);
        for (int id = 0; id < 64; id++) {
            int rgb = id == 0 ? 0x182128 : MapColor.byId(id).col;
            drawGlyph(image, id, canvas -> {
                canvas.setColor(new Color(rgb));
                canvas.fillRect(0, 1, CELL, CELL - 2);
            });
        }
        for (int direction = 0; direction < 8; direction++) {
            double angle = direction * Math.PI / 4;
            drawGlyph(image, PLAYER + direction, canvas -> {
                canvas.translate(8, 8);
                canvas.rotate(angle);
                int[] x = {0, -6, 0, 6};
                int[] y = {-7, 6, 3, 6};
                canvas.setColor(Color.BLACK);
                canvas.drawPolygon(x, y, x.length);
                canvas.setColor(new Color(0xffe579));
                canvas.fillPolygon(x, y, x.length);
            });
        }
        drawGlyph(image, PERSONAL, canvas -> {
            canvas.setColor(new Color(0xff98d2));
            canvas.fillPolygon(new int[] {8, 14, 8, 2}, new int[] {2, 8, 14, 8}, 4);
        });
        drawGlyph(image, SHARED, canvas -> {
            canvas.setColor(new Color(0x7ef0de));
            canvas.fillOval(2, 2, 12, 12);
            canvas.setColor(new Color(0x123c39));
            canvas.fillOval(6, 6, 4, 4);
        });
        // 表示先を判別する文字。グリフの字幅だけ確保する。
        for (int marker : new int[] {HUD_MARKER - PAGE, MAP_TITLE.charAt(0) - PAGE}) {
            drawGlyph(image, marker, canvas -> {
                canvas.setColor(new Color(255, 255, 255, 1));
                canvas.fillRect(0, 8, 1, 1);
            });
        }
        return image;
    }

    private static void drawGlyph(BufferedImage page, int index, java.util.function.Consumer<Graphics2D> draw) {
        var cell = page.getSubimage(index % 16 * CELL, index / 16 * CELL, CELL, CELL);
        Graphics2D canvas = cell.createGraphics();
        try {
            draw.accept(canvas);
        } finally {
            canvas.dispose();
        }
    }
}
