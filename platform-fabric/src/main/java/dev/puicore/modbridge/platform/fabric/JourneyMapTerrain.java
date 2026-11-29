package dev.puicore.modbridge.platform.fabric;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** Bedrock プレイヤーごとの踏査データ。ディメンションのワールド保存に含める。 */
final class JourneyMapTerrain extends SavedData {
    static final int BLOCKS_PER_PIXEL = 1;
    private static final int CELLS_PER_CHUNK = 16 / BLOCKS_PER_PIXEL;
    private static final int TILE_SIZE = CELLS_PER_CHUNK * CELLS_PER_CHUNK;
    /** 陰影。1 マスの下位 6 ビットが地図色、上位 2 ビットが北隣との高低差。 */
    static final int SHADE_FLAT = 0;
    static final int SHADE_DARK = 1;
    static final int SHADE_LIGHT = 2;
    private static final Codec<Tile> TILE_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.LONG.fieldOf("chunk").forGetter(Tile::key),
            Codec.BYTE_BUFFER.fieldOf("colors").forGetter(tile -> ByteBuffer.wrap(tile.colors()))
    ).apply(instance, (key, encoded) -> {
        byte[] colors = new byte[encoded.remaining()];
        encoded.duplicate().get(colors);
        return new Tile(key, colors);
    }));
    private static final Codec<JourneyMapTerrain> CODEC = TILE_CODEC.listOf()
            .fieldOf("terrain").codec().xmap(JourneyMapTerrain::decode, JourneyMapTerrain::encode);
    private final Map<Long, byte[]> tiles = new HashMap<>();
    private static final int NEAR_RADIUS = 1;
    // 外側を回る範囲の上限と、1 回に写すチャンク数。描画距離 10 なら約 18 回（18 秒）で一巡する。
    private static final int SWEEP_RADIUS_LIMIT = 12;
    private static final int SWEEP_CHUNKS = 24;
    private int sweep;

    static JourneyMapTerrain forPlayer(ServerPlayer player) {
        var id = Identifier.fromNamespaceAndPath("modbridge", "journeymap/" + player.getUUID());
        return player.level().getDataStorage().computeIfAbsent(new SavedDataType<>(id, JourneyMapTerrain::new, CODEC, null));
    }

    /**
     * 周囲の読み込み済みチャンクを地図に写す。JourneyMap と同じく描画距離の範囲を対象にする。
     * すぐ近くは毎回取り直してブロックの変化を反映し、その外側は 1 回に一定数ずつ順番に回る。
     */
    void explore(ServerPlayer player) {
        ServerLevel level = player.level();
        BlockPos center = player.blockPosition();
        int centerX = center.getX() >> 4;
        int centerZ = center.getZ() >> 4;
        var cursor = new BlockPos.MutableBlockPos();
        for (int z = centerZ - NEAR_RADIUS; z <= centerZ + NEAR_RADIUS; z++) {
            for (int x = centerX - NEAR_RADIUS; x <= centerX + NEAR_RADIUS; x++) {
                scan(level, x, z, cursor);
            }
        }
        int radius = Math.min(level.getServer().getPlayerList().getViewDistance(), SWEEP_RADIUS_LIMIT);
        int side = radius * 2 + 1;
        for (int step = 0; step < SWEEP_CHUNKS && radius > NEAR_RADIUS; step++) {
            sweep = (sweep + 1) % (side * side);
            int dx = sweep % side - radius;
            int dz = sweep / side - radius;
            if (Math.abs(dx) > NEAR_RADIUS || Math.abs(dz) > NEAR_RADIUS) {
                scan(level, centerX + dx, centerZ + dz, cursor);
            }
        }
    }

    private void scan(ServerLevel level, int x, int z, BlockPos.MutableBlockPos cursor) {
        long key = key(x, z);
        var chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk == null) {
            return;
        }
        // 地図アイテムと同じく、北隣より高い面を明るく、低い面を暗くする。
        var north = level.getChunkSource().getChunkNow(x, z - 1);
        byte[] colors = new byte[TILE_SIZE];
        for (int index = 0; index < colors.length; index++) {
            int localX = sampleCoordinate(index % CELLS_PER_CHUNK);
            int localZ = sampleCoordinate(index / CELLS_PER_CHUNK);
            int height = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ);
            int northZ = localZ - BLOCKS_PER_PIXEL;
            int shade = SHADE_FLAT;
            if (northZ >= 0 || north != null) {
                int northHeight = northZ >= 0 ? chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, northZ)
                        : north.getHeight(Heightmap.Types.WORLD_SURFACE, localX, northZ + 16);
                shade = height > northHeight ? SHADE_LIGHT : height < northHeight ? SHADE_DARK : SHADE_FLAT;
            }
            cursor.set((x << 4) + localX, height, (z << 4) + localZ);
            MapColor color = MapColor.NONE;
            for (int depth = 0; depth < 6 && cursor.getY() >= level.getMinY(); depth++) {
                color = chunk.getBlockState(cursor).getMapColor(chunk, cursor);
                if (color != MapColor.NONE) {
                    break;
                }
                cursor.move(0, -1, 0);
            }
            // 水面は高さが一定なので陰影を付けない。
            colors[index] = (byte) (color == MapColor.WATER ? color.id : shade << 6 | color.id);
        }
        if (!Arrays.equals(tiles.get(key), colors)) {
            tiles.put(key, colors);
            setDirty();
        }
    }

    int colorAt(int x, int z) {
        byte[] tile = tiles.get(key(x >> 4, z >> 4));
        if (tile == null) {
            return 0;
        }
        int localX = (x & 15) / BLOCKS_PER_PIXEL;
        int localZ = (z & 15) / BLOCKS_PER_PIXEL;
        return tile[localZ * CELLS_PER_CHUNK + localX] & 63;
    }

    int shadeAt(int x, int z) {
        byte[] tile = tiles.get(key(x >> 4, z >> 4));
        if (tile == null) {
            return SHADE_FLAT;
        }
        int shade = Byte.toUnsignedInt(tile[((z & 15) / BLOCKS_PER_PIXEL) * CELLS_PER_CHUNK + (x & 15) / BLOCKS_PER_PIXEL]) >> 6;
        return shade > SHADE_LIGHT ? SHADE_FLAT : shade;
    }

    private static int sampleCoordinate(int cell) {
        return cell * BLOCKS_PER_PIXEL + BLOCKS_PER_PIXEL / 2;
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | Integer.toUnsignedLong(z);
    }

    private static JourneyMapTerrain decode(List<Tile> saved) {
        var terrain = new JourneyMapTerrain();
        for (Tile tile : saved) {
            if (tile.colors().length == TILE_SIZE) {
                terrain.tiles.put(tile.key(), tile.colors());
            }
        }
        return terrain;
    }

    private List<Tile> encode() {
        return tiles.entrySet().stream().map(entry -> new Tile(entry.getKey(), entry.getValue())).toList();
    }

    private record Tile(long key, byte[] colors) {}
}
