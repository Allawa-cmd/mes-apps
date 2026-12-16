"""Sons de Copie Conforme générés avec ElevenLabs (effets sonores + voix), convertis en OGG mono.

La clé est lue dans Minecraft/.env (ELEVENLABS_API_KEY=...) et n'est jamais affichée.
Les MP3 bruts sont gardés dans build/eleven/ (hors git) pour pouvoir retraiter sans repayer.

Usage :
  python tools/make_sounds_eleven.py credits          crédits restants
  python tools/make_sounds_eleven.py info             voix et modèles disponibles
  python tools/make_sounds_eleven.py sfx [noms...]    génère les effets (tous, ou ceux nommés)
  python tools/make_sounds_eleven.py voices <voix_chuchote> <voix_appel>   chuchotements et appels FR + EN
  python tools/make_sounds_eleven.py altar <voix_chuchote>   la voix de l'autel (FR + EN)
  python tools/make_sounds_eleven.py leo <voix_appel>  les supplications de Leo à la porte (FR + EN)
  python tools/make_sounds_eleven.py json             réécrit sounds.json
"""
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..'))
ASSETS = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'copieconforme')
SOUNDS = os.path.join(ASSETS, 'sounds')
CACHE = os.path.join(ROOT, 'build', 'eleven')

# nom -> ([(prompt, durée en s, influence du prompt)], loudness cible LUFS)
SFX = {
    'scare/scream': ([
        ("Terrifying inhuman shriek screamed right into the microphone, a distorted human scream layered with a high-pitched animal screech, raw, harsh and very loud, horror movie jumpscare, no music", 1.8, 0.6),
        ("Monstrous demonic scream at point blank range, a guttural roar rising into a piercing shriek, distorted, loud horror jumpscare, no music", 1.8, 0.6),
    ], -9),
    'imitator/far_scream': ([
        ("Distant inhuman scream echoing across a dark forest at night, long natural reverb, chilling", 3.5, 0.5),
        ("A faraway tortured howl that sounds almost human, echoing through stone caves, long reverb", 3.5, 0.5),
    ], -15),
    'imitator/reveal': ([
        ("Bones cracking and snapping, joints popping loudly as a body stretches and contorts unnaturally, close, horror", 1.6, 0.6),
        ("A rapid series of sharp bone cracks and creaking joints, a spine twisting, unsettling, close", 1.6, 0.6),
        ("Neck bones cracking one by one with sickening snaps, then a low inhuman exhale", 2.0, 0.5),
    ], -13),
    'imitator/breath': ([
        ("Slow heavy ragged breathing of a large creature right behind you, raspy and menacing, close microphone", 3.5, 0.5),
        ("Wet raspy breathing and a low clicking throat sound, something lurking very close in the dark", 3.5, 0.5),
    ], -17),
    'imitator/run': ([
        ("Fast heavy sprinting footsteps of a tall creature charging through grass and dirt, erratic rhythm, growling breaths", 4.0, 0.5),
        ("Something running at full speed on long limbs, irregular heavy thudding steps, panting and snarling", 4.0, 0.5),
    ], -13),
    'imitator/chase': ([
        ("Intense horror chase music, pounding low drums, frantic dissonant screeching strings, rising panic, loopable", 8.0, 0.4),
    ], -16),
    'imitator/flee': ([
        ("Inhuman hissing shriek of a creature recoiling in pain from bright light, retreating quickly", 1.6, 0.6),
    ], -13),
    'scare/sting': ([
        ("Horror movie jump scare stinger, a sudden loud dissonant orchestral hit with screeching violins", 3.0, 0.6),
        ("Sharp horror stinger, a metallic scraping screech and a deep boom, sudden", 3.0, 0.6),
        ("Unsettling reverse cymbal swell into a slammed dissonant piano cluster, horror", 3.0, 0.5),
    ], -11),
    'ambient/drone': ([
        ("Deep unsettling dark ambient drone, low rumble with distant metallic groans and faint whispers, horror atmosphere", 15.0, 0.4),
        ("Ominous low cavernous drone with slow pulsing sub bass and far away creaking, dread", 15.0, 0.4),
    ], -22),
    'scare/knock': ([
        ("Three slow heavy knocks on a wooden door at night, heard from inside the house, muffled", 2.0, 0.6),
        ("Two quick knocks then one slow loud knock on a wooden door, dry", 2.2, 0.6),
    ], -14),
    'scare/failed_scream': ([
        ("A cow moo that slowly distorts into a human scream, wrong and unsettling", 1.8, 0.6),
        ("A pig squeal that morphs into a human wail, disturbing", 1.6, 0.6),
    ], -14),
    'scare/heartbeat': ([
        ("A single deep human heartbeat, lub-dub, loud and close, dry, no reverb", 1.0, 0.7),
    ], -12),
    'scare/glitch': ([
        ("Analog TV static burst with VHS tape distortion and warbling signal interference, creepy found footage, short", 1.3, 0.6),
        ("Old radio losing signal, crackling interference and a distorted warped voice fragment, unsettling, short", 1.3, 0.6),
    ], -16),
    # Étape 2 : l'histoire
    'story/rumble': ([
        ("Deep earthquake rumble building up, the ground shaking violently, rocks grinding and cracking, ending with a low cosmic boom, terrifying", 6.0, 0.5),
    ], -12),
    'story/bell': ([
        ("A single old village bell toll that is detuned and warped, slowed down, the ring bending downward unnaturally with a faint human moan inside it, horror", 4.0, 0.5),
        ("A cracked iron bell ringing once, its tone sinking and dissolving into ghostly whispers, eerie, long reverb", 4.0, 0.5),
    ], -12),
    'story/chorus': ([
        ("Dozens of distorted human voices screaming together at the same moment then cutting off abruptly into silence, possessed crowd, horror", 3.0, 0.5),
    ], -11),
    'story/imprint': ([
        ("A deep resonant crystal hum swelling with a soft ghostly choir breath and one heavy heartbeat thump, mysterious and ominous", 2.5, 0.5),
    ], -14),
    # Étape 3 : la Copie et la fin
    'portal/open': ([
        ("A reality tearing open: crackling electric static, a deep whooshing rush and a glassy shimmer, a horror portal opening, cinematic", 4.0, 0.5),
    ], -11),
    'portal/hum': ([
        ("Low unsettling portal hum with faint crackling static and distant distorted whispers, eerie, loopable", 6.0, 0.4),
    ], -18),
    'boss/laugh': ([
        ("A distorted inhuman giggle, a childlike laugh layered with a deep growl, close and mocking, horror", 2.0, 0.6),
        ("A raspy mocking chuckle from a monster, warped and pitched down, echoing, horror", 2.0, 0.6),
    ], -12),
    'story/collapse': ([
        ("The world crumbling apart: massive rocks breaking and falling into an abyss, deep groaning earth, howling wind, apocalyptic collapse", 6.0, 0.5),
    ], -12),
    'music/credits': ([
        ("Slow eerie music box lullaby, slightly out of tune and warped, melancholic, the ending credits of a horror film, gentle", 22.0, 0.5),
    ], -16),
    # Les 12 frayeurs
    'scare/flesh': ([
        ("Wet fleshy squelch of an eyelid peeling open, sticky and gross, close microphone, horror", 1.2, 0.6),
    ], -14),
    'tree/creak': ([
        ("A huge old tree trunk slowly twisting around with deep groaning wood creaks and splintering cracks, like a giant neck turning, horror", 2.5, 0.6),
    ], -12),
    'tree/roots': ([
        ("Thick roots ripping violently out of the earth, dirt tearing, wood snapping and cracking, a tree pulling itself out of the ground, horror", 3.0, 0.6),
    ], -11),
    'tree/skitter': ([
        ("Fast clattering wooden legs skittering across the ground like a giant spider made of branches, rapid knocking of wood on dirt, horror", 2.0, 0.6),
        ("Many wooden limbs scrambling quickly over grass and dirt, rattling branches and dry twigs snapping, frantic, horror", 2.0, 0.6),
    ], -12),
    'tree/giggle': ([
        ("A deep creaking wooden voice giggling, a childlike laugh made of groaning wood, slow and wrong, distorted horror", 2.0, 0.6),
    ], -11),
    'ice/knock': ([
        ("Muffled heavy knocks from underneath thick ice on a frozen lake, deep hollow thuds through water and ice, eerie", 1.5, 0.6),
    ], -12),
    'ice/crack': ([
        ("Loud sharp cracking of thick lake ice splitting under your feet, a long crackling fracture spreading, frightening", 2.0, 0.6),
    ], -11),
    'well/climb': ([
        ("Something wet and heavy clawing its way up the stone walls of a deep well, splashing water, scraping nails and gurgling breaths, horror", 3.0, 0.6),
    ], -11),
    'tv/static': ([
        ("Old CRT television white noise static hiss with faint warbling interference, loopable, eerie", 4.0, 0.5),
    ], -18),
    'tall/drone': ([
        ("A sudden deep distorted low drone swell with a faint high whine, like a signal glitch, unsettling, short", 2.0, 0.5),
    ], -14),
    # Un monstre par frayeur
    'tree/scream': ([
        ("A giant tree screaming: groaning wood splitting apart into a deep inhuman roar, loud horror jumpscare, no music", 2.0, 0.6),
    ], -9),
    'noyee/gurgle': ([
        ("Wet gurgling breath of a drowned woman underwater, bubbling and choking, close microphone, horror", 2.5, 0.6),
    ], -13),
    'noyee/crawl': ([
        ("Fast wet slapping crawl on stone, bony limbs scrambling, dripping water and nails scraping, horror", 2.0, 0.6),
    ], -13),
    'noyee/scream': ([
        ("A drowned woman's scream bursting out of water, gurgling piercing shriek right into the microphone, horror jumpscare, no music", 1.8, 0.6),
    ], -9),
    'gele/moan': ([
        ("Deep muffled moan from under frozen water, distorted underwater groan with bubbles, eerie", 3.0, 0.5),
    ], -13),
    'gele/scream': ([
        ("Thick ice shattering and an inhuman gurgling roar bursting through, loud horror jumpscare, no music", 1.8, 0.6),
    ], -9),
    'puppet/creak': ([
        ("Old wooden puppet joints creaking slowly, marionette strings tightening and twanging, eerie and quiet", 2.5, 0.6),
    ], -14),
    'puppet/laugh': ([
        ("A wooden ventriloquist dummy cackling laugh, high-pitched and distorted, its wooden jaw clacking, terrifying, close", 2.0, 0.6),
    ], -9),
    'disparu/neck': ([
        ("Vertebrae cracking one by one as a human neck stretches unnaturally long, wet bone snaps and creaks, horror", 2.5, 0.6),
    ], -11),
    'disparu/scream': ([
        ("A young man's voice distorting into a stretched inhuman shriek, warped and glitching, horror jumpscare, no music", 1.8, 0.6),
    ], -9),
    'affame/roar': ([
        ("A starving emaciated monster roaring and shrieking, raspy, hungry and furious, horror, no music", 2.5, 0.6),
    ], -10),
    'affame/jaw': ([
        ("A huge jaw dislocating with a loud bone crack and wet tearing, then a low hungry growl, close, horror", 1.8, 0.6),
    ], -11),
    'creux/chatter': ([
        ("Rows of teeth chattering and clicking inside a hollow throat, wet clattering and a hiss, horror jumpscare", 1.8, 0.6),
    ], -9),
}

