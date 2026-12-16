package fr.copieconforme.client;

import fr.copieconforme.CCConfig;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.CreuxEntity;
import fr.copieconforme.net.ScarePayload;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.inventory.Slot;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

/**
 * L'inventaire vivant. Armé par le serveur, il attend que vous ouvriez votre inventaire : votre personnage se
 * retourne… et c'est lui qui vous regarde. Des yeux s'ouvrent dans toutes les cases, puis la fenêtre s'ouvre
 * comme une gueule.
 */
public final class InventoryCurse {
    private static final ResourceLocation EYE = CopieConforme.id("textures/gui/slot_eye.png");
    private static final ResourceLocation STATIC = CopieConforme.id("textures/gui/static.png");
    private static final ResourceLocation BG = ResourceLocation.withDefaultNamespace("textures/gui/container/inventory.png");
    private static final RandomSource RANDOM = RandomSource.create();
    private static final int TURN_END = 24;
    private static final int SWAP_AT = 29;
    private static final int EYES_AT = 36;
    private static final int MOUTH_AT = 64;
    private static final int END = 80;

    private static int armed;
    private static int seq = -1;
    private static int[] order = new int[0];
    private static CreuxEntity dummy;

    private InventoryCurse() {
    }

    public static void arm(int ticks) {
        armed = Math.max(armed, ticks);
    }

    public static boolean running() {
        return seq >= 0;
    }

    public static void onOpening(ScreenEvent.Opening event) {
        if (armed > 0 && seq < 0 && event.getNewScreen() instanceof InventoryScreen && CCConfig.CLIENT.screenEffects.get()) {
            armed = 0;
            seq = 0;
            order = new int[0];
            dummy = null;
        }
    }

