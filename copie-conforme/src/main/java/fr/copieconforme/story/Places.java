package fr.copieconforme.story;

import fr.copieconforme.registry.ModBlocks;
import fr.copieconforme.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Les lieux de l'histoire, construits bloc par bloc la première fois que le monde démarre :
 * la cabane du Disparu (et sa cave), la vieille mine, et un hameau s'il n'y a pas de vrai village près du spawn.
 */
public final class Places {
    public static final int MINE_DEPTH = 22;
    public static final int TUNNEL = 26;

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private Places() {
    }

    // ---------------------------------------------------------------- repères (cabane : origine = coin nord-ouest, niveau des pieds)
    public static BlockPos cabinCenter(BlockPos c) {
        return c.offset(4, 0, 3);
    }

    public static BlockPos lectern(BlockPos c) {
        return c.offset(4, 0, 2);
    }

    public static BlockPos door(BlockPos c) {
        return c.offset(4, 0, 6);
    }

    public static BlockPos trapdoor(BlockPos c) {
        return c.offset(6, -1, 4);
    }

    public static BlockPos altar(BlockPos c) {
        return c.offset(4, -5, 3);
    }

    public static BlockPos cabinImprint(BlockPos c) {
        return c.offset(4, -4, 0);
    }

    public static BlockPos portal(BlockPos c) {
        return c.offset(12, 0, 2);
    }

    public static AABB cabinInside(BlockPos c) {
        return box(c.offset(1, 0, 1), c.offset(7, 3, 5));
    }

    public static AABB cellar(BlockPos c) {
        return box(c.offset(1, -6, 0), c.offset(7, -2, 6));
    }

    // ---------------------------------------------------------------- repères (mine : origine = case du puits au niveau du sol)
    public static BlockPos mineBottom(BlockPos m) {
        return m.offset(0, -MINE_DEPTH, 1);
    }

    public static BlockPos mineImprint(BlockPos m) {
        return m.offset(0, -MINE_DEPTH + 1, TUNNEL + 4);
    }

    public static BlockPos mineCrevice(BlockPos m) {
        return m.offset(3, -MINE_DEPTH, TUNNEL + 12);
    }

    /** Tout ce qui est sous terre : remonter le puits, c'est en sortir. */
    public static AABB mineBounds(BlockPos m) {
        return new AABB(m.getX() - 5, m.getY() - MINE_DEPTH - 3, m.getZ() - 3, m.getX() + 6, m.getY() - 2, m.getZ() + TUNNEL + 14);
    }

    public static List<BlockPos> portalFrame(BlockPos p) {
        List<BlockPos> frame = new ArrayList<>();
        for (int x = 0; x <= 3; x++) {
            frame.add(p.offset(x, 0, 0));
        }
        for (int y = 1; y <= 3; y++) {
            frame.add(p.offset(0, y, 0));
            frame.add(p.offset(3, y, 0));
        }
        for (int x = 0; x <= 3; x++) {
            frame.add(p.offset(x, 4, 0));
        }
        return frame;
    }

    private static AABB box(BlockPos a, BlockPos b) {
        return new AABB(a.getX(), a.getY(), a.getZ(), b.getX() + 1, b.getY() + 1, b.getZ() + 1);
    }

    // ---------------------------------------------------------------- choix des emplacements
    public record Site(BlockPos pos, double angle) {
    }