# Leo, derrière la porte (voix des appels). Étouffé par la porte, sauf le dernier : chuchoté juste derrière vous.
LEO_LINES = {
    'open': {'fr': "[desperate] Ouvre-moi... s'il te plaît.", 'en': "[desperate] Open the door... please."},
    'coming': {'fr': "[panicked] Il arrive ! Ouvre ! Ouvre !", 'en': "[panicked] It's coming! Open up! Open up!"},
    'beg': {'fr': "[crying] Je t'en supplie...", 'en': "[crying] I'm begging you..."},
    'thanks': {'fr': "[whispers] Merci quand même.", 'en': "[whispers] Thanks anyway."},
}
DOOR_AF = "lowpass=f=1500,highpass=f=90,aecho=0.7:0.5:25|55:0.3|0.2"
CLOSE_AF = "highpass=f=110,aecho=0.6:0.4:20:0.15"

# Ce que dit l'Imitateur quand il se retourne, au cœur de la Copie (même traitement que la voix de l'autel).
BOSS_LINES = {'fr': "Reste avec moi.", 'en': "Stay with me."}

# La voix de l'autel : un chuchotement doublé d'une copie plus grave (chuchoteuse : Lily).
ALTAR_LINES = {'fr': "Merci... vous m'avez ouvert.", 'en': "Thank you... you let me in."}
ALTAR_AF = ("asplit[a][b];[b]asetrate=44100*0.72,aresample=44100,volume=0.8[low];"
            "[a][low]amix=inputs=2:duration=longest,highpass=f=70,aecho=0.8:0.85:60|130|260:0.45|0.3|0.2")

