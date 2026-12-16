package fr.copieconforme.item;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Lanterne de vérité : clic droit maintenu pour l'allumer. Sa lumière révèle la vraie forme
 * de l'Imitateur et le fait fuir. L'huile s'use (barre violette) ; accroupi + clic droit
 * pour la recharger avec une bougie de l'inventaire.
 */
public class TruthLanternItem extends Item {
    public static final int FUEL = 900;

    public TruthLanternItem(Properties properties) {
        super(properties.stacksTo(1).durability(FUEL));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.isShiftKeyDown()) {
            return this.recharge(level, player, stack);
        }
        if (stack.getDamageValue() >= stack.getMaxDamage() - 1) {
            if (!level.isClientSide) {
                level.playSound(null, player.blockPosition(), SoundEvents.DISPENSER_FAIL, SoundSource.PLAYERS, 0.6F, 1.4F);
                player.displayClientMessage(Component.translatable("item.copieconforme.truth_lantern.empty"), true);
            }
            return InteractionResultHolder.fail(stack);
        }
        player.startUsingItem(hand);
        if (!level.isClientSide) {
            level.playSound(null, player.blockPosition(), SoundEvents.FLINTANDSTEEL_USE, SoundSource.PLAYERS, 0.8F, 0.7F);
        }
        return InteractionResultHolder.consume(stack);
    }

    private InteractionResultHolder<ItemStack> recharge(Level level, Player player, ItemStack stack) {
        if (stack.getDamageValue() == 0) {
            return InteractionResultHolder.pass(stack);
        }
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack candle = inventory.getItem(i);
            if (candle.is(ItemTags.CANDLES)) {
                if (!level.isClientSide) {
                    if (!player.getAbilities().instabuild) {
                        candle.shrink(1);
                    }
                    stack.setDamageValue(Math.max(0, stack.getDamageValue() - FUEL / 3));
                    level.playSound(null, player.blockPosition(), ModSounds.LANTERN_RECHARGE.get(), SoundSource.PLAYERS, 1.0F, 1.0F);
                }
                return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
            }
        }
        if (!level.isClientSide) {
            player.displayClientMessage(Component.translatable("item.copieconforme.truth_lantern.need_candle"), true);
        }
        return InteractionResultHolder.fail(stack);
    }

    @Override
    public int getUseDuration(ItemStack stack, LivingEntity entity) {
        return 72000;
    }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) {
        return UseAnim.NONE;
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseDuration) {
        if (level.isClientSide || !(entity instanceof ServerPlayer player)) {
            return;
        }
        if (!player.getAbilities().instabuild) {
            stack.setDamageValue(stack.getDamageValue() + 1);
        }
        if (stack.getDamageValue() >= stack.getMaxDamage() - 1) {
            player.stopUsingItem();
            level.playSound(null, player.blockPosition(), SoundEvents.FIRE_EXTINGUISH, SoundSource.PLAYERS, 0.5F, 1.6F);
            return;
        }
        int used = this.getUseDuration(stack, entity) - remainingUseDuration;
        if (used % 40 == 0) {
            level.playSound(null, player.blockPosition(), ModSounds.LANTERN_HUM.get(), SoundSource.PLAYERS, 0.5F, 1.0F);
        }
        if (used % 2 == 0) {
            Scenes.lanternSweep(player);
        }
    }

    @Override
    public int getBarColor(ItemStack stack) {
        return 0xB98CFF;
    }

    /** L'huile change à chaque tick : sans ça, le jeu rejouerait l'animation « sortir l'objet » en boucle. */
    @Override
    public boolean shouldCauseReequipAnimation(ItemStack oldStack, ItemStack newStack, boolean slotChanged) {
        return slotChanged || !ItemStack.isSameItem(oldStack, newStack);
    }

    @Override
    public boolean isEnchantable(ItemStack stack) {
        return false;
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.copieconforme.truth_lantern.tip1").withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("item.copieconforme.truth_lantern.tip2").withStyle(ChatFormatting.DARK_GRAY));
    }
}
