package fr.copieconforme.client.screen;

import fr.copieconforme.registry.ModSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

/**
 * Le générique de fin : du texte qui monte lentement sur fond noir, une boîte à musique désaccordée…
 * et une dernière ligne qui reste un peu trop longtemps.
 */
public class CreditsScreen extends Screen {
    private static final int LINES = 22;
    private static final float SPEED = 0.55F;
    private final List<Component> lines = new ArrayList<>();
    private int ticks;
    private int musicTicks;
    private SoundInstance music;

    public CreditsScreen(String names) {
        super(Component.translatable("copieconforme.credits.title"));
        for (int i = 1; i <= LINES; i++) {
            String key = "copieconforme.credits." + i;
            Component line = i == 9 ? Component.translatable(key, names) : Component.translatable(key);
            if (i == 1) {
                line = line.copy().withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD);
            }
            this.lines.add(line);
        }
    }

    @Override
    protected void init() {
        if (this.music == null) {
            this.playMusic();
        }
    }

    private void playMusic() {
        this.music = SimpleSoundInstance.forUI(ModSounds.CREDITS_MUSIC.get(), 1.0F, 0.9F);
        this.minecraft.getSoundManager().play(this.music);
        this.musicTicks = 0;
    }

    @Override
    public void tick() {
        this.ticks++;
        if (++this.musicTicks > 440 && this.ticks < this.endTick()) {
            this.playMusic();
        }
        if (this.ticks > this.endTick() + 120) {
            this.onClose();
        }
    }

    /** Le moment où la dernière ligne (« Tous ? ») arrive au milieu de l'écran. */
    private int endTick() {
        return (int) ((this.height / 2 + (this.lines.size() - 1) * 14) / SPEED);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, 0xFF000000);
        float t = Math.min(this.ticks + partialTick, this.endTick());
        float scroll = t * SPEED;
        for (int i = 0; i < this.lines.size(); i++) {
            float y = this.height - scroll + i * 14;
            if (i == this.lines.size() - 1) {
                y = Math.max(y, this.height / 2.0F - 4);
            }
            if (y < -10 || y > this.height + 10) {
                continue;
            }
            int alpha = 255;
            if (i == this.lines.size() - 1 && this.ticks > this.endTick()) {
                alpha = (int) (255 * Mth.clamp(1.0F - (this.ticks - this.endTick() - 60) / 60.0F, 0.0F, 1.0F));
            }
            if (alpha <= 4) {
                continue;
            }
            int color = FastColor.ARGB32.color(alpha, i == this.lines.size() - 1 ? 200 : 220, i == this.lines.size() - 1 ? 40 : 220, i == this.lines.size() - 1 ? 40 : 220);
            g.drawCenteredString(this.font, this.lines.get(i), this.width / 2, (int) y, color);
        }
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (this.music != null) {
            this.minecraft.getSoundManager().stop(this.music);
        }
        super.onClose();
    }
}