VOICE_LINES = {
    'whisper': {
        'fr': ["Je te vois.", "Retourne-toi.", "Ce n'est pas lui.", "Il te copie.", "On est déjà là.", "Ne leur fais pas confiance."],
        'en': ["I see you.", "Turn around.", "That's not him.", "It's copying you.", "We're already here.", "Don't trust them."],
    },
    'call': {
        'fr': ["Viens voir !", "Par ici !", "T'es où ?", "Aide-moi !"],
        'en': ["Come here!", "Over here!", "Where are you?", "Help me!"],
    },
}

WHISPER_AF = "highpass=f=120,aecho=0.7:0.6:35|70:0.25|0.15"
CALL_AF = "asetrate=44100*0.97,aresample=44100,highpass=f=100,aecho=0.8:0.7:70|140:0.35|0.25"


def key():
    path = os.path.join(ROOT, '.env')
    with open(path, encoding='utf-8-sig') as f:
        for line in f:
            m = re.match(r'\s*(?:export\s+)?(?:ELEVENLABS_API_KEY|ELEVEN_KEY)\s*=\s*["\']?([^"\'\s#]+)', line)
            if m:
                return m.group(1)
    sys.exit('Pas de clé ElevenLabs dans .env')


def api(method, path, body=None, raw=False):
    data = json.dumps(body).encode('utf-8') if body is not None else None
    req = urllib.request.Request('https://api.elevenlabs.io' + path, data=data, method=method,
                                 headers={'xi-api-key': key(), 'content-type': 'application/json', 'accept': '*/*'})
    try:
        with urllib.request.urlopen(req, timeout=240) as r:
            payload = r.read()
    except urllib.error.HTTPError as e:
        raise RuntimeError(f'HTTP {e.code} sur {path} : {e.read().decode("utf-8", "replace")[:400]}')
    return payload if raw else json.loads(payload)


