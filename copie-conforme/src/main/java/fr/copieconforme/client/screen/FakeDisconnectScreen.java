package fr.copieconforme.client.screen;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Fausse « Connexion perdue ». Le jeu continue derrière, et l'écran se referme tout seul. */
public class FakeDisconnectScreen extends Screen {
    private final Component reason;
    private Component current;
    private int ticks;
    private int closeAt = 160;

    public FakeDisconnectScreen(String reasonKey) {
        super(Component.translatable("disconnect.lost"));
        this.reason = Component.translatable(reasonKey.isEmpty() ? "copieconforme.disconnect.1" : reasonKey);
        this.current = this.reason;
    }

    @Override
    protected void init() {
        this.addRenderableWidget(Button.builder(Component.translatable("gui.toMenu"), button -> {
            this.current = Component.translatable("copieconforme.disconnect.cant_leave");
            this.closeAt = this.ticks + 30;
            button.active = false;
        }).bounds(this.width / 2 - 100, this.height / 2 + 30, 200, 20).build());
    }

    @Override
    public void tick() {
        if (++this.ticks >= this.closeAt) {
            this.onClose();
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 40, 0xAAAAAA);
        g.drawCenteredString(this.font, this.current, this.width / 2, this.height / 2 - 15, 0xFFFFFF);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }
}
