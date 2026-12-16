package fr.copieconforme.item;

import fr.copieconforme.story.Story;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/** Une des trois Empreintes laissées par l'Imitateur là où il a copié pour la première fois. */
public class ImprintItem extends Item {
    public enum Kind { CABIN, VILLAGE, MINE }

    private final Kind kind;

    public ImprintItem(Kind kind, Properties properties) {
        super(properties.stacksTo(1));
        this.kind = kind;
    }

    public Kind getKind() {
        return this.kind;
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return true;
    }

    /** Dès qu'un joueur l'a sur lui (ramassée, sortie d'un coffre, donnée), l'histoire avance. */
    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        if (!level.isClientSide && entity instanceof ServerPlayer player) {
            Story.onImprintHeld(player, this.kind);
        }
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.copieconforme.imprint.tip").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.ITALIC));
    }
}