def to_ogg(src, dest, lufs, extra_af=None):
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    chain = (extra_af + ',' if extra_af else '') + f'loudnorm=I={lufs}:TP=-1:LRA=11,alimiter=limit=0.95'
    subprocess.run(['ffmpeg', '-y', '-hide_banner', '-loglevel', 'error', '-i', src, '-af', chain,
                    '-ac', '1', '-ar', '44100', '-c:a', 'libvorbis', '-q:a', '6', dest], check=True)


def credits():
    try:
        s = api('GET', '/v1/user/subscription')
        used, limit = s.get('character_count', 0), s.get('character_limit', 0)
        print(f"Forfait {s.get('tier')} : {used} / {limit} crédits utilisés, reste {limit - used}")
    except RuntimeError as e:
        print('Crédits illisibles avec cette clé :', e)


def info():
    models = api('GET', '/v1/models')
    print('Modèles TTS :', ', '.join(m['model_id'] for m in models if m.get('can_do_text_to_speech')))
    voices = api('GET', '/v1/voices').get('voices', [])
    for v in voices:
        labels = v.get('labels') or {}
        desc = ', '.join(f'{k}={labels[k]}' for k in ('gender', 'age', 'accent', 'descriptive', 'description', 'use_case') if labels.get(k))
        print(f"  {v['voice_id']}  {v['name']}  ({v.get('category')}) {desc}")


def sfx(names):
    os.makedirs(CACHE, exist_ok=True)
    for name, (takes, lufs) in SFX.items():
        if names and name not in names:
            continue
        for i, (prompt, duration, influence) in enumerate(takes, 1):
            raw = os.path.join(CACHE, f'{name.replace("/", "_")}_{i}.mp3')
            if not os.path.exists(raw):
                audio = api('POST', '/v1/sound-generation?output_format=mp3_44100_128',
                            {'text': prompt, 'duration_seconds': duration, 'prompt_influence': influence}, raw=True)
                with open(raw, 'wb') as f:
                    f.write(audio)
            to_ogg(raw, os.path.join(SOUNDS, f'{name}_{i}.ogg'), lufs)
            print(f'  {name}_{i} OK')


