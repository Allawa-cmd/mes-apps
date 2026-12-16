package fr.copieconforme.boss;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * L'arène d'un boss, construite dans le ciel (y = 200) au-dessus des joueurs : rien n'est abîmé dans le monde.
 * Les joueurs proches y sont emmenés ; à la fin du combat (ou si tout le monde part), chacun revient exactement
 * où il était et l'arène disparaît.
 */
public final class BossArena {
    public enum Kind { CAVERNE, FORET, THEATRE }

    private static final int R = 17;
    private static final int H = 16;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
    public final BlockPos center;
    public final Kind kind;
    private final Map<UUID, Vec3> returns = new HashMap<>();
    private boolean closed;
    /** Les arènes ouvertes (refermées si le serveur s'arrête en plein combat). */
    private static final List<BossArena> OPEN = new ArrayList<>();

    private BossArena(BlockPos center, Kind kind) {
        this.center = center;
        this.kind = kind;
    }

    /** Construit l'arène au-dessus de ce joueur et y emmène tous les joueurs à moins de 32 blocs. */
    @javax.annotation.Nullable
    public static BossArena open(ServerLevel level, ServerPlayer host, Kind kind) {
        BlockPos c = freeSpot(level, host);
        if (c == null) {
            return null;
        }
        BossArena arena = new BossArena(c, kind);
        OPEN.add(arena);
        arena.build(level, level.getRandom());
        int i = 0;
        for (ServerPlayer p : level.players()) {
            if (p == host || p.distanceTo(host) < 32) {
                arena.returns.put(p.getUUID(), p.position());
                double a = i++ * 0.7;
                p.teleportTo(level, c.getX() + 0.5 + Math.cos(a) * 1.5, c.getY() + 1, c.getZ() + 12.5 + Math.sin(a), 180.0F, 0.0F);
                p.fallDistance = 0;
            }
        }
        return arena;
    }

    /** Un endroit du ciel entièrement vide (on n'efface jamais une construction en refermant l'arène). */
    @javax.annotation.Nullable
    private static BlockPos freeSpot(ServerLevel level, ServerPlayer host) {
        int top = level.getMaxBuildHeight() - H - 4;
        for (int y = 200; y <= top; y += 8) {
            BlockPos c = new BlockPos(host.getBlockX(), y, host.getBlockZ());
            boolean empty = true;
            for (BlockPos p : BlockPos.betweenClosed(c.offset(-R - 1, -2, -R - 1), c.offset(R + 1, H + 2, R + 1))) {
                if (!level.getBlockState(p).isAir()) {
                    empty = false;
                    break;
                }
            }
            if (empty) {
                return c;
            }
        }
        return null;
    }

    /** Ouvre l'arène et fait apparaître le boss ; null si le ciel n'est pas libre au-dessus du joueur. */
    @javax.annotation.Nullable
    public static HorrorBoss summon(ServerPlayer player, String which) {
        ServerLevel level = player.serverLevel();
        Kind kind = switch (which) {
            case "mere" -> Kind.CAVERNE;
            case "roi" -> Kind.FORET;
            default -> Kind.THEATRE;
        };
        HorrorBoss boss = switch (which) {
            case "mere" -> fr.copieconforme.registry.ModEntities.MERE.get().create(level);
            case "roi" -> fr.copieconforme.registry.ModEntities.ROI_ARBRE.get().create(level);
            default -> fr.copieconforme.registry.ModEntities.MARIONNETTISTE_GEANT.get().create(level);
        };
        if (boss == null) {
            return null;
        }
        BossArena arena = open(level, player, kind);
        if (arena == null) {
            return null;
        }
        Vec3 spot = arena.bossSpot();
        double y = which.equals("marionnettiste") ? spot.y + 5.0 : spot.y;
        boss.moveTo(spot.x, y, spot.z, 0.0F, 0.0F);
        boss.setYHeadRot(0.0F);
        boss.setYBodyRot(0.0F);
        boss.setArena(arena);
        level.addFreshEntity(boss);
        return boss;
    }

    /** Le serveur s'arrête : tout le monde redescend, les arènes disparaissent. */
    public static void closeAll(net.minecraft.server.MinecraftServer server) {
        for (BossArena a : new ArrayList<>(OPEN)) {
            a.close(server.overworld());
        }
        OPEN.clear();
    }

    /** Où le boss apparaît (au fond de l'arène, face aux joueurs). */
    public Vec3 bossSpot() {
        return Vec3.atBottomCenterOf(this.center.offset(0, 1, -9));
    }

    public void close(ServerLevel level) {
        if (this.closed) {
            return;
        }
        this.closed = true;
        OPEN.remove(this);
        for (Map.Entry<UUID, Vec3> e : this.returns.entrySet()) {
            if (level.getPlayerByUUID(e.getKey()) instanceof ServerPlayer p) {
                Vec3 back = e.getValue();
                p.teleportTo(level, back.x, back.y, back.z, p.getYRot(), p.getXRot());
                p.fallDistance = 0;
            }
        }
        BlockState air = Blocks.AIR.defaultBlockState();
        for (BlockPos p : BlockPos.betweenClosed(this.center.offset(-R - 1, -2, -R - 1), this.center.offset(R + 1, H + 2, R + 1))) {
            if (!level.getBlockState(p).isAir()) {
                level.setBlock(p, air, FLAGS);
            }
        }
    }

