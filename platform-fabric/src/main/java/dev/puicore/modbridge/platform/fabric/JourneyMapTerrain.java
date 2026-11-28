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
    static final int BLOCKS_PER_PIXEL = 4;
    private static final int CELLS_PER_CHUNK = 16 / BLOCKS_PER_PIXEL;
    private static final int TILE_SIZE = CELLS_PER_CHUNK * CELLS_PER_CHUNK;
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

    static JourneyMapTerrain forPlayer(ServerPlayer player) {
        var id = Identifier.fromNamespaceAndPath("modbridge", "journeymap/" + player.getUUID());
        return player.level().getDataStorage().computeIfAbsent(new SavedDataType<>(id, JourneyMapTerrain::new, CODEC, null));
    }

    void explore(ServerPlayer player) {
        ServerLevel level = player.level();
        BlockPos center = player.blockPosition();
        int centerX = center.getX() >> 4;
        int centerZ = center.getZ() >> 4;
        var cursor = new BlockPos.MutableBlockPos();
        for (int z = centerZ - 2; z <= centerZ + 2; z++) {
            for (int x = centerX - 2; x <= centerX + 2; x++) {
                long key = key(x, z);
                if (tiles.containsKey(key) && (x != centerX || z != centerZ)) {
                    continue;
                }
                var chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) {
                    continue;
                }
                byte[] colors = new byte[TILE_SIZE];
                for (int index = 0; index < colors.length; index++) {
                    int localX = sampleCoordinate(index % CELLS_PER_CHUNK);
                    int localZ = sampleCoordinate(index / CELLS_PER_CHUNK);
                    int height = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ);
                    cursor.set((x << 4) + localX, height, (z << 4) + localZ);
                    MapColor color = MapColor.NONE;
                    for (int depth = 0; depth < 6 && cursor.getY() >= level.getMinY(); depth++) {
                        color = chunk.getBlockState(cursor).getMapColor(chunk, cursor);
                        if (color != MapColor.NONE) {
                            break;
                        }
                        cursor.move(0, -1, 0);
                    }
                    colors[index] = (byte) color.id;
                }
                if (!Arrays.equals(tiles.get(key), colors)) {
                    tiles.put(key, colors);
                    setDirty();
                }
            }
        }
    }

    int colorAt(int x, int z) {
        byte[] tile = tiles.get(key(x >> 4, z >> 4));
        if (tile == null) {
            return 0;
        }
        int localX = (x & 15) / BLOCKS_PER_PIXEL;
        int localZ = (z & 15) / BLOCKS_PER_PIXEL;
        int color = Byte.toUnsignedInt(tile[localZ * CELLS_PER_CHUNK + localX]);
        return color < 64 ? color : 0;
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
