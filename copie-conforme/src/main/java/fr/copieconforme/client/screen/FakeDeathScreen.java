package fr.copieconforme.client.screen;

import fr.copieconforme.client.ClientScares;
import fr.copieconforme.client.ScreenFx;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;

/**
 * Un faux écran de mort, au pixel près : « Vous êtes mort ! … X a été copié ». Réapparaître vous rend
 * le contrôle… dans un monde à l'envers pendant une minute. Le bouton « Écran titre » refuse.
 */
public class FakeDeathScreen extends Screen {
    private final Component cause;
    private Component score = Component.empty();
    private Button respawn;
    private Button titleButton;
    private int ticks;

    public FakeDeathScreen(String name) {
        super(Component.translatable("deathScreen.title"));
        this.cause = Component.translatable("copieconforme.fakedeath.message", name);
    }

    @Override
    protected void init() {
        this.respawn = this.addRenderableWidget(Button.builder(Component.translatable("deathScreen.respawn"), b -> this.respawn())
                .bounds(this.width / 2 - 100, this.height / 4 + 72, 200, 20).build());
        this.titleButton = this.addRenderableWidget(Button.builder(Component.translatable("deathScreen.titleScreen"), b -> this.refuse())
                .bounds(this.width / 2 - 100, this.height / 4 + 96, 200, 20).build());
        boolean ready = this.ticks >= 20;
        this.respawn.active = ready;
        this.titleButton.active = ready;
        int points = this.minecraft != null && this.minecraft.player != null ? this.minecraft.player.getScore() : 0;
        this.score = Component.translatable("deathScreen.score.value", Component.literal(Integer.toString(points)).withStyle(ChatFormatting.YELLOW));
    }

    private void respawn() {
        this.respawn.active = false;
        ClientScares.endFakeDeath();
        ScreenFx.mirror(1200);
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.GLITCH.get(), 0.6F, 0.5F));
            this.minecraft.setScreen(null);
        }
    }

    private void refuse() {
        this.titleButton.setMessage(Component.translatable("copieconforme.fakedeath.no"));
        this.titleButton.active = false;
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.STING.get(), 0.5F, 0.6F));
        }
    }

    @Override
    public void tick() {
        super.tick();
        this.ticks++;
        if (this.ticks == 20) {
            this.respawn.active = true;
            this.titleButton.active = true;
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.pose().pushPose();
        g.pose().scale(2.0F, 2.0F, 2.0F);
        g.drawCenteredString(this.font, this.title, this.width / 2 / 2, 30, 0xFFFFFF);
        g.pose().popPose();
        g.drawCenteredString(this.font, this.cause, this.width / 2, 85, 0xFFFFFF);
        g.drawCenteredString(this.font, this.score, this.width / 2, 100, 0xFFFFFF);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fillGradient(0, 0, this.width, this.height, 1615855616, -1602211792);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
