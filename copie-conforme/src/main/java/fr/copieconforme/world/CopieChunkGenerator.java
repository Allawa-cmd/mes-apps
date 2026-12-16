package fr.copieconforme.world;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Le générateur de la Copie : exactement le même terrain que le monde normal (même graine, mêmes réglages),
 * mais « pas fini de copier » loin de vos lieux. Près d'eux, le monde est là, en faux (fleurs mortes, arbres dégarnis) ;
 * plus loin, il devient gris et sans texture ; au-delà, il n'y a plus rien.
 */
public class CopieChunkGenerator extends NoiseBasedChunkGenerator {
    public static final MapCodec<CopieChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            BiomeSource.CODEC.fieldOf("biome_source").forGetter(ChunkGenerator::getBiomeSource),
            NoiseGeneratorSettings.CODEC.fieldOf("settings").forGetter(NoiseBasedChunkGenerator::generatorSettings)
    ).apply(i, CopieChunkGenerator::new));

    /** Rayon autour d'un lieu où le monde est entièrement recopié. */
    public static final int COPY_RADIUS = 80;
    /** Au-delà de ce rayon, il n'y a plus rien. Entre les deux : gris. */
    public static final int VOID_RADIUS = 210;

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    /** Lieux autour desquels la Copie est « finie ». Vide = tout est copié (avant que l'histoire soit en place). */
    private static volatile List<BlockPos> anchors = List.of();

    public CopieChunkGenerator(BiomeSource biomeSource, Holder<NoiseGeneratorSettings> settings) {
        super(biomeSource, settings);
    }

    public static void setAnchors(List<BlockPos> list) {
        anchors = List.copyOf(list);
    }

    public static List<BlockPos> anchors() {
        return anchors;
    }

    /** Distance horizontale au lieu le plus proche. */
    public static double distance(int x, int z) {
        List<BlockPos> list = anchors;
        if (list.isEmpty()) {
            return 0;
        }
        double best = Double.MAX_VALUE;
        for (BlockPos p : list) {
            double dx = x - p.getX();
            double dz = z - p.getZ();
            best = Math.min(best, dx * dx + dz * dz);
        }
        return Math.sqrt(best);
    }

    private static double centerDistance(ChunkPos pos) {
        return distance(pos.getMiddleBlockX(), pos.getMiddleBlockZ());
    }

    private static boolean fullyVoid(ChunkPos pos) {
        return centerDistance(pos) - 12 > VOID_RADIUS;
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk) {
        if (fullyVoid(chunk.getPos())) {
            return CompletableFuture.completedFuture(chunk);
        }
        return super.fillFromNoise(blender, random, structures, chunk);
    }

    @Override
    public void buildSurface(WorldGenRegion region, StructureManager structures, RandomState random, ChunkAccess chunk) {
        if (!fullyVoid(chunk.getPos())) {
            super.buildSurface(region, structures, random, chunk);
        }
    }

    @Override
    public void applyCarvers(WorldGenRegion region, long seed, RandomState random, BiomeManager biomes, StructureManager structures,
                             ChunkAccess chunk, GenerationStep.Carving step) {
        if (!fullyVoid(chunk.getPos())) {
            super.applyCarvers(region, seed, random, biomes, structures, chunk, step);
        }
    }

    @Override
    public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structures) {
        if (fullyVoid(chunk.getPos())) {
            return;
        }
        super.applyBiomeDecoration(level, chunk, structures);
        alter(chunk);
    }

    @Override
    public void spawnOriginalMobs(WorldGenRegion region) {
        if (!fullyVoid(region.getCenter())) {
            super.spawnOriginalMobs(region);
        }
    }

    /** Ce qui rend la copie fausse, colonne par colonne. */
    private static void alter(ChunkAccess chunk) {
        ChunkPos cp = chunk.getPos();
        boolean allCopied = centerDistance(cp) + 12 < COPY_RADIUS;
        RandomSource rnd = RandomSource.create(cp.toLong() ^ 0xC0B1E5L);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int minY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int x = cp.getMinBlockX() + lx;
                int z = cp.getMinBlockZ() + lz;
                double d = allCopied ? 0 : distance(x, z);
                int top = maxY;
                while (top > minY && chunk.getBlockState(m.set(x, top, z)).isAir()) {
                    top--;
                }
                if (d > VOID_RADIUS) {
                    for (int y = top; y >= minY; y--) {
                        chunk.setBlockState(m.set(x, y, z), AIR, false);
                    }
                } else if (d > COPY_RADIUS && rnd.nextFloat() < Math.min(1.0, (d - COPY_RADIUS) / 24.0)) {
                    grayColumn(chunk, m, x, z, top, minY, rnd);
                } else {
                    wrongColumn(chunk, m, x, z, top, minY, rnd);
                }
            }
        }
    }

    /** « Pas fini de copier » : tout devient gris, sans texture ; les plantes n'existent pas encore. */
    private static void grayColumn(ChunkAccess chunk, BlockPos.MutableBlockPos m, int x, int z, int top, int minY, RandomSource rnd) {
        int groundLeft = -1;
        for (int y = top; y >= minY; y--) {
            BlockState s = chunk.getBlockState(m.set(x, y, z));
            if (s.isAir()) {
                continue;
            }
            BlockState out;
            boolean ground = false;
            if (!s.getFluidState().isEmpty()) {
                out = Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState();
                ground = true;
            } else if (s.is(BlockTags.LEAVES)) {
                out = rnd.nextBoolean() ? AIR : Blocks.LIGHT_GRAY_STAINED_GLASS.defaultBlockState();
            } else if (s.is(BlockTags.LOGS)) {
                out = Blocks.GRAY_CONCRETE.defaultBlockState();
            } else if (s.canBeReplaced()) {
                out = AIR;
            } else {
                out = (rnd.nextFloat() < 0.85F ? Blocks.LIGHT_GRAY_CONCRETE : Blocks.WHITE_CONCRETE).defaultBlockState();
                ground = true;
            }
            chunk.setBlockState(m, out, false);
            if (ground && groundLeft < 0) {
                groundLeft = 6;
            }
            if (groundLeft >= 0 && --groundLeft < 0) {
                return;
            }
        }
    }

    /** Dans la zone copiée : les fleurs sont mortes, les arbres ont perdu une partie de leurs feuilles. */
    private static void wrongColumn(ChunkAccess chunk, BlockPos.MutableBlockPos m, int x, int z, int top, int minY, RandomSource rnd) {
        int bottom = Math.max(minY, top - 40);
        for (int y = top; y >= bottom; y--) {
            BlockState s = chunk.getBlockState(m.set(x, y, z));
            if (s.isAir()) {
                continue;
            }
            if (s.is(BlockTags.SMALL_FLOWERS)) {
                chunk.setBlockState(m, Blocks.DEAD_BUSH.defaultBlockState(), false);
            } else if (s.is(BlockTags.TALL_FLOWERS) && s.hasProperty(DoublePlantBlock.HALF)) {
                chunk.setBlockState(m, s.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER ? Blocks.DEAD_BUSH.defaultBlockState() : AIR, false);
            } else if (s.is(BlockTags.LEAVES) && rnd.nextFloat() < 0.3F) {
                chunk.setBlockState(m, AIR, false);
            }
        }
    }
}