def voices(whisper_voice, call_voice):
    os.makedirs(CACHE, exist_ok=True)
    for kind, langs in VOICE_LINES.items():
        voice = whisper_voice if kind == 'whisper' else call_voice
        for lang, lines in langs.items():
            for i, text in enumerate(lines, 1):
                spoken = f'[whispers] {text}' if kind == 'whisper' else text
                raw = os.path.join(CACHE, f'voice_{kind}_{lang}_{i}.mp3')
                if not os.path.exists(raw):
                    audio = api('POST', f'/v1/text-to-speech/{voice}?output_format=mp3_44100_128',
                                {'text': spoken, 'model_id': 'eleven_v3', 'voice_settings': {'stability': 0.0, 'similarity_boost': 0.8}}, raw=True)
                    with open(raw, 'wb') as f:
                        f.write(audio)
                to_ogg(raw, os.path.join(SOUNDS, 'voice', f'{kind}_{lang}_{i}.ogg'),
                       -16 if kind == 'whisper' else -14, WHISPER_AF if kind == 'whisper' else CALL_AF)
                print(f'  voice/{kind}_{lang}_{i} OK')


def altar(voice):
    """La voix de l'autel et celle du boss : un chuchotement doublé d'une copie plus grave."""
    os.makedirs(CACHE, exist_ok=True)
    for prefix, lines in (('altar', ALTAR_LINES), ('boss', BOSS_LINES)):
        for lang, text in lines.items():
            raw = os.path.join(CACHE, f'voice_{prefix}_{lang}.mp3')
            if not os.path.exists(raw):
                audio = api('POST', f'/v1/text-to-speech/{voice}?output_format=mp3_44100_128',
                            {'text': f'[whispers] {text}', 'model_id': 'eleven_v3', 'voice_settings': {'stability': 0.0, 'similarity_boost': 0.8}}, raw=True)
                with open(raw, 'wb') as f:
                    f.write(audio)
            to_ogg(raw, os.path.join(SOUNDS, 'voice', f'{prefix}_{lang}.ogg'), -13, ALTAR_AF)
            print(f'  voice/{prefix}_{lang} OK')


def leo(voice):
    """Les supplications de Leo à la porte (FR + EN)."""
    os.makedirs(CACHE, exist_ok=True)
    for key, langs in LEO_LINES.items():
        for lang, text in langs.items():
            raw = os.path.join(CACHE, f'voice_leo_{key}_{lang}.mp3')
            if not os.path.exists(raw):
                audio = api('POST', f'/v1/text-to-speech/{voice}?output_format=mp3_44100_128',
                            {'text': text, 'model_id': 'eleven_v3', 'voice_settings': {'stability': 0.0, 'similarity_boost': 0.8}}, raw=True)
                with open(raw, 'wb') as f:
                    f.write(audio)
            to_ogg(raw, os.path.join(SOUNDS, 'voice', f'leo_{key}_{lang}.ogg'), -14 if key != 'thanks' else -15,
                   CLOSE_AF if key == 'thanks' else DOOR_AF)
            print(f'  voice/leo_{key}_{lang} OK')


