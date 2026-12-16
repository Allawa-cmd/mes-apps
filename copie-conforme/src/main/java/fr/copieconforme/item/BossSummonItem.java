package fr.copieconforme.item;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.boss.BossArena;
import fr.copieconforme.boss.HorrorBoss;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;

/**
 * Un objet d'invocation : clic droit dans l'Overworld, la nuit ou sous terre, et le boss vous emmène dans son arène
 * avec les joueurs à moins de 32 blocs. Consommé à l'usage.
 */
public class BossSummonItem extends Item {
    private static final String[] RECIPES = {"mother_eye", "rotten_acorn", "puppet_cross", "calm_tea", "truth_lantern"};
    private final String boss;

    public BossSummonItem(String boss, Properties properties) {
        super(properties.stacksTo(1));
        this.boss = boss;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(player instanceof ServerPlayer sp)) {
            return InteractionResultHolder.success(stack);
        }
        String refuse = null;
        if (level.dimension() != Level.OVERWORLD) {
            refuse = "overworld";
        } else if (level.isDay() && level.canSeeSky(player.blockPosition())) {
            refuse = "night";
        } else if (!sp.serverLevel().getEntitiesOfClass(HorrorBoss.class, player.getBoundingBox().inflate(300, 400, 300)).isEmpty()) {
            refuse = "busy";
        }
        if (refuse == null && BossArena.summon(sp, this.boss) == null) {
            refuse = "sky";
        }
        if (refuse != null) {
            player.displayClientMessage(Component.translatable("item.copieconforme.boss_summon." + refuse).withStyle(ChatFormatting.DARK_RED), true);
            return InteractionResultHolder.fail(stack);
        }
        level.playSound(null, player.blockPosition(), ModSounds.STORY_RUMBLE.get(), SoundSource.HOSTILE, 1.2F, 0.6F);
        stack.consume(1, player);
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        String key = this.getDescriptionId();
        tooltip.add(Component.translatable(key + ".desc").withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable(key + ".hint").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.ITALIC));
        tooltip.add(Component.translatable("item.copieconforme.boss_summon.use").withStyle(ChatFormatting.DARK_GRAY));
    }

    /** Les recettes du mod sont connues dès l'arrivée (livre de recettes). */
    public static void teachRecipes(ServerPlayer player) {
        List<RecipeHolder<?>> list = new ArrayList<>();
        for (String r : RECIPES) {
            player.server.getRecipeManager().byKey(ResourceLocation.fromNamespaceAndPath(CopieConforme.MODID, r)).ifPresent(list::add);
        }
        player.awardRecipes(list);
    }
}