    /**
     * Cherche un endroit sec et assez plat entre minDist et maxDist de from, loin des directions déjà prises,
     * sans générer de chunk : les hauteurs viennent directement du générateur de terrain.
     */
    public static Site findSite(ServerLevel level, BlockPos from, int minDist, int maxDist, List<Double> avoid, double avoidRad,
                                int half, int maxSlope, boolean preferForest, RandomSource rnd) {
        ChunkGenerator gen = level.getChunkSource().getGenerator();
        RandomState rs = level.getChunkSource().randomState();
        int[][] samples = {{0, 0}, {-half, -half}, {half, -half}, {-half, half}, {half, half}};
        Site best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 64; i++) {
            double angle = rnd.nextDouble() * Math.PI * 2;
            if (nearAngle(angle, avoid, avoidRad)) {
                continue;
            }
            double dist = minDist + rnd.nextDouble() * (maxDist - minDist);
            int x = from.getX() + (int) Math.round(Math.cos(angle) * dist);
            int z = from.getZ() + (int) Math.round(Math.sin(angle) * dist);
            int lo = Integer.MAX_VALUE;
            int hi = Integer.MIN_VALUE;
            int center = 0;
            boolean wet = false;
            for (int k = 0; k < samples.length; k++) {
                int sx = x + samples[k][0];
                int sz = z + samples[k][1];
                int top = gen.getBaseHeight(sx, sz, Heightmap.Types.WORLD_SURFACE_WG, level, rs);
                int floor = gen.getBaseHeight(sx, sz, Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
                if (top > floor) {
                    wet = true;
                    break;
                }
                if (k == 0) {
                    center = top;
                }
                lo = Math.min(lo, top);
                hi = Math.max(hi, top);
            }
            if (wet || center <= level.getSeaLevel() + 1 || hi - lo > maxSlope) {
                continue;
            }
            Holder<Biome> biome = level.getBiome(new BlockPos(x, center, z));
            if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER) || biome.is(BiomeTags.IS_BEACH)) {
                continue;
            }
            double score = -(hi - lo) * 1.5 + rnd.nextDouble();
            if (preferForest && (biome.is(BiomeTags.IS_FOREST) || biome.is(BiomeTags.IS_TAIGA))) {
                score += 4.0;
            }
            if (score > bestScore) {
                bestScore = score;
                best = new Site(new BlockPos(x, center, z), angle);
            }
        }
        if (best == null) {
            // Monde difficile (océan, montagnes) : on prend un point quand même, les fondations s'adapteront.
            double angle = rnd.nextDouble() * Math.PI * 2;
            double dist = (minDist + maxDist) / 2.0;
            int x = from.getX() + (int) Math.round(Math.cos(angle) * dist);
            int z = from.getZ() + (int) Math.round(Math.sin(angle) * dist);
            int y = Math.max(gen.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, rs), level.getSeaLevel() + 1);
            best = new Site(new BlockPos(x, y, z), angle);
        }
        return best;
    }

    private static boolean nearAngle(double angle, List<Double> avoid, double rad) {
        for (double a : avoid) {
            double d = Math.abs(Math.atan2(Math.sin(angle - a), Math.cos(angle - a)));
            if (d < rad) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- la cabane du Disparu
    public static void buildCabin(ServerLevel level, BlockPos o, BlockPos village, BlockPos mine, RandomSource rnd) {
        B b = new B(level, o, rnd, false);
        // Clairière (portail compris) : arbres et relief disparaissent au-dessus du plancher.
        b.clear(-3, 0, -3, 17, 16, 9);
        for (int x = -3; x <= 17; x++) {
            for (int z = -3; z <= 9; z++) {
                b.underfill(x, z, -2, 10, Blocks.DIRT.defaultBlockState());
                float r = rnd.nextFloat();
                b.set(x, -1, z, r < 0.6F ? Blocks.GRASS_BLOCK.defaultBlockState() : r < 0.8F ? Blocks.COARSE_DIRT.defaultBlockState() : Blocks.PODZOL.defaultBlockState());
            }
        }
        for (int z = 7; z <= 9; z++) {
            b.set(4, -1, z, Blocks.DIRT_PATH.defaultBlockState());
        }

        // Fondations et plancher
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 6; z++) {
                boolean edge = x == 0 || x == 8 || z == 0 || z == 6;
                b.set(x, -2, z, Blocks.COBBLESTONE.defaultBlockState());
                b.set(x, -1, z, edge ? (rnd.nextFloat() < 0.3F ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE).defaultBlockState()
                        : (rnd.nextFloat() < 0.25F ? Blocks.DARK_OAK_PLANKS : Blocks.SPRUCE_PLANKS).defaultBlockState());
            }
        }

        // Murs : poteaux aux coins, planches, sablière tout en haut
        for (int y = 0; y <= 3; y++) {
            for (int x = 0; x <= 8; x++) {
                for (int z = 0; z <= 6; z++) {
                    boolean ew = x == 0 || x == 8;
                    boolean ns = z == 0 || z == 6;
                    if (!ew && !ns) {
                        continue;
                    }
                    BlockState s;
                    if (ew && ns) {
                        s = log(Blocks.SPRUCE_LOG, Direction.Axis.Y);
                    } else if (y == 3) {
                        s = log(Blocks.SPRUCE_LOG, ew ? Direction.Axis.Z : Direction.Axis.X);
                    } else {
                        s = Blocks.SPRUCE_PLANKS.defaultBlockState();
                    }
                    b.set(x, y, z, s);
                }
            }
        }
        // Fenêtres (celle de l'ouest est brisée, une toile d'araignée à la place)
        b.set(2, 1, 0, Blocks.GLASS_PANE.defaultBlockState());
        b.set(6, 1, 0, Blocks.GLASS_PANE.defaultBlockState());
        b.set(8, 1, 3, Blocks.GLASS_PANE.defaultBlockState());
        b.set(2, 1, 6, Blocks.GLASS_PANE.defaultBlockState());
        b.set(0, 1, 3, Blocks.COBWEB.defaultBlockState());
        // Porte au sud
        BlockState door = Blocks.SPRUCE_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH)
                .setValue(DoorBlock.HINGE, DoorHingeSide.LEFT).setValue(DoorBlock.OPEN, false);
        b.set(4, 0, 6, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        b.set(4, 1, 6, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        // Pignons puis toit à deux pans (faîtage est-ouest, débord d'un bloc)
        for (int z = 0; z <= 6; z++) {
            for (int y = 4; y < roofY(z); y++) {
                b.set(0, y, z, Blocks.SPRUCE_PLANKS.defaultBlockState());
                b.set(8, y, z, Blocks.SPRUCE_PLANKS.defaultBlockState());
            }
        }
        for (int x = -1; x <= 9; x++) {
            for (int z = -1; z <= 7; z++) {
                if (z == 3) {
                    b.set(x, roofY(z), z, Blocks.DARK_OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
                } else {
                    b.set(x, roofY(z), z, Blocks.DARK_OAK_STAIRS.defaultBlockState()
                            .setValue(StairBlock.FACING, z < 3 ? Direction.SOUTH : Direction.NORTH).setValue(StairBlock.HALF, Half.BOTTOM));
                }
            }
        }

        // Intérieur
        b.set(4, 0, 2, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.FACING, Direction.SOUTH));
        b.set(1, 0, 1, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.EAST));
        b.set(7, 0, 1, Blocks.GRAY_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH).setValue(BedBlock.PART, BedPart.HEAD));
        b.set(7, 0, 2, Blocks.GRAY_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH).setValue(BedBlock.PART, BedPart.FOOT));
        b.set(1, 0, 5, Blocks.CRAFTING_TABLE.defaultBlockState());
        b.set(7, 0, 5, Blocks.CAULDRON.defaultBlockState());
        b.set(2, 0, 1, candles(3));
        b.set(7, 0, 4, candles(2));
        b.set(1, 2, 1, Blocks.COBWEB.defaultBlockState());
        b.set(7, 2, 5, Blocks.COBWEB.defaultBlockState());
        b.set(2, 4, 3, Blocks.COBWEB.defaultBlockState());
        b.set(6, -1, 4, Blocks.SPRUCE_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.TOP)
                .setValue(TrapDoorBlock.FACING, Direction.NORTH).setValue(TrapDoorBlock.OPEN, false));

        // La cave : murs de deepslate, l'autel au centre, l'Empreinte du Disparu dans une niche
        for (int x = 1; x <= 7; x++) {
            for (int y = -6; y <= -2; y++) {
                for (int z = 0; z <= 6; z++) {
                    float r = rnd.nextFloat();
                    b.set(x, y, z, (r < 0.6F ? Blocks.DEEPSLATE_BRICKS : r < 0.85F ? Blocks.CRACKED_DEEPSLATE_BRICKS : Blocks.COBBLED_DEEPSLATE).defaultBlockState());
                }
            }
        }
        b.fill(2, -5, 1, 6, -3, 5, AIR);
        for (int x = 2; x <= 6; x++) {
            for (int z = 1; z <= 5; z++) {
                b.set(x, -6, z, Blocks.POLISHED_DEEPSLATE.defaultBlockState());
            }
        }
        for (int y = -2; y >= -5; y--) {
            b.set(6, y, 4, Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.WEST));
        }
        b.set(4, -5, 3, ModBlocks.ALTAR.get().defaultBlockState());
        b.set(4, -4, 0, AIR);
        b.set(3, -4, 0, Blocks.CHISELED_DEEPSLATE.defaultBlockState());
        b.set(5, -4, 0, Blocks.CHISELED_DEEPSLATE.defaultBlockState());
        b.set(4, -3, 0, Blocks.CHISELED_DEEPSLATE.defaultBlockState());
        b.set(2, -5, 1, Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));
        b.set(6, -5, 1, Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));
        b.set(2, -5, 5, Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));
        b.set(3, -5, 4, candles(2));
        b.set(5, -5, 2, candles(3));
        b.set(2, -5, 3, Blocks.SKELETON_SKULL.defaultBlockState().setValue(SkullBlock.ROTATION, 4));
        b.set(2, -3, 1, Blocks.COBWEB.defaultBlockState());
        b.set(6, -3, 1, Blocks.COBWEB.defaultBlockState());
        b.set(2, -3, 5, Blocks.COBWEB.defaultBlockState());

        b.fixShapes();

        b.wallSign(4, 1, 1, Blocks.SPRUCE_WALL_SIGN, Direction.SOUTH, "copieconforme.sign.cabin", DyeColor.RED, true);
        b.wallSign(3, -4, 5, Blocks.DARK_OAK_WALL_SIGN, Direction.NORTH, "copieconforme.sign.cellar", DyeColor.RED, true);

        BlockPos lecternPos = b.at(4, 0, 2);
        LecternBlock.tryPlaceBook(null, level, lecternPos, level.getBlockState(lecternPos), StoryBooks.journal(village, mine));

        if (level.getBlockEntity(b.at(1, 0, 1)) instanceof ChestBlockEntity chest) {
            ItemStack lantern = new ItemStack(ModItems.TRUTH_LANTERN.get());
            lantern.setDamageValue(lantern.getMaxDamage() / 2);
            chest.setItem(11, lantern);
            chest.setItem(13, new ItemStack(Items.CANDLE, 6));
            chest.setItem(15, new ItemStack(Items.TORCH, 6));
            chest.setItem(22, new ItemStack(Items.BREAD, 3));
        }
    }

    /** Hauteur du toit au-dessus de la rangée z (z = 3 : faîtage). */
    private static int roofY(int z) {
        return 3 + Math.min(z + 1, 7 - z);
    }

    // ---------------------------------------------------------------- la vieille mine
    /** Construit la mine et renvoie la position de ses torches (de la sortie vers la salle). */
    public static List<BlockPos> buildMine(ServerLevel level, BlockPos m, RandomSource rnd) {
        return buildMine(level, m, rnd, false);
    }

    /** copy = version « de travers » pour la Copie : torches froides, panneaux écrits à l'envers. */
    public static List<BlockPos> buildMine(ServerLevel level, BlockPos m, RandomSource rnd, boolean copy) {
        B b = new B(level, m, rnd, copy);
        int d = MINE_DEPTH;
        int l = TUNNEL;
        List<BlockPos> torches = new ArrayList<>();

        // Surface : une petite cabane de bois au-dessus du puits
        b.clear(-3, 0, -3, 3, 6, 3);
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                b.underfill(x, z, -2, 10, Blocks.DIRT.defaultBlockState());
                b.set(x, -1, z, (rnd.nextFloat() < 0.6F ? Blocks.COARSE_DIRT : Blocks.GRAVEL).defaultBlockState());
            }
        }
        for (int y = 0; y <= 2; y++) {
            b.set(-1, y, -1, log(Blocks.SPRUCE_LOG, Direction.Axis.Y));
            b.set(1, y, -1, log(Blocks.SPRUCE_LOG, Direction.Axis.Y));
            b.set(-1, y, 1, log(Blocks.SPRUCE_LOG, Direction.Axis.Y));
            b.set(1, y, 1, log(Blocks.SPRUCE_LOG, Direction.Axis.Y));
            b.set(0, y, -1, Blocks.SPRUCE_PLANKS.defaultBlockState());
        }
        b.fill(-1, 3, -1, 1, 3, 1, Blocks.SPRUCE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        b.set(-1, 2, 0, Blocks.COBWEB.defaultBlockState());
        b.set(2, 0, -2, Blocks.BARREL.defaultBlockState());

        // Les cases creusées (puits, galerie, salle, crevasse)
        Set<BlockPos> carved = new HashSet<>();
        for (int y = 0; y >= -d; y--) {
            carved.add(b.at(0, y, 0));
        }
        for (int z = 1; z <= l; z++) {
            for (int x = -1; x <= 1; x++) {
                for (int y = -d; y <= -d + 2; y++) {
                    carved.add(b.at(x, y, z));
                }
            }
        }
        for (int z = l + 1; z <= l + 7; z++) {
            for (int x = -3; x <= 3; x++) {
                for (int y = -d; y <= -d + 3; y++) {
                    carved.add(b.at(x, y, z));
                }
            }
        }
        int[][] crevice = {{1, l + 8}, {1, l + 9}, {1, l + 10}, {2, l + 10}, {3, l + 10}, {3, l + 11}, {3, l + 12}};
        for (int[] c : crevice) {
            carved.add(b.at(c[0], -d, c[1]));
            carved.add(b.at(c[0], -d + 1, c[1]));
        }
        for (BlockPos p : carved) {
            if (p.getY() < m.getY()) {
                level.setBlock(p, AIR, Block.UPDATE_CLIENTS);
            }
        }
        // Étanchéité : tout ce qui touche une case creusée et n'est pas solide (air, eau, lave, gravier) devient de la pierre.
        for (BlockPos p : carved) {
            if (p.getY() >= m.getY()) {
                continue;
            }
            for (Direction dir : Direction.values()) {
                BlockPos n = p.relative(dir);
                if (!carved.contains(n) && n.getY() < m.getY() - 1 && needsSeal(level.getBlockState(n))) {
                    level.setBlock(n, (n.getY() < 0 ? Blocks.COBBLED_DEEPSLATE : Blocks.COBBLESTONE).defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }

        // Puits : une échelle jusqu'en bas
        for (int y = 0; y >= -d; y--) {
            if (y < 0 && needsSeal(b.get(0, y, -1))) {
                b.set(0, y, -1, Blocks.COBBLESTONE.defaultBlockState());
            }
            b.set(0, y, 0, Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.SOUTH));
        }
        // Galerie : sol, rails cassés, étais, torches, toiles
        for (int z = 1; z <= l; z++) {
            for (int x = -1; x <= 1; x++) {
                b.set(x, -d - 1, z, (rnd.nextFloat() < 0.25F ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE).defaultBlockState());
            }
            if (z % 7 != 3 && rnd.nextFloat() < 0.85F) {
                b.set(0, -d, z, Blocks.RAIL.defaultBlockState().setValue(RailBlock.SHAPE, RailShape.NORTH_SOUTH));
            }
        }
        for (int z = 4; z <= l; z += 5) {
            for (int y = -d; y <= -d + 1; y++) {
                b.set(-1, y, z, log(Blocks.SPRUCE_LOG, Direction.Axis.Y));
                b.set(1, y, z, log(Blocks.SPRUCE_LOG, Direction.Axis.Y));
            }
            b.fill(-1, -d + 2, z, 1, -d + 2, z, Blocks.SPRUCE_PLANKS.defaultBlockState());
        }
        int side = 0;
        for (int z = 2; z <= l; z += 5) {
            int x = side++ % 2 == 0 ? -1 : 1;
            b.set(x, -d + 1, z, Blocks.WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, x < 0 ? Direction.EAST : Direction.WEST));
            torches.add(b.at(x, -d + 1, z));
        }
        b.set(1, -d + 2, 6, Blocks.COBWEB.defaultBlockState());
        b.set(-1, -d + 2, 11, Blocks.COBWEB.defaultBlockState());
        b.set(1, -d + 2, 16, Blocks.COBWEB.defaultBlockState());
        b.set(-1, -d + 2, 21, Blocks.COBWEB.defaultBlockState());
        // La seule lumière qui restera : la lanterne au pied de l'échelle.
        b.set(1, -d, 1, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));

        // La salle du fond : le piédestal et l'Empreinte de la Mine
        for (int z = l + 1; z <= l + 7; z++) {
            for (int x = -3; x <= 3; x++) {
                b.set(x, -d - 1, z, (rnd.nextFloat() < 0.5F ? Blocks.POLISHED_DEEPSLATE : Blocks.COBBLED_DEEPSLATE).defaultBlockState());
            }
        }
        for (int[] c : crevice) {
            b.set(c[0], -d - 1, c[1], Blocks.COBBLED_DEEPSLATE.defaultBlockState());
        }
        b.set(0, -d, l + 4, Blocks.CHISELED_POLISHED_BLACKSTONE.defaultBlockState());
        b.set(-1, -d, l + 4, candles(2));
        b.set(1, -d, l + 4, candles(3));
        b.set(-2, -d, l + 6, log(Blocks.BONE_BLOCK, Direction.Axis.X));
        b.set(2, -d, l + 2, log(Blocks.BONE_BLOCK, Direction.Axis.Z));
        b.set(-2, -d, l + 2, Blocks.SKELETON_SKULL.defaultBlockState().setValue(SkullBlock.ROTATION, 10));
        b.set(-3, -d + 3, l + 1, Blocks.COBWEB.defaultBlockState());
        b.set(3, -d + 3, l + 7, Blocks.COBWEB.defaultBlockState());
        int[][] roomTorches = {{-3, l + 2}, {3, l + 2}, {-3, l + 6}, {3, l + 6}};
        for (int[] t : roomTorches) {
            b.set(t[0], -d + 1, t[1], Blocks.WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, t[0] < 0 ? Direction.EAST : Direction.WEST));
            torches.add(b.at(t[0], -d + 1, t[1]));
        }

        b.fixShapes();

        b.standingSign(-2, 0, 2, Blocks.SPRUCE_SIGN, 0, "copieconforme.sign.mine", DyeColor.WHITE, false);
        b.wallSign(-1, -d + 1, l + 7, Blocks.SPRUCE_WALL_SIGN, Direction.NORTH, "copieconforme.sign.chamber", DyeColor.RED, true);
        return torches;
    }

    // ---------------------------------------------------------------- le hameau (s'il n'y a pas de vrai village assez près)
    /** Construit trois maisons autour d'une cloche et renvoie la position de la cloche. */
    public static BlockPos buildHamlet(ServerLevel level, BlockPos h, RandomSource rnd) {
        return buildHamlet(level, h, rnd, false);
    }

    public static BlockPos buildHamlet(ServerLevel level, BlockPos h, RandomSource rnd, boolean copy) {
        B b = new B(level, h, rnd, copy);
        b.clear(-13, 0, -13, 13, 10, 13);
        for (int x = -13; x <= 13; x++) {
            for (int z = -13; z <= 13; z++) {
                b.underfill(x, z, -2, 10, Blocks.DIRT.defaultBlockState());
                boolean path = x == 0 || z == 0;
                b.set(x, -1, z, path ? Blocks.DIRT_PATH.defaultBlockState()
                        : (rnd.nextFloat() < 0.85F ? Blocks.GRASS_BLOCK : Blocks.COARSE_DIRT).defaultBlockState());
            }
        }
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                b.set(x, -1, z, (rnd.nextFloat() < 0.7F ? Blocks.COBBLESTONE : Blocks.MOSSY_COBBLESTONE).defaultBlockState());
            }
        }
        b.set(0, 0, 0, Blocks.STONE_BRICKS.defaultBlockState());
        b.set(0, 1, 0, Blocks.BELL.defaultBlockState().setValue(BellBlock.ATTACHMENT, BellAttachType.FLOOR).setValue(BellBlock.FACING, Direction.EAST));
        hut(b, -10, -9, Direction.SOUTH, rnd);
        hut(b, 6, -10, Direction.SOUTH, rnd);
        hut(b, -3, 6, Direction.NORTH, rnd);
        b.set(4, 0, -4, log(Blocks.HAY_BLOCK, Direction.Axis.X));
        b.set(5, 0, -4, log(Blocks.HAY_BLOCK, Direction.Axis.X));
        b.set(4, 1, -4, log(Blocks.HAY_BLOCK, Direction.Axis.Z));
        well(b, 5, 3, rnd);
        b.fixShapes();
        return b.at(0, 1, 0);
    }

    /** Le puits du hameau (2x2, profond de six blocs). Ne regardez pas trop longtemps au fond. */
    private static void well(B b, int wx, int wz, RandomSource rnd) {
        for (int x = wx - 1; x <= wx + 2; x++) {
            for (int z = wz - 1; z <= wz + 2; z++) {
                boolean inner = x >= wx && x <= wx + 1 && z >= wz && z <= wz + 1;
                for (int y = -7; y <= -1; y++) {
                    b.set(x, y, z, inner && y > -7 ? Blocks.WATER.defaultBlockState() : wellStone(rnd));
                }
                if (!inner) {
                    b.set(x, 0, z, wellStone(rnd));
                }
            }
        }
        for (int[] c : new int[][]{{wx - 1, wz - 1}, {wx + 2, wz - 1}, {wx - 1, wz + 2}, {wx + 2, wz + 2}}) {
            b.set(c[0], 1, c[1], Blocks.OAK_FENCE.defaultBlockState());
            b.set(c[0], 2, c[1], Blocks.OAK_FENCE.defaultBlockState());
        }
        b.fill(wx - 1, 3, wz - 1, wx + 2, 3, wz + 2, Blocks.COBBLESTONE_SLAB.defaultBlockState());
    }

    private static BlockState wellStone(RandomSource rnd) {
        return (rnd.nextFloat() < 0.7F ? Blocks.COBBLESTONE : Blocks.MOSSY_COBBLESTONE).defaultBlockState();
    }

    private static void hut(B b, int hx, int hz, Direction doorSide, RandomSource rnd) {
        for (int x = hx; x <= hx + 4; x++) {
            for (int z = hz; z <= hz + 4; z++) {
                boolean edgeX = x == hx || x == hx + 4;
                boolean edgeZ = z == hz || z == hz + 4;
                b.set(x, -1, z, edgeX || edgeZ ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState());
                if (!edgeX && !edgeZ) {
                    continue;
                }
                for (int y = 0; y <= 2; y++) {
                    b.set(x, y, z, edgeX && edgeZ ? log(Blocks.OAK_LOG, Direction.Axis.Y) : Blocks.OAK_PLANKS.defaultBlockState());
                }
            }
        }
        b.fill(hx - 1, 3, hz - 1, hx + 5, 3, hz + 5, Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        int dx = switch (doorSide) {
            case EAST -> hx + 4;
            case WEST -> hx;
            default -> hx + 2;
        };
        int dz = switch (doorSide) {
            case SOUTH -> hz + 4;
            case NORTH -> hz;
            default -> hz + 2;
        };
        BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, doorSide.getOpposite())
                .setValue(DoorBlock.HINGE, DoorHingeSide.LEFT).setValue(DoorBlock.OPEN, false);
        b.set(dx, 0, dz, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        b.set(dx, 1, dz, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        // Fenêtres sur les deux côtés perpendiculaires à la porte
        if (doorSide.getAxis() == Direction.Axis.Z) {
            b.set(hx, 1, hz + 2, Blocks.GLASS_PANE.defaultBlockState());
            b.set(hx + 4, 1, hz + 2, Blocks.GLASS_PANE.defaultBlockState());
        } else {
            b.set(hx + 2, 1, hz, Blocks.GLASS_PANE.defaultBlockState());
            b.set(hx + 2, 1, hz + 4, Blocks.GLASS_PANE.defaultBlockState());
        }
        Direction back = doorSide.getOpposite();
        int bx = hx + 2 + back.getStepX();
        int bz = hz + 2 + back.getStepZ();
        BlockState bed = Blocks.WHITE_BED.defaultBlockState().setValue(BedBlock.FACING, back);
        b.set(bx, 0, bz, bed.setValue(BedBlock.PART, BedPart.HEAD));
        b.set(bx - back.getStepX(), 0, bz - back.getStepZ(), bed.setValue(BedBlock.PART, BedPart.FOOT));
        if (rnd.nextBoolean()) {
            b.set(hx + 1, 2, hz + 1, Blocks.COBWEB.defaultBlockState());
        }
    }

    /** Un vrai village sans cloche trouvée : on en pose une, sur un socle, au milieu. */
    public static BlockPos buildBellPost(ServerLevel level, BlockPos near) {
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, near.getX(), near.getZ());
        BlockPos base = new BlockPos(near.getX(), y, near.getZ());
        level.setBlock(base, Blocks.STONE_BRICKS.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(base.above(), Blocks.BELL.defaultBlockState().setValue(BellBlock.ATTACHMENT, BellAttachType.FLOOR)
                .setValue(BellBlock.FACING, Direction.EAST), Block.UPDATE_ALL);
        return base.above();
    }

    // ---------------------------------------------------------------- outils
    /** La version « copiée » d'un bloc : les lumières brûlent froid (bleu, 10 de lumière : plus assez pour le repousser). */
    public static BlockState wrong(BlockState s) {
        if (s.is(Blocks.TORCH)) {
            return Blocks.SOUL_TORCH.defaultBlockState();
        }
        if (s.is(Blocks.WALL_TORCH)) {
            return Blocks.SOUL_WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, s.getValue(WallTorchBlock.FACING));
        }
        if (s.is(Blocks.LANTERN)) {
            return Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, s.getValue(LanternBlock.HANGING))
                    .setValue(LanternBlock.WATERLOGGED, s.getValue(LanternBlock.WATERLOGGED));
        }
        if (s.is(Blocks.CAMPFIRE)) {
            return Blocks.SOUL_CAMPFIRE.withPropertiesOf(s);
        }
        return s;
    }

    private static BlockState log(Block block, Direction.Axis axis) {
        return block.defaultBlockState().setValue(RotatedPillarBlock.AXIS, axis);
    }

    private static BlockState candles(int count) {
        return Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, count).setValue(CandleBlock.LIT, false);
    }

    static boolean soft(BlockState s) {
        return s.isAir() || s.canBeReplaced() || !s.getFluidState().isEmpty() || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS);
    }

    private static boolean needsSeal(BlockState s) {
        return s.isAir() || s.canBeReplaced() || !s.getFluidState().isEmpty() || s.getBlock() instanceof FallingBlock || s.is(BlockTags.LEAVES);
    }

    /** Petit outil de construction en coordonnées relatives. */
    private static final class B {
        final ServerLevel level;
        final BlockPos o;
        final RandomSource rnd;
        final List<BlockPos> placed = new ArrayList<>();
        final boolean copy;

        B(ServerLevel level, BlockPos o, RandomSource rnd, boolean copy) {
            this.level = level;
            this.o = o;
            this.rnd = rnd;
            this.copy = copy;
        }

        BlockPos at(int x, int y, int z) {
            return this.o.offset(x, y, z);
        }

        BlockState get(int x, int y, int z) {
            return this.level.getBlockState(this.at(x, y, z));
        }

        void set(int x, int y, int z, BlockState state) {
            BlockPos p = this.at(x, y, z);
            if (this.copy) {
                state = wrong(state);
            }
            this.level.setBlock(p, state, Block.UPDATE_CLIENTS);
            if (!state.isAir()) {
                this.placed.add(p);
            }
        }

        void fill(int x1, int y1, int z1, int x2, int y2, int z2, BlockState state) {
            for (int x = x1; x <= x2; x++) {
                for (int y = y1; y <= y2; y++) {
                    for (int z = z1; z <= z2; z++) {
                        this.set(x, y, z, state);
                    }
                }
            }
        }

        /** Vide une zone en prévenant les voisins : les feuilles orphelines finiront par tomber d'elles-mêmes. */
        void clear(int x1, int y1, int z1, int x2, int y2, int z2) {
            for (int x = x1; x <= x2; x++) {
                for (int y = y1; y <= y2; y++) {
                    for (int z = z1; z <= z2; z++) {
                        BlockPos p = this.at(x, y, z);
                        if (!this.level.getBlockState(p).isAir()) {
                            this.level.setBlock(p, AIR, Block.UPDATE_ALL);
                        }
                    }
                }
            }
        }

        /** Bouche les creux sous un sol, jusqu'au premier bloc solide. */
        void underfill(int x, int z, int fromY, int depth, BlockState fill) {
            for (int y = fromY; y > fromY - depth; y--) {
                if (!soft(this.get(x, y, z))) {
                    break;
                }
                this.set(x, y, z, fill);
            }
        }

        /** Raccorde vitres, escaliers et barrières à leurs voisins (posés sans mise à jour). */
        void fixShapes() {
            for (BlockPos p : this.placed) {
                BlockState s = this.level.getBlockState(p);
                BlockState u = Block.updateFromNeighbourShapes(s, this.level, p);
                if (u != s) {
                    this.level.setBlock(p, u, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
        }

        void wallSign(int x, int y, int z, Block block, Direction facing, String key, DyeColor color, boolean glowing) {
            this.writeSign(this.at(x, y, z), block.defaultBlockState().setValue(WallSignBlock.FACING, facing), key, color, glowing);
        }

        void standingSign(int x, int y, int z, Block block, int rotation, String key, DyeColor color, boolean glowing) {
            this.writeSign(this.at(x, y, z), block.defaultBlockState().setValue(StandingSignBlock.ROTATION, rotation), key, color, glowing);
        }

        /** Panneau ciré (on ne peut pas le modifier) ; le texte rouge lumineux se lit même dans le noir. */
        private void writeSign(BlockPos pos, BlockState state, String key, DyeColor color, boolean glowing) {
            this.level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (this.level.getBlockEntity(pos) instanceof SignBlockEntity sign) {
                SignText text = new SignText();
                for (int i = 0; i < 4; i++) {
                    // Dans la Copie, le texte est écrit en miroir (lignes et lettres à l'envers).
                    text = text.setMessage(i, this.copy ? Component.translatable(key + "." + (4 - i) + ".rev")
                            : Component.translatable(key + "." + (i + 1)));
                }
                sign.setText(text.setColor(color).setHasGlowingText(glowing), true);
                sign.setWaxed(true);
            }
        }
    }
}
