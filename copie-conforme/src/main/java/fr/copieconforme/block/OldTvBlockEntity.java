package fr.copieconforme.block;

import fr.copieconforme.registry.ModBlockEntities;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * La télé garde l'heure du début de la diffusion. Chaque client y dessine sa propre vidéo : ce que CE joueur
 * voyait il y a dix minutes. Ensuite elle s'éteint, et disparaît dès que plus personne ne la regarde.
 */
public class OldTvBlockEntity extends BlockEntity {
    public static final int STATIC_TICKS = 40;
    public static final int FOOTAGE_TICKS = 375;
    public static final int LIVE_TICKS = 70;
    public static final int END_STATIC_TICKS = 25;
    public static final int TOTAL = STATIC_TICKS + FOOTAGE_TICKS + LIVE_TICKS + END_STATIC_TICKS;
    private long start = -1;

    public OldTvBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.OLD_TV.get(), pos, state);
    }

    public long start() {
        return this.start;
    }

    public void begin(long gameTime) {
        this.start = gameTime;
        this.setChanged();
        if (this.level != null) {
            this.level.sendBlockUpdated(this.worldPosition, this.getBlockState(), this.getBlockState(), 3);
        }
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, OldTvBlockEntity tv) {
        if (tv.start < 0) {
            return;
        }
        long t = level.getGameTime() - tv.start;
        if (t < 0) {
            return;
        }
        boolean noisy = t < STATIC_TICKS || t > STATIC_TICKS + FOOTAGE_TICKS + LIVE_TICKS;
        if (t < TOTAL && t % 80 == 0) {
            level.playSound(null, pos, ModSounds.TV_STATIC.get(), SoundSource.BLOCKS, noisy ? 1.0F : 0.3F, 1.0F);
        }
        if (t == TOTAL && state.getValue(OldTvBlock.ON)) {
            level.setBlock(pos, state.setValue(OldTvBlock.ON, false), 3);
            level.playSound(null, pos, net.minecraft.sounds.SoundEvents.STONE_BUTTON_CLICK_OFF, SoundSource.BLOCKS, 0.8F, 0.6F);
        }
        if (t > TOTAL + 200 && t % 20 == 0 && (!watched(level, pos) || t > TOTAL + 2400)) {
            level.removeBlock(pos, false);
        }
    }

    /** Quelqu'un a-t-il la télé sous les yeux ? */
    private static boolean watched(Level level, BlockPos pos) {
        Vec3 c = Vec3.atCenterOf(pos);
        for (Player p : level.players()) {
            Vec3 to = c.subtract(p.getEyePosition());
            double len = to.length();
            if (len < 48 && (len < 2.0 || p.getViewVector(1.0F).dot(to.scale(1.0 / len)) > 0.55)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putLong("start", this.start);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.start = tag.contains("start") ? tag.getLong("start") : -1;
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        tag.putLong("start", this.start);
        return tag;
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
