package fr.copieconforme.client;

import com.mojang.blaze3d.systems.RenderSystem;
import fr.copieconforme.CCConfig;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.client.screen.CreditsScreen;
import fr.copieconforme.client.screen.FakeDeathScreen;
import fr.copieconforme.client.screen.FakeDisconnectScreen;
import fr.copieconforme.story.TwistNames;
import java.util.UUID;
import fr.copieconforme.entity.DisparuEntity;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.entity.ScareMob;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.net.ScarePayload;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;

/** Effets d'écran : jumpscare, tremblements, flash, glitch, battements de cœur, vignette de peur, 4e mur. */
public final class ClientScares {
    private static final ResourceLocation JUMPSCARE = CopieConforme.id("textures/gui/jumpscare.png");
    private static final ResourceLocation VIGNETTE = CopieConforme.id("textures/gui/dread_vignette.png");
    private static final ResourceLocation STATIC = CopieConforme.id("textures/gui/static.png");
    private static final RandomSource RANDOM = RandomSource.create();

    private static int jumpscare;
    private static int jumpscareMax = 1;
    private static int shake;
    private static int shakeMax = 1;
    private static float shakeStrength;
    private static int flash;
    private static int flashMax = 1;
    private static float flashStrength;
    private static int glitch;
    private static int title;
    private static int heartbeat;
    private static int nextBeat;
    private static float dread;
    private static ResourceLocation jumpscareTexture = JUMPSCARE;
    /** Screamer en 3D : le modèle du monstre qui se jette sur l'écran (quand il n'a pas encore d'image). */
    private static ScareMob jumpscareModel;
    private static float jumpscareHead = 2.0F;
    /** Phase de la hantise, envoyée par le serveur (-1 = rien encore). */
    private static int phase = -1;
    private static int dying;
    private static String dyingName = "";
    private static boolean fakeDead;
    /** Dernier titre de fenêtre affiché (pour les tests automatiques). */
    public static String lastTitle = "";

    private ClientScares() {
    }

