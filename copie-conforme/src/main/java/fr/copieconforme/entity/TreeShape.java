package fr.copieconforme.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * La forme d'un arbre : ses blocs (positions relatives au pied du tronc). On la prend sur un vrai arbre
 * (qui disparaît du monde : c'était lui) ou on en fabrique une, comme un chêne ordinaire.
 */
public final class TreeShape {
    public final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
    public int trunk;

    private TreeShape() {
    }

    public BlockState log() {
        BlockState s = this.blocks.get(BlockPos.ZERO);
        return s != null ? s : Blocks.OAK_LOG.defaultBlockState();
    }

    public CompoundTag toTag() {
        int[] data = new int[this.blocks.size() * 2];
        int i = 0;
        for (Map.Entry<BlockPos, BlockState> e : this.blocks.entrySet()) {
            BlockPos p = e.getKey();
            data[i++] = ((p.getX() + 16) & 31) | (((p.getY() + 4) & 31) << 5) | (((p.getZ() + 16) & 31) << 10);
            data[i++] = Block.getId(e.getValue());
        }
        CompoundTag tag = new CompoundTag();
        tag.putIntArray("b", data);
        tag.putInt("t", this.trunk);
        return tag;
    }

    public static TreeShape fromTag(CompoundTag tag) {
        TreeShape shape = new TreeShape();
        int[] data = tag.getIntArray("b");
        for (int i = 0; i + 1 < data.length; i += 2) {
            int packed = data[i];
            BlockPos p = new BlockPos((packed & 31) - 16, ((packed >> 5) & 31) - 4, ((packed >> 10) & 31) - 16);
            shape.blocks.put(p, Block.stateById(data[i + 1]));
        }
        shape.trunk = tag.getInt("t");
        return shape;
    }

    /** Un vrai arbre dont le tronc commence en base ? (tronc simple de 4 à 8 bûches, feuilles naturelles, sur de la terre). */
    @Nullable
    public static TreeShape capture(ServerLevel level, BlockPos base) {
        BlockState first = level.getBlockState(base);
        if (!first.is(BlockTags.LOGS) || !level.getBlockState(base.below()).is(BlockTags.DIRT)) {
            return null;
        }
        if (first.hasProperty(RotatedPillarBlock.AXIS) && first.getValue(RotatedPillarBlock.AXIS) != Direction.Axis.Y) {
            return null;
        }
        int height = 0;
        while (height < 9 && level.getBlockState(base.above(height)).is(first.getBlock())) {
            height++;
        }
        if (height < 4 || height > 8) {
            return null;
        }
        // Pas un tronc double (chêne noir, jungle) ni une construction : rien à côté du tronc en bas.
        for (int y = 0; y < 3; y++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (level.getBlockState(base.above(y).relative(d)).is(BlockTags.LOGS)) {
                    return null;
                }
            }
        }
        TreeShape shape = new TreeShape();
        shape.trunk = height;
        for (int y = 0; y < height; y++) {
            shape.blocks.put(new BlockPos(0, y, 0), level.getBlockState(base.above(y)));
        }
        // Les feuilles naturelles reliées au tronc (pas plus de 3 blocs autour de l'axe).
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        for (int y = Math.max(1, height - 4); y < height; y++) {
            queue.add(base.above(y));
        }
        int leaves = 0;
        while (!queue.isEmpty() && leaves < 110) {
            BlockPos from = queue.poll();
            for (Direction d : Direction.values()) {
                BlockPos p = from.relative(d);
                int dx = p.getX() - base.getX();
                int dy = p.getY() - base.getY();
                int dz = p.getZ() - base.getZ();
                if (Math.abs(dx) > 3 || Math.abs(dz) > 3 || dy < 1 || dy > height + 2 || !seen.add(p)) {
                    continue;
                }
                BlockState s = level.getBlockState(p);
                if (s.getBlock() instanceof LeavesBlock && !s.getValue(LeavesBlock.PERSISTENT)) {
                    shape.blocks.put(new BlockPos(dx, dy, dz), s);
                    queue.add(p);
                    leaves++;
                }
            }
        }
        if (leaves < 8) {
            return null;
        }
        shape.clearAroundHead();
        return shape;
    }

    /** Retire les feuilles collées à la 2e bûche (celle qui se retourne), pour qu'on voie son visage. */
    private void clearAroundHead() {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 || dz != 0) {
                    this.blocks.remove(new BlockPos(dx, 1, dz));
                }
            }
        }
    }

    /** Un chêne comme les autres (pour quand il n'y a aucun arbre à prendre). */
    public static TreeShape synthetic(BlockState log, BlockState leaves) {
        TreeShape shape = new TreeShape();
        int h = 5;
        shape.trunk = h;
        for (int y = 0; y < h; y++) {
            shape.blocks.put(new BlockPos(0, y, 0), log);
        }
        BlockState leaf = leaves.hasProperty(LeavesBlock.PERSISTENT) ? leaves.setValue(LeavesBlock.PERSISTENT, false) : leaves;
        for (int y = h - 2; y <= h + 1; y++) {
            int r = y >= h ? 1 : 2;
            for (int x = -r; x <= r; x++) {
                for (int z = -r; z <= r; z++) {
                    boolean corner = Math.abs(x) == r && Math.abs(z) == r;
                    if ((x == 0 && z == 0 && y < h) || (corner && (y == h + 1 || (x * 7 + z * 3 + y) % 3 == 0))) {
                        continue;
                    }
                    shape.blocks.put(new BlockPos(x, y, z), leaf);
                }
            }
        }
        shape.clearAroundHead();
        return shape;
    }

    /** Positions absolues (pour retirer le vrai arbre du monde, ou le remettre). */
    public List<BlockPos> absolute(BlockPos base) {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos p : this.blocks.keySet()) {
            out.add(base.offset(p));
        }
        return out;
    }
}