    public static void onClientTick(Minecraft mc) {
        if (armed > 0) {
            armed--;
        }
        if (seq < 0) {
            return;
        }
        if (!(mc.screen instanceof InventoryScreen) || mc.player == null) {
            if (seq >= EYES_AT) {
                scream();
            }
            seq = -1;
            return;
        }
        seq++;
        if (seq == TURN_END) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.GLITCH.get(), 0.8F, 0.7F));
        } else if (seq == EYES_AT) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.FLESH.get(), 1.0F, 1.0F));
        } else if (seq == EYES_AT + 12) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.FLESH.get(), 1.0F, 0.8F));
        } else if (seq == MOUTH_AT) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.REVEAL.get(), 1.0F, 0.7F));
        }
        if (seq >= END) {
            seq = -1;
            mc.player.closeContainer();
            scream();
        }
    }

    private static void scream() {
        ClientScares.onScare(new ScarePayload("jumpscare", 22, 1.0F, "creux"));
    }

    public static void onKey(ScreenEvent.KeyPressed.Pre event) {
        if (running() && event.getScreen() instanceof InventoryScreen) {
            event.setCanceled(true);
        }
    }

    public static void onMouse(ScreenEvent.MouseButtonPressed.Pre event) {
        if (running() && event.getScreen() instanceof InventoryScreen) {
            event.setCanceled(true);
        }
    }

    public static void onRender(ScreenEvent.Render.Post event) {
        if (seq < 0 || !(event.getScreen() instanceof InventoryScreen screen)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        GuiGraphics g = event.getGuiGraphics();
        float t = seq + event.getPartialTick();
        int x = screen.getGuiLeft();
        int y = screen.getGuiTop();
        List<Slot> slots = screen.getMenu().slots;
        if (order.length != slots.size()) {
            order = shuffled(slots.size());
        }
        g.pose().pushPose();
        g.pose().translate(0.0F, 0.0F, 400.0F);
        if (t < MOUTH_AT) {
            renderModel(mc, g, x, y, t);
            if (t >= EYES_AT) {
                renderEyes(g, slots, x, y, 0, t);
            }
        } else {
            renderMouth(g, slots, x, y, t);
        }
        g.pose().popPose();
    }

    /** Le petit personnage se retourne lentement… puis ce n'est plus vous. */
    private static void renderModel(Minecraft mc, GuiGraphics g, int x, int y, float t) {
        int x1 = x + 26;
        int y1 = y + 8;
        int x2 = x + 75;
        int y2 = y + 78;
        g.blit(BG, x1, y1, 26, 8, 49, 70);
        if (t < TURN_END) {
            float p = smooth(t / TURN_END);
            float body = 180.0F + 180.0F * p;
            float head = body + 50.0F * Mth.sin(p * Mth.PI);
            drawEntity(g, x1, y1, x2, y2, 30, mc.player, body, head, 0.0F, mc.player.getBbHeight() / 2.0F + 0.0625F);
        } else if (t < SWAP_AT) {
            g.blit(STATIC, x1, y1, 49, 70, RANDOM.nextInt(180), RANDOM.nextInt(160), 49, 70, 256, 256);
        } else {
            CreuxEntity creux = dummy(mc);
            if (creux != null) {
                creux.tickCount = mc.player.tickCount;
                float tilt = Mth.sin((t - SWAP_AT) * 0.12F) * 25.0F;
                drawEntity(g, x1, y1, x2, y2, 28, creux, 180.0F, 180.0F + tilt * 0.3F, -tilt * 0.4F, creux.getBbHeight() / 2.0F + 0.0625F);
            }
        }
    }

    private static CreuxEntity dummy(Minecraft mc) {
        if (dummy == null && mc.level != null && mc.player != null) {
            dummy = ModEntities.CREUX.get().create(mc.level);
            if (dummy != null) {
                dummy.setAnim(CreuxEntity.STARE);
            }
        }
        return dummy;
    }

    public static void drawEntity(GuiGraphics g, int x1, int y1, int x2, int y2, int size, LivingEntity e,
                                   float bodyYaw, float headYaw, float pitch, float centerY) {
        float cx = (x1 + x2) / 2.0F;
        float cy = (y1 + y2) / 2.0F;
        g.enableScissor(x1, y1, x2, y2);
        Quaternionf pose = new Quaternionf().rotateZ((float) Math.PI);
        Quaternionf camera = new Quaternionf();
        float oBody = e.yBodyRot;
        float oBodyO = e.yBodyRotO;
        float oYaw = e.getYRot();
        float oPitch = e.getXRot();
        float oHeadO = e.yHeadRotO;
        float oHead = e.yHeadRot;
        e.yBodyRot = bodyYaw;
        e.yBodyRotO = bodyYaw;
        e.setYRot(bodyYaw);
        e.setXRot(pitch);
        e.yHeadRot = headYaw;
        e.yHeadRotO = headYaw;
        float scale = e.getScale();
        InventoryScreen.renderEntityInInventory(g, cx, cy, size / scale, new Vector3f(0.0F, centerY * scale, 0.0F), pose, camera, e);
        e.yBodyRot = oBody;
        e.yBodyRotO = oBodyO;
        e.setYRot(oYaw);
        e.setXRot(oPitch);
        e.yHeadRotO = oHeadO;
        e.yHeadRot = oHead;
        g.disableScissor();
    }

    /** Un œil injecté de sang s'ouvre dans chaque case, l'une après l'autre. */
    private static void renderEyes(GuiGraphics g, List<Slot> slots, int x, int y, int split, float t) {
        float shown = (t - EYES_AT) * 2.2F;
        for (int i = 0; i < slots.size() && i < order.length; i++) {
            int rank = order[i];
            if (rank > shown) {
                continue;
            }
            Slot slot = slots.get(i);
            int sy = y + slot.y + (split == 0 ? 0 : (slot.y < 83 ? -split : split));
            float open = Math.min(1.0F, (shown - rank) / 3.0F);
            int lid = (int) ((1.0F - open) * 8);
            boolean blink = (int) (t + i * 7) % 47 == 0;
            g.blit(EYE, x + slot.x, sy, 0, 0, 16, 16, 16, 16);
            if (lid > 0 || blink) {
                int h = blink ? 8 : lid;
                g.fill(x + slot.x, sy, x + slot.x + 16, sy + h, 0xFF5A2E22);
                g.fill(x + slot.x, sy + 16 - h, x + slot.x + 16, sy + 16, 0xFF5A2E22);
            }
        }
    }

    /** La fenêtre s'ouvre comme une bouche : les deux moitiés s'écartent sur des dents et du noir. */
    private static void renderMouth(GuiGraphics g, List<Slot> slots, int x, int y, float t) {
        float p = smooth(Math.min(1.0F, (t - MOUTH_AT) / (END - MOUTH_AT - 4)));
        int split = (int) (p * 48);
        int jx = RANDOM.nextInt(5) - 2;
        int jy = RANDOM.nextInt(5) - 2;
        x += jx;
        y += jy;
        g.fill(x - 4, y - 4, x + 180, y + 170, 0xFF000000);
        g.fillGradient(x + 6, y + 83 - split, x + 170, y + 83 + split, 0xFF2A0303, 0xFF000000);
        g.blit(BG, x, y - split, 0, 0, 176, 83);
        g.blit(BG, x, y + 83 + split, 0, 83, 176, 83);
        teeth(g, x, y + 83 - split, true);
        teeth(g, x, y + 83 + split, false);
        renderEyes(g, slots, x, y, Math.max(1, split), t);
    }

    private static void teeth(GuiGraphics g, int x, int edge, boolean down) {
        for (int i = 0; i < 11; i++) {
            int tx = x + 4 + i * 16;
            int len = 9 + (i * 37 % 5) * 2;
            for (int r = 0; r < len; r++) {
                int half = Math.max(0, 7 - r * 7 / len);
                int ry = down ? edge + r : edge - r - 1;
                g.fill(tx + 7 - half, ry, tx + 8 + half, ry + 1, r > len - 3 ? 0xFFB8AC8A : 0xFFDCD2B4);
            }
        }
    }

    private static float smooth(float v) {
        float c = Mth.clamp(v, 0.0F, 1.0F);
        return c * c * (3.0F - 2.0F * c);
    }

    private static int[] shuffled(int n) {
        int[] ranks = new int[n];
        for (int i = 0; i < n; i++) {
            ranks[i] = i;
        }
        for (int i = n - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            int tmp = ranks[i];
            ranks[i] = ranks[j];
            ranks[j] = tmp;
        }
        return ranks;
    }
}
