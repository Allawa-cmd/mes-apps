package fr.copieconforme.registry;

import fr.copieconforme.CopieConforme;
import net.minecraft.core.registries.Registries;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModSounds {
    public static final DeferredRegister<SoundEvent> SOUNDS = DeferredRegister.create(Registries.SOUND_EVENT, CopieConforme.MODID);

    public static final DeferredHolder<SoundEvent, SoundEvent> DRONE = reg("ambient.drone");
    public static final DeferredHolder<SoundEvent, SoundEvent> HEARTBEAT = reg("scare.heartbeat");
    public static final DeferredHolder<SoundEvent, SoundEvent> KNOCK = reg("scare.knock");
    public static final DeferredHolder<SoundEvent, SoundEvent> STING = reg("scare.sting");
    public static final DeferredHolder<SoundEvent, SoundEvent> SCREAM = reg("scare.scream");
    public static final DeferredHolder<SoundEvent, SoundEvent> GLITCH = reg("scare.glitch");
    public static final DeferredHolder<SoundEvent, SoundEvent> REVEAL = reg("imitator.reveal");
    public static final DeferredHolder<SoundEvent, SoundEvent> BREATH = reg("imitator.breath");
    public static final DeferredHolder<SoundEvent, SoundEvent> CHASE = reg("imitator.chase");
    public static final DeferredHolder<SoundEvent, SoundEvent> RUN = reg("imitator.run");
    public static final DeferredHolder<SoundEvent, SoundEvent> FAR_SCREAM = reg("imitator.far_scream");
    public static final DeferredHolder<SoundEvent, SoundEvent> FLEE = reg("imitator.flee");
    public static final DeferredHolder<SoundEvent, SoundEvent> FAILED_SCREAM = reg("failed_copy.scream");
    public static final DeferredHolder<SoundEvent, SoundEvent> LANTERN_HUM = reg("lantern.hum");
    public static final DeferredHolder<SoundEvent, SoundEvent> LANTERN_RECHARGE = reg("lantern.recharge");
    public static final DeferredHolder<SoundEvent, SoundEvent> WHISPER_FR = reg("whisper.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> WHISPER_EN = reg("whisper.en");
    public static final DeferredHolder<SoundEvent, SoundEvent> CALL_FR = reg("call.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> CALL_EN = reg("call.en");
    public static final DeferredHolder<SoundEvent, SoundEvent> VOICE_ALTAR_FR = reg("voice.altar.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> VOICE_ALTAR_EN = reg("voice.altar.en");
    public static final DeferredHolder<SoundEvent, SoundEvent> STORY_RUMBLE = reg("story.rumble");
    public static final DeferredHolder<SoundEvent, SoundEvent> STORY_BELL = reg("story.bell");
    public static final DeferredHolder<SoundEvent, SoundEvent> STORY_CHORUS = reg("story.chorus");
    public static final DeferredHolder<SoundEvent, SoundEvent> STORY_IMPRINT = reg("story.imprint");
    public static final DeferredHolder<SoundEvent, SoundEvent> PORTAL_OPEN = reg("portal.open");
    public static final DeferredHolder<SoundEvent, SoundEvent> PORTAL_HUM = reg("portal.hum");
    public static final DeferredHolder<SoundEvent, SoundEvent> BOSS_LAUGH = reg("boss.laugh");
    public static final DeferredHolder<SoundEvent, SoundEvent> COLLAPSE = reg("story.collapse");
    public static final DeferredHolder<SoundEvent, SoundEvent> CREDITS_MUSIC = reg("music.credits");
    public static final DeferredHolder<SoundEvent, SoundEvent> VOICE_BOSS_FR = reg("voice.boss.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> VOICE_BOSS_EN = reg("voice.boss.en");
    // Les 12 frayeurs
    public static final DeferredHolder<SoundEvent, SoundEvent> FLESH = reg("scare.flesh");
    public static final DeferredHolder<SoundEvent, SoundEvent> TREE_CREAK = reg("tree.creak");
    public static final DeferredHolder<SoundEvent, SoundEvent> TREE_ROOTS = reg("tree.roots");
    public static final DeferredHolder<SoundEvent, SoundEvent> TREE_SKITTER = reg("tree.skitter");
    public static final DeferredHolder<SoundEvent, SoundEvent> TREE_GIGGLE = reg("tree.giggle");
    public static final DeferredHolder<SoundEvent, SoundEvent> ICE_KNOCK = reg("ice.knock");
    public static final DeferredHolder<SoundEvent, SoundEvent> ICE_CRACK = reg("ice.crack");
    public static final DeferredHolder<SoundEvent, SoundEvent> WELL_CLIMB = reg("well.climb");
    public static final DeferredHolder<SoundEvent, SoundEvent> TV_STATIC = reg("tv.static");
    public static final DeferredHolder<SoundEvent, SoundEvent> TALL_DRONE = reg("tall.drone");
    public static final DeferredHolder<SoundEvent, SoundEvent> NOYEE_GURGLE = reg("noyee.gurgle");
    public static final DeferredHolder<SoundEvent, SoundEvent> NOYEE_CRAWL = reg("noyee.crawl");
    public static final DeferredHolder<SoundEvent, SoundEvent> NOYEE_SCREAM = reg("noyee.scream");
    public static final DeferredHolder<SoundEvent, SoundEvent> GELE_MOAN = reg("gele.moan");
    public static final DeferredHolder<SoundEvent, SoundEvent> GELE_SCREAM = reg("gele.scream");
    public static final DeferredHolder<SoundEvent, SoundEvent> PUPPET_CREAK = reg("puppet.creak");
    public static final DeferredHolder<SoundEvent, SoundEvent> PUPPET_LAUGH = reg("puppet.laugh");
    public static final DeferredHolder<SoundEvent, SoundEvent> DISPARU_NECK = reg("disparu.neck");
    public static final DeferredHolder<SoundEvent, SoundEvent> DISPARU_SCREAM = reg("disparu.scream");
    public static final DeferredHolder<SoundEvent, SoundEvent> AFFAME_ROAR = reg("affame.roar");
    public static final DeferredHolder<SoundEvent, SoundEvent> AFFAME_JAW = reg("affame.jaw");
    public static final DeferredHolder<SoundEvent, SoundEvent> CREUX_CHATTER = reg("creux.chatter");
    public static final DeferredHolder<SoundEvent, SoundEvent> TREE_SCREAM = reg("tree.scream");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_OPEN_FR = reg("voice.leo.open.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_OPEN_EN = reg("voice.leo.open.en");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_COMING_FR = reg("voice.leo.coming.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_COMING_EN = reg("voice.leo.coming.en");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_BEG_FR = reg("voice.leo.beg.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_BEG_EN = reg("voice.leo.beg.en");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_THANKS_FR = reg("voice.leo.thanks.fr");
    public static final DeferredHolder<SoundEvent, SoundEvent> LEO_THANKS_EN = reg("voice.leo.thanks.en");

    private ModSounds() {
    }

    private static DeferredHolder<SoundEvent, SoundEvent> reg(String name) {
        return SOUNDS.register(name, () -> SoundEvent.createVariableRangeEvent(CopieConforme.id(name)));
    }
}