    public static void onScare(ScarePayload payload) {
        Minecraft mc = Minecraft.getInstance();
        boolean effects = CCConfig.CLIENT.screenEffects.get();
        boolean fourthWall = CCConfig.CLIENT.allowFourthWall.get();
        switch (payload.effect()) {
            case "jumpscare" -> {
                if (effects) {
                    jumpscareTexture = variant(payload.text());
                    jumpscareModel = jumpscareTexture == null ? screamModel(mc, payload.text()) : null;
                    if (jumpscareTexture == null && jumpscareModel == null) {
                        jumpscareTexture = JUMPSCARE;
                    }
                    jumpscare = jumpscareMax = Math.max(1, payload.duration());
                    shake(26, 1.8F);
                    flash = flashMax = 2;
                    flashStrength = 1.0F;
                }
                mc.getSoundManager().play(SimpleSoundInstance.forUI(screamSound(payload.text()), 1.0F, 1.0F));
            }
            case "shake" -> {
                if (effects) {
                    shake(payload.duration(), payload.strength());
                }
            }
            case "flash" -> {
                if (effects) {
                    flash = flashMax = Math.max(1, payload.duration());
                    flashStrength = payload.strength();
                }
            }
            case "glitch" -> {
                if (effects) {
                    glitch = payload.duration();
                }
                mc.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.GLITCH.get(), 1.0F, 0.8F));
            }
            case "heartbeat" -> heartbeat = Math.max(heartbeat, payload.duration());
            case "title" -> {
                if (fourthWall) {
                    lastTitle = Component.translatable(payload.text()).getString();
                    mc.getWindow().setTitle(lastTitle);
                    title = payload.duration();
                }
            }
            case "disconnect" -> {
                if (fourthWall && mc.screen == null) {
                    mc.setScreen(new FakeDisconnectScreen(payload.text()));
                }
            }
            case "toast" -> {
                if (fourthWall) {
                    SystemToast.add(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                            Component.translatable(payload.text() + ".title"), Component.translatable(payload.text() + ".desc"));
                }
            }
            case "credits" -> mc.setScreen(new CreditsScreen(payload.text()));
            case "twist" -> onTwist(mc, payload.text());
            case "phase" -> phase = payload.duration();
            case "sanity" -> SanityHud.set(payload.duration() / 10.0F);
            case "lookat" -> CameraPuppet.start(payload.text(), payload.duration(), payload.strength());
            case "mirror" -> ScreenFx.mirror(payload.duration());
            case "traitor" -> TraitorVision.start(payload.duration());
            case "inventory" -> InventoryCurse.arm(payload.duration());
            case "screenshot" -> HauntedScreenshot.arm(payload.duration());
            case "fakedeath" -> {
                if (fourthWall && mc.player != null) {
                    dying = 12;
                    dyingName = payload.text();
                    fakeDead = true;
                    flash = flashMax = 6;
                    flashStrength = 0.0F;
                    mc.player.hurtTime = mc.player.hurtDuration = 10;
                    mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.PLAYER_DEATH, 1.0F, 1.0F));
                }
            }
            default -> CopieConforme.LOGGER.debug("Effet inconnu : {}", payload.effect());
        }
    }

    private static Minecraft mc() {
        return Minecraft.getInstance();
    }

    public static int phase() {
        return phase;
    }

    /** Le faux écran de mort est-il affiché (ou en train d'arriver) ? On cache alors l'interface. */
    public static boolean hideHud() {
        return fakeDead;
    }

    public static void endFakeDeath() {
        fakeDead = false;
        dying = 0;
    }

    /** L'image du screamer de ce monstre, ou null s'il n'en a pas encore (on montrera son modèle). */
    private static ResourceLocation variant(String text) {
        if (text == null || text.isEmpty()) {
            return JUMPSCARE;
        }
        ResourceLocation loc = CopieConforme.id("textures/gui/jumpscare_" + text + ".png");
        return Minecraft.getInstance().getResourceManager().getResource(loc).isPresent() ? loc : null;
    }

    /** Le cri propre à chaque monstre. */
    private static net.minecraft.sounds.SoundEvent screamSound(String variant) {
        return switch (variant == null ? "" : variant) {
            case "tree" -> ModSounds.TREE_SCREAM.get();
            case "noyee" -> ModSounds.NOYEE_SCREAM.get();
            case "gele" -> ModSounds.GELE_SCREAM.get();
            case "marionnettiste" -> ModSounds.PUPPET_LAUGH.get();
            case "disparu" -> ModSounds.DISPARU_SCREAM.get();
            case "affame" -> ModSounds.AFFAME_ROAR.get();
            case "creux" -> ModSounds.CREUX_CHATTER.get();
            default -> ModSounds.SCREAM.get();
        };
    }

    /** Une copie du monstre pour le screamer en 3D, dans sa pose la plus effrayante. */
    private static ScareMob screamModel(Minecraft mc, String variant) {
        if (mc.level == null || variant == null) {
            return null;
        }
        ScareMob mob = switch (variant) {
            case "noyee" -> ModEntities.NOYEE.get().create(mc.level);
            case "gele" -> ModEntities.GELE.get().create(mc.level);
            case "marionnettiste" -> ModEntities.PUPPETEER.get().create(mc.level);
            case "disparu" -> ModEntities.DISPARU.get().create(mc.level);
            case "affame" -> ModEntities.AFFAME.get().create(mc.level);
            case "creux" -> ModEntities.CREUX.get().create(mc.level);
            default -> null;
        };
        if (mob == null) {
            return null;
        }
        switch (variant) {
            case "noyee" -> { mob.setAnim(4); jumpscareHead = 0.6F; }
            case "gele" -> { mob.setAnim(2); jumpscareHead = 0.3F; }
            case "marionnettiste" -> { mob.setAnim(3); jumpscareHead = 2.3F; }
            case "disparu" -> { mob.setAnim(4); jumpscareHead = 2.0F; ((DisparuEntity) mob).forceReveal(); }
            case "affame" -> { mob.setAnim(2); jumpscareHead = 2.1F; }
            default -> { mob.setAnim(3); jumpscareHead = 1.6F; }
        }
        return mob;
    }

    /** Le serveur dit qui porte le détail qui cloche ; on rafraîchit son nom au-dessus de sa tête. */
    private static void onTwist(Minecraft mc, String text) {
        UUID previous = TwistNames.player();
        int bar = text.indexOf('|');
        UUID uuid = null;
        String name = "";
        if (bar > 0) {
            try {
                uuid = UUID.fromString(text.substring(0, bar));
                name = text.substring(bar + 1);
            } catch (IllegalArgumentException e) {
                uuid = null;
            }
        }
        TwistNames.set(uuid, name);
        if (mc.level != null) {
            for (UUID id : new UUID[]{previous, uuid}) {
                if (id != null && mc.level.getPlayerByUUID(id) instanceof net.minecraft.world.entity.player.Player p) {
                    p.refreshDisplayName();
                }
            }
        }
    }

    private static void shake(int duration, float strength) {
        shake = shakeMax = Math.max(1, duration);
        shakeStrength = strength;
    }

    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        CopieSkyEffects.onClientTick(mc);
        CameraPuppet.onClientTick();
        ScreenFx.onClientTick(mc);
        Footage.onClientTick(mc);
        InventoryCurse.onClientTick(mc);
        HauntedScreenshot.onClientTick();
        TraitorVision.onClientTick(mc);
        SanityHud.onClientTick(mc);
        if (mc.level == null) {
            phase = -1;
            fakeDead = false;
        }
        if (dying > 0 && --dying == 0 && mc.player != null) {
            mc.setScreen(new FakeDeathScreen(dyingName));
        }
        if (fakeDead && dying == 0 && !(mc.screen instanceof FakeDeathScreen)) {
            fakeDead = false;
        }
        if (jumpscare > 0) {
            jumpscare--;
        }
        if (shake > 0) {
            shake--;
        }
        if (flash > 0) {
            flash--;
        }
        if (glitch > 0) {
            glitch--;
        }
        if (title > 0 && --title == 0) {
            mc.updateTitle();
        }
        if (mc.player == null || mc.level == null || mc.isPaused()) {
            return;
        }
        float near = 0.0F;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof ImitatorEntity im && im.getAnim() == ImitatorEntity.ANIM_RUN) {
                double dist = entity.distanceTo(mc.player);
                if (dist < 32) {
                    near = Math.max(near, (float) (1.0 - dist / 32.0));
                }
            }
        }
        near = Math.max(near, SanityHud.dread() * 0.75F);
        dread += (near - dread) * 0.1F;
        if (heartbeat > 0) {
            heartbeat--;
        }
        float beat = Math.max(dread, heartbeat > 0 ? 0.35F : 0.0F);
        if (beat > 0.05F && --nextBeat <= 0) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.HEARTBEAT.get(), 1.0F, 0.25F + beat * 0.75F));
            nextBeat = (int) Mth.lerp(beat, 28, 9);
        }
    }

    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (fakeDead) {
            // La caméra bascule comme quand on meurt pour de vrai.
            float p = Math.min(1.0F, (12 - dying + (float) event.getPartialTick()) / 12.0F);
            event.setRoll(event.getRoll() + 4.0F * p);
        }
        if (CCConfig.CLIENT.screenEffects.get() && SanityHud.value() < 25 && mc().player != null) {
            // Le monde tangue doucement quand on perd la tête.
            float t = mc().player.tickCount + (float) event.getPartialTick();
            float amp = (25 - SanityHud.value()) / 25.0F;
            event.setRoll(event.getRoll() + Mth.sin(t * 0.045F) * 3.5F * amp);
            event.setYaw(event.getYaw() + Mth.sin(t * 0.031F) * 1.2F * amp);
        }
        if (!CCConfig.CLIENT.screenEffects.get() || (shake <= 0 && dread < 0.4F)) {
            return;
        }
        float strength = shake > 0 ? shakeStrength * shake / (float) shakeMax : 0.0F;
        strength += Math.max(0.0F, dread - 0.4F) * 0.6F;
        event.setYaw(event.getYaw() + (RANDOM.nextFloat() - 0.5F) * 2.0F * strength);
        event.setPitch(event.getPitch() + (RANDOM.nextFloat() - 0.5F) * 2.0F * strength);
        event.setRoll(event.getRoll() + (RANDOM.nextFloat() - 0.5F) * 3.0F * strength);
    }

    public static void renderOverlay(GuiGraphics g, DeltaTracker delta) {
        if (!CCConfig.CLIENT.screenEffects.get()) {
            return;
        }
        int w = g.guiWidth();
        int h = g.guiHeight();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        if (dread > 0.02F) {
            blitAlpha(g, VIGNETTE, 0, 0, w, h, 0, 0, 128, 128, 128, 128, 1.0F, 1.0F, 1.0F, Math.min(1.0F, dread * 1.2F));
        }
        if (flash > 0) {
            int alpha = (int) (255 * Mth.clamp(flashStrength * flash / (float) flashMax, 0.0F, 1.0F));
            g.fill(0, 0, w, h, (alpha << 24) | 0xFFFFFF);
        }
        if (glitch > 0) {
            // Grésillement de vieille télé : image assombrie, grain, lignes, bandes déchirées, et le visage
            // qui apparaît une fraction de seconde (subliminal).
            g.fill(0, 0, w, h, 0x38000000);
            if (RANDOM.nextInt(5) == 0) {
                blitAlpha(g, JUMPSCARE, (w - h) / 2, 0, h, h, 0, 0, 1024, 1024, 1024, 1024, 1.0F, 1.0F, 1.0F, 0.22F);
            }
            renderStatic(g, w, h, 0.32F + RANDOM.nextFloat() * 0.2F, true);
        }
        if (jumpscare > 0) {
            renderJumpscare(g, w, h);
        }
        RenderSystem.disableBlend();
    }

    /** Le visage se jette sur l'écran : zoom brutal, tremblement, couleurs qui se décalent, clignotements, grain. */
    private static void renderJumpscare(GuiGraphics g, int w, int h) {
        float p = 1.0F - jumpscare / (float) jumpscareMax;
        g.fill(0, 0, w, h, 0xFF000000);
        if (jumpscareTexture == null && jumpscareModel != null) {
            renderJumpscareModel(g, w, h, p);
            return;
        }
        boolean blackFrame = p > 0.35F && jumpscare % 5 == 2;
        if (!blackFrame) {
            // Le visage fonce sur toi : de 90 % à 125 % de la hauteur d'écran, yeux et gueule toujours dans le cadre.
            float lunge = 1.0F - (float) Math.pow(1.0F - Math.min(1.0F, p * 2.6F), 3);
            int size = (int) (h * (0.9F + 0.35F * lunge));
            float amp = (1.0F - p) * 18.0F + 4.0F;
            int x = (w - size) / 2 + (int) ((RANDOM.nextFloat() - 0.5F) * 2.0F * amp);
            int y = (h - size) / 2 - size / 20 + (int) ((RANDOM.nextFloat() - 0.5F) * 2.0F * amp);
            int split = (int) (3 + 12 * (1.0F - p));
            // Doublures rouge/bleue d'abord (franges sur les bords), visage net par-dessus.
            ResourceLocation face = jumpscareTexture;
            blitAlpha(g, face, x - split, y, size, size, 0, 0, 1024, 1024, 1024, 1024, 1.0F, 0.15F, 0.15F, 0.7F);
            blitAlpha(g, face, x + split, y + split / 3, size, size, 0, 0, 1024, 1024, 1024, 1024, 0.2F, 0.9F, 1.0F, 0.55F);
            blitAlpha(g, face, x, y, size, size, 0, 0, 1024, 1024, 1024, 1024, 1.0F, 1.0F, 1.0F, 1.0F);
        }
        renderStatic(g, w, h, 0.1F, false);
        g.fill(0, 0, w, h, 0x16FF0000);
    }

    /** Le monstre lui-même (son modèle animé) qui fonce sur l'écran, la tête en plein cadre. */
    private static void renderJumpscareModel(GuiGraphics g, int w, int h, float p) {
        Minecraft mc = Minecraft.getInstance();
        ScareMob mob = jumpscareModel;
        if (mc.player != null) {
            mob.tickCount = mc.player.tickCount;
        }
        boolean blackFrame = p > 0.35F && jumpscare % 5 == 2;
        if (!blackFrame) {
            float lunge = 1.0F - (float) Math.pow(1.0F - Math.min(1.0F, p * 2.6F), 3);
            int size = (int) (h * (0.55F + 0.7F * lunge));
            float amp = (1.0F - p) * 14.0F + 3.0F;
            int dx = (int) ((RANDOM.nextFloat() - 0.5F) * 2.0F * amp);
            int dy = (int) ((RANDOM.nextFloat() - 0.5F) * 2.0F * amp);
            float shakeYaw = (RANDOM.nextFloat() - 0.5F) * 10.0F;
            InventoryCurse.drawEntity(g, dx - w, dy - h, w * 2 + dx, h * 2 + dy, size, mob, 180.0F + shakeYaw, 180.0F + shakeYaw,
                    -8.0F, jumpscareHead + 0.15F);
        }
        renderStatic(g, w, h, 0.14F, true);
        g.fill(0, 0, w, h, 0x22FF0000);
    }

    /** Grain analogique animé + lignes de balayage ; avec tears, des bandes d'image décalées comme une VHS abîmée. */
    private static void renderStatic(GuiGraphics g, int w, int h, float alpha, boolean tears) {
        blitAlpha(g, STATIC, 0, 0, w, h, RANDOM.nextInt(64), RANDOM.nextInt(148), 192, 108, 256, 256, 1.0F, 1.0F, 1.0F, alpha);
        for (int y = RANDOM.nextInt(3); y < h; y += 3) {
            g.fill(0, y, w, y + 1, 0x22000000);
        }
        if (tears) {
            for (int i = 0; i < 3; i++) {
                int y = RANDOM.nextInt(Math.max(1, h));
                int band = 3 + RANDOM.nextInt(12);
                int shift = RANDOM.nextInt(41) - 20;
                blitAlpha(g, STATIC, shift, y, w, band, RANDOM.nextInt(60), RANDOM.nextInt(240), 192, Math.max(1, band / 4), 256, 256,
                        1.0F, 1.0F, 1.0F, 0.55F);
                g.fill(0, y + band, w, y + band + 1, 0x50000000);
            }
        }
    }

    /**
     * Image semi-transparente. Les rectangles (fill) en attente sont dessinés juste avant chaque image et
     * coupent la transparence au passage : on la remet donc à chaque fois, sinon l'image sort opaque.
     */
    private static void blitAlpha(GuiGraphics g, ResourceLocation texture, int x, int y, int width, int height,
                                  int u, int v, int uWidth, int vHeight, int texWidth, int texHeight,
                                  float red, float green, float blue, float alpha) {
        g.setColor(red, green, blue, alpha);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.blit(texture, x, y, width, height, u, v, uWidth, vHeight, texWidth, texHeight);
        g.setColor(1.0F, 1.0F, 1.0F, 1.0F);
    }
}
