package fr.copieconforme.entity;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.RawAnimation;

/**
 * Le Creux : une silhouette humaine voûtée dont le visage est un trou bordé de dents. Il n'existe que dans
 * certaines têtes : le « traître » voit ses amis comme ça pendant 30 secondes, et il vous regarde depuis votre
 * inventaire. Jamais apparu pour de vrai dans le monde (c'est une copie dessinée par le client).
 */
public class CreuxEntity extends ScareMob {
    public static final int IDLE = 0;
    public static final int WALK = 1;
    public static final int RUN = 2;
    public static final int STARE = 3;

    private static final RawAnimation A_IDLE = RawAnimation.begin().thenLoop("animation.creux.idle");
    private static final RawAnimation A_WALK = RawAnimation.begin().thenLoop("animation.creux.walk");
    private static final RawAnimation A_RUN = RawAnimation.begin().thenLoop("animation.creux.run");
    private static final RawAnimation A_STARE = RawAnimation.begin().thenLoop("animation.creux.stare");

    public CreuxEntity(EntityType<? extends CreuxEntity> type, Level level) {
        super(type, level);
    }

    @Override
    protected void tickScene(ServerPlayer target) {
        this.lookAt(target);
    }

    @Override
    protected RawAnimation animation(int anim, AnimationState<ScareMob> state) {
        return switch (anim) {
            case RUN -> A_RUN;
            case STARE -> A_STARE;
            case WALK -> A_WALK;
            default -> state.isMoving() ? A_WALK : A_IDLE;
        };
    }
}