    private void build(ServerLevel level, RandomSource rnd) {
        for (BlockPos p : BlockPos.betweenClosed(this.center.offset(-R - 1, -2, -R - 1), this.center.offset(R + 1, H + 2, R + 1))) {
            int dx = p.getX() - this.center.getX();
            int dy = p.getY() - this.center.getY();
            int dz = p.getZ() - this.center.getZ();
            double d = Math.sqrt(dx * dx + dz * dz + Math.max(0, dy - 4) * Math.max(0, dy - 4) * 2.2);
            BlockState s;
            if (dy < 0) {
                s = this.floor(rnd, dy);
            } else if (d >= R) {
                s = d < R + 1.6 ? this.wall(rnd, dy) : null;
            } else {
                s = Blocks.AIR.defaultBlockState();
            }
            if (s != null) {
                level.setBlock(p.immutable(), s, FLAGS);
            }
        }
        this.decorate(level, rnd);
    }

    private BlockState floor(RandomSource rnd, int dy) {
        return switch (this.kind) {
            case CAVERNE -> (rnd.nextFloat() < 0.6F ? Blocks.CRIMSON_NYLIUM : rnd.nextBoolean() ? Blocks.NETHER_WART_BLOCK : Blocks.MUD).defaultBlockState();
            case FORET -> (rnd.nextFloat() < 0.5F ? Blocks.PODZOL : rnd.nextBoolean() ? Blocks.COARSE_DIRT : Blocks.ROOTED_DIRT).defaultBlockState();
            case THEATRE -> (dy == -1 ? Blocks.DARK_OAK_PLANKS : Blocks.SPRUCE_PLANKS).defaultBlockState();
        };
    }

    private BlockState wall(RandomSource rnd, int dy) {
        return switch (this.kind) {
            case CAVERNE -> (rnd.nextFloat() < 0.08F ? Blocks.SHROOMLIGHT : rnd.nextFloat() < 0.5F ? Blocks.NETHER_WART_BLOCK : Blocks.CRIMSON_HYPHAE).defaultBlockState();
            case FORET -> (rnd.nextFloat() < 0.5F ? Blocks.DARK_OAK_LOG : Blocks.BLACK_CONCRETE).defaultBlockState();
            case THEATRE -> (dy < 7 ? Blocks.RED_WOOL : rnd.nextFloat() < 0.5F ? Blocks.DARK_OAK_PLANKS : Blocks.BLACK_WOOL).defaultBlockState();
        };
    }

    private void decorate(ServerLevel level, RandomSource rnd) {
        BlockPos c = this.center;
        switch (this.kind) {
            case CAVERNE -> {
                for (int i = 0; i < 14; i++) {
                    BlockPos p = c.offset(rnd.nextInt(R * 2 - 6) - R + 3, 0, rnd.nextInt(R * 2 - 6) - R + 3);
                    if (p.distSqr(c.offset(0, 0, -9)) > 30 && p.distSqr(c.offset(0, 0, 12)) > 12) {
                        level.setBlock(p, Blocks.WEEPING_VINES.defaultBlockState(), FLAGS);
                        level.setBlock(p.above(H - 4), Blocks.CRIMSON_ROOTS.defaultBlockState(), FLAGS);
                    }
                }
            }
            case FORET -> {
                for (int i = 0; i < 12; i++) {
                    double a = rnd.nextDouble() * Math.PI * 2;
                    double r = 9 + rnd.nextDouble() * 6;
                    BlockPos base = c.offset((int) (Math.cos(a) * r), 0, (int) (Math.sin(a) * r));
                    int h = 4 + rnd.nextInt(4);
                    for (int y = 0; y < h; y++) {
                        level.setBlock(base.above(y), Blocks.STRIPPED_DARK_OAK_LOG.defaultBlockState(), FLAGS);
                    }
                }
                for (int i = 0; i < 6; i++) {
                    level.setBlock(c.offset(rnd.nextInt(20) - 10, 0, rnd.nextInt(20) - 10), Blocks.DEAD_BUSH.defaultBlockState(), FLAGS);
                }
            }
            case THEATRE -> {
                // La scène (au fond), des rangées de sièges vides, deux projecteurs.
                for (int x = -12; x <= 12; x++) {
                    for (int z = -16; z <= -5; z++) {
                        level.setBlock(c.offset(x, 0, z), Blocks.DARK_OAK_PLANKS.defaultBlockState(), FLAGS);
                    }
                }
                for (int row = 0; row < 4; row++) {
                    for (int x = -10; x <= 10; x += 2) {
                        if (Math.abs(x) > 1) {
                            level.setBlock(c.offset(x, 0, 3 + row * 3), Blocks.RED_WOOL.defaultBlockState(), FLAGS);
                        }
                    }
                }
                level.setBlock(c.offset(-8, 1, -5), Blocks.SOUL_LANTERN.defaultBlockState(), FLAGS);
                level.setBlock(c.offset(8, 1, -5), Blocks.SOUL_LANTERN.defaultBlockState(), FLAGS);
                // La rampe : des bougies au bord de la scène, et une lumière froide (invisible) sur le Marionnettiste.
                for (int x = -11; x <= 11; x += 2) {
                    level.setBlock(c.offset(x, 1, -5), Blocks.CANDLE.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.CandleBlock.CANDLES, 3)
                            .setValue(net.minecraft.world.level.block.CandleBlock.LIT, true), FLAGS);
                }
                for (int dx = -4; dx <= 4; dx += 4) {
                    for (int dy = 3; dy <= 9; dy += 3) {
                        level.setBlock(c.offset(dx, dy, -8), Blocks.LIGHT.defaultBlockState()
                                .setValue(net.minecraft.world.level.block.LightBlock.LEVEL, 9), FLAGS);
                    }
                }
            }
        }
    }
}