def sounds_json():
    def ev(files, subtitle, stream=False):
        entries = [{'name': f'copieconforme:{f}', 'stream': True} if stream else f'copieconforme:{f}' for f in files]
        return {'sounds': entries, 'subtitle': f'subtitles.copieconforme.{subtitle}'}

    def takes(name):
        return [f'{name}_{i}' for i in range(1, len(SFX[name][0]) + 1)]

    data = {
        'ambient.drone': ev(takes('ambient/drone'), 'ambient.drone', stream=True),
        'scare.heartbeat': ev(takes('scare/heartbeat'), 'scare.heartbeat'),
        'scare.knock': ev(takes('scare/knock'), 'scare.knock'),
        'scare.sting': ev(takes('scare/sting'), 'scare.sting'),
        'scare.scream': ev(takes('scare/scream'), 'scare.scream'),
        'scare.glitch': ev(takes('scare/glitch'), 'scare.glitch'),
        'imitator.reveal': ev(takes('imitator/reveal'), 'imitator.reveal'),
        'imitator.breath': ev(takes('imitator/breath'), 'imitator.breath'),
        'imitator.chase': ev(takes('imitator/chase'), 'imitator.chase'),
        'imitator.run': ev(takes('imitator/run'), 'imitator.run'),
        'imitator.far_scream': ev(takes('imitator/far_scream'), 'imitator.far_scream'),
        'imitator.flee': ev(takes('imitator/flee'), 'imitator.flee'),
        'failed_copy.scream': ev(takes('scare/failed_scream'), 'failed_copy.scream'),
        'lantern.hum': ev(['lantern/hum'], 'lantern.hum'),
        'lantern.recharge': ev(['lantern/recharge'], 'lantern.recharge'),
        'whisper.fr': ev([f'voice/whisper_fr_{i}' for i in range(1, 7)], 'whisper'),
        'whisper.en': ev([f'voice/whisper_en_{i}' for i in range(1, 7)], 'whisper'),
        'call.fr': ev([f'voice/call_fr_{i}' for i in range(1, 5)], 'call'),
        'call.en': ev([f'voice/call_en_{i}' for i in range(1, 5)], 'call'),
        'voice.altar.fr': ev(['voice/altar_fr'], 'voice.altar'),
        'voice.altar.en': ev(['voice/altar_en'], 'voice.altar'),
        'story.rumble': ev(takes('story/rumble'), 'story.rumble'),
        'story.bell': ev(takes('story/bell'), 'story.bell'),
        'story.chorus': ev(takes('story/chorus'), 'story.chorus'),
        'story.imprint': ev(takes('story/imprint'), 'story.imprint'),
        'portal.open': ev(takes('portal/open'), 'portal.open'),
        'portal.hum': ev(takes('portal/hum'), 'portal.hum'),
        'boss.laugh': ev(takes('boss/laugh'), 'boss.laugh'),
        'story.collapse': ev(takes('story/collapse'), 'story.collapse'),
        'music.credits': ev(takes('music/credits'), 'music.credits', stream=True),
        'voice.boss.fr': ev(['voice/boss_fr'], 'voice.boss'),
        'voice.boss.en': ev(['voice/boss_en'], 'voice.boss'),
        'scare.flesh': ev(takes('scare/flesh'), 'scare.flesh'),
        'tree.creak': ev(takes('tree/creak'), 'tree.creak'),
        'tree.roots': ev(takes('tree/roots'), 'tree.roots'),
        'tree.skitter': ev(takes('tree/skitter'), 'tree.skitter'),
        'tree.giggle': ev(takes('tree/giggle'), 'tree.giggle'),
        'ice.knock': ev(takes('ice/knock'), 'ice.knock'),
        'ice.crack': ev(takes('ice/crack'), 'ice.crack'),
        'well.climb': ev(takes('well/climb'), 'well.climb'),
        'tv.static': ev(takes('tv/static'), 'tv.static'),
        'tall.drone': ev(takes('tall/drone'), 'tall.drone'),
        'tree.scream': ev(takes('tree/scream'), 'tree.scream'),
        'noyee.gurgle': ev(takes('noyee/gurgle'), 'noyee.gurgle'),
        'noyee.crawl': ev(takes('noyee/crawl'), 'noyee.crawl'),
        'noyee.scream': ev(takes('noyee/scream'), 'noyee.scream'),
        'gele.moan': ev(takes('gele/moan'), 'gele.moan'),
        'gele.scream': ev(takes('gele/scream'), 'gele.scream'),
        'puppet.creak': ev(takes('puppet/creak'), 'puppet.creak'),
        'puppet.laugh': ev(takes('puppet/laugh'), 'puppet.laugh'),
        'disparu.neck': ev(takes('disparu/neck'), 'disparu.neck'),
        'disparu.scream': ev(takes('disparu/scream'), 'disparu.scream'),
        'affame.roar': ev(takes('affame/roar'), 'affame.roar'),
        'affame.jaw': ev(takes('affame/jaw'), 'affame.jaw'),
        'creux.chatter': ev(takes('creux/chatter'), 'creux.chatter'),
    }
    for key in LEO_LINES:
        for lang in ('fr', 'en'):
            data[f'voice.leo.{key}.{lang}'] = ev([f'voice/leo_{key}_{lang}'], 'voice.leo')
    with open(os.path.join(ASSETS, 'sounds.json'), 'w', encoding='utf-8') as f:
        json.dump(data, f, indent=2)
    print('sounds.json OK')


if __name__ == '__main__':
    cmd = sys.argv[1] if len(sys.argv) > 1 else 'credits'
    if cmd == 'credits':
        credits()
    elif cmd == 'info':
        info()
    elif cmd == 'sfx':
        sfx(set(sys.argv[2:]))
    elif cmd == 'voices':
        voices(sys.argv[2], sys.argv[3])
    elif cmd == 'altar':
        altar(sys.argv[2])
    elif cmd == 'leo':
        leo(sys.argv[2])
    elif cmd == 'json':
        sounds_json()
