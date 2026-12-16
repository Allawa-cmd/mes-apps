"""Fabrique tous les sons de Copie Conforme : synthèse ffmpeg + voix de synthèse Windows déformées.

Rien n'est copié depuis Minecraft ni téléchargé : tout est calculé ici, libre de droits.
Sortie : OGG Vorbis mono 44,1 kHz (mono = son positionné dans l'espace en jeu) + sounds.json.

Usage : python tools/make_sounds.py
"""
import json
import math
import os
import random
import subprocess
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, '..', 'src', 'main', 'resources', 'assets', 'copieconforme')
SOUNDS = os.path.join(ASSETS, 'sounds')
ENC = ['-ac', '1', '-ar', '44100', '-c:a', 'libvorbis', '-q:a', '5']
TMP = tempfile.mkdtemp(prefix='cc_sounds_')


def ff(args):
    cmd = ['ffmpeg', '-y', '-hide_banner', '-loglevel', 'error'] + args
    subprocess.run(cmd, check=True)


def out(rel):
    path = os.path.join(SOUNDS, rel + '.ogg')
    os.makedirs(os.path.dirname(path), exist_ok=True)
    return path


def synth(rel, expr, dur, af):
    ff(['-f', 'lavfi', '-i', f"aevalsrc='{expr}':s=44100:d={dur}", '-af', af] + ENC + [out(rel)])


# ------------------------------------------------------------------ ambiances
def drones():
    a = ("0.22*sin(2*PI*55*t)+0.18*sin(2*PI*55.6*t)+0.12*sin(2*PI*82.5*t+1.7*sin(2*PI*0.05*t))"
         "+0.07*sin(2*PI*110.4*t)*(0.5+0.5*sin(2*PI*0.11*t))+0.05*sin(2*PI*164.8*t)*(0.5+0.5*sin(2*PI*0.07*t+1))")
    b = ("0.22*sin(2*PI*49*t)+0.17*sin(2*PI*49.4*t)+0.11*sin(2*PI*73.4*t+2*sin(2*PI*0.04*t))"
         "+0.08*sin(2*PI*98.2*t)*(0.5+0.5*sin(2*PI*0.09*t+2))+0.04*sin(2*PI*146.8*t)*(0.5+0.5*sin(2*PI*0.13*t))")
    for i, expr in enumerate((a, b), 1):
        ff(['-f', 'lavfi', '-i', f"aevalsrc='{expr}':s=44100:d=24",
            '-f', 'lavfi', '-i', 'anoisesrc=color=brown:amplitude=0.25:d=24:r=44100',
            '-filter_complex',
            '[1]lowpass=f=260,volume=0.7[n];[0][n]amix=inputs=2:normalize=0,lowpass=f=900,'
            'afade=t=in:d=3,afade=t=out:st=20:d=4,volume=1.7,alimiter=limit=0.9[o]',
            '-map', '[o]'] + ENC + [out(f'ambient/drone_{i}')])


def heartbeat():
    expr = ("lt(t,0.15)*(sin(2*PI*52*t)+0.4*sin(2*PI*104*t))*exp(-t*20)"
            "+gte(t,0.25)*lt(t,0.45)*0.8*(sin(2*PI*46*(t-0.25))+0.4*sin(2*PI*92*(t-0.25)))*exp(-(t-0.25)*20)")
    synth('scare/heartbeat', expr, 1.0, 'lowpass=f=220,volume=3.2,alimiter=limit=0.95')


def knocks():
    def knock_expr(times):
        parts = []
        for ti in times:
            d = f'(t-{ti})'
            parts.append(f'gte(t,{ti})*exp(-{d}*36)*(0.9*sin(2*PI*170*{d})+0.5*sin(2*PI*310*{d})'
                         f'+0.35*(2*random(0)-1)*exp(-{d}*90))')
        return '+'.join(parts)
    synth('scare/knock_1', knock_expr([0, 0.22, 0.44]), 1.4, 'lowpass=f=2200,highpass=f=70,aecho=0.6:0.5:25:0.25,volume=2.4,alimiter=limit=0.9')
    synth('scare/knock_2', knock_expr([0, 0.2, 0.95]), 1.8, 'lowpass=f=2000,highpass=f=70,aecho=0.6:0.5:25:0.25,volume=2.4,alimiter=limit=0.9')


def stings():
    chords = [
        (220, 233.08, 311.13, 466.16),
        (207.65, 220, 293.66, 415.3),
        (110, 116.54, 155.56, 233.08),
    ]
    for i, (a, b, c, d) in enumerate(chords, 1):
        saw = 'sin' if i < 3 else 'saw'
        if saw == 'sin':
            tone = (f'0.30*sin(2*PI*{a}*t)+0.26*sin(2*PI*{b}*t)+0.22*sin(2*PI*{c}*t)+0.20*sin(2*PI*{d}*t)'
                    f'+0.10*sin(2*PI*{d * 1.5:.2f}*t*(1+0.003*sin(2*PI*6*t)))')
        else:
            tone = (f'0.22*(2*mod({a}*t,1)-1)+0.2*(2*mod({b}*t,1)-1)+0.16*(2*mod({c}*t,1)-1)'
                    f'+0.14*(2*mod({d}*t,1)-1)')
        expr = f'exp(-t*1.1)*({tone})+0.5*exp(-t*18)*(2*random(0)-1)'
        synth(f'scare/sting_{i}', expr, 3.5, 'highpass=f=60,lowpass=f=6000,aecho=0.8:0.88:60|130|220:0.4|0.3|0.2,volume=1.5,alimiter=limit=0.9')


def scream(rel, base, rise, length, noise):
    w = math.pi / length
    vib = 2 * math.pi * 9
    phase = f'({base}*t-({rise}/{w:.5f})*cos({w:.5f}*t)+({rise}/{w:.5f})-(12/{vib:.4f})*cos({vib:.4f}*t))'
    env = f'(min(t/0.05,1)*min(({length}-t)/0.3,1))'
    expr = f'{env}*(0.55*(2*mod({phase},1)-1)+{noise}*(2*random(0)-1))'
    ff(['-f', 'lavfi', '-i', f"aevalsrc='{expr}':s=44100:d={length}",
        '-filter_complex',
        '[0]asplit=3[a][b][c];[a]bandpass=f=850:w=500[a1];[b]bandpass=f=2400:w=900[b1];[c]highpass=f=3500,volume=0.4[c1];'
        '[a1][b1][c1]amix=inputs=3:normalize=0,acrusher=bits=8:mix=0.25,aecho=0.7:0.75:45|95:0.35|0.25,volume=3.5,alimiter=limit=0.92[o]',
        '-map', '[o]'] + ENC + [out(rel)])


def reveal_cracks():
    rng = random.Random(5)
    for i in range(1, 4):
        clicks = sorted(rng.uniform(0.0, 0.9) for _ in range(9))
        parts = [f'gte(t,{c:.3f})*exp(-(t-{c:.3f})*260)*(2*random(0)-1)*{rng.uniform(0.5, 1.0):.2f}' for c in clicks]
        stretch = f'0.35*sin(2*PI*({60 + i * 8}*t+{80 + i * 10}*t*t))*exp(-t*1.5)*(0.6+0.4*sin(2*PI*13*t))'
        synth(f'imitator/reveal_{i}', '+'.join(parts) + '+' + stretch, 1.2,
              'highpass=f=40,lowpass=f=7000,aecho=0.6:0.6:35:0.3,volume=2.2,alimiter=limit=0.9')


def breaths():
    shapes = ["0.12+0.88*pow(sin(PI*t/1.6),2)", "0.1+0.9*pow(sin(PI*t/1.1),2)*gt(sin(PI*t/2.2),0)"]
    for i, shape in enumerate(shapes, 1):
        ff(['-f', 'lavfi', '-i', 'anoisesrc=color=pink:amplitude=0.7:d=3.2:r=44100',
            '-af', f"bandpass=f=850:width_type=h:w=900,volume='{shape}':eval=frame,lowpass=f=3000,"
                   "aecho=0.6:0.7:40:0.3,volume=1.8,alimiter=limit=0.9"] + ENC + [out(f'imitator/breath_{i}')])


def chase():
    expr = ("0.55*sin(2*PI*48*mod(t,0.5)*(1-mod(t,0.5)*0.8))*exp(-mod(t,0.5)*7)"
            "+0.22*sin(2*PI*55*t)*(0.6+0.4*sin(2*PI*0.25*t))"
            "+0.09*(2*mod(110*t,1)-1)*(0.5+0.5*sgn(sin(2*PI*1*t)))"
            "+0.12*(2*random(0)-1)*exp(-mod(t+0.25,0.5)*60)")
    synth('imitator/chase_loop', expr, 8, 'lowpass=f=2500,volume=2.0,alimiter=limit=0.9')


def flee():
    ff(['-f', 'lavfi', '-i', 'anoisesrc=color=white:amplitude=0.8:d=1.2:r=44100',
        '-f', 'lavfi', '-i', "aevalsrc='0.4*(2*mod(65*t*(1-0.2*t),1)-1)*exp(-t*2)':s=44100:d=1.2",
        '-filter_complex',
        "[0]bandpass=f=3000:w=2500,volume='if(lt(t,0.1),t/0.1,exp(-(t-0.1)*2.5))':eval=frame[n];"
        "[1]lowpass=f=900[g];[n][g]amix=inputs=2:normalize=0,aecho=0.7:0.7:50:0.3,volume=2.2,alimiter=limit=0.9[o]",
        '-map', '[o]'] + ENC + [out('imitator/flee')])


def glitches():
    for i, f in enumerate((17, 11), 1):
        ff(['-f', 'lavfi', '-i', 'anoisesrc=color=white:amplitude=0.6:d=0.8:r=44100',
            '-f', 'lavfi', '-i', f"aevalsrc='0.35*sgn(sin(2*PI*({700 + 300 * i}+500*sgn(sin(2*PI*9*t)))*t))':s=44100:d=0.8",
            '-filter_complex',
            f"[0]acrusher=bits=3:samples=60:mix=1,volume='gt(sin(2*PI*{f}*t),0.2)':eval=frame[n];"
            "[1]acrusher=bits=4:samples=20:mix=1[b];[n][b]amix=inputs=2:normalize=0,highpass=f=250,volume=1.1,alimiter=limit=0.9[o]",
            '-map', '[o]'] + ENC + [out(f'scare/glitch_{i}')])


def lantern():
    synth('lantern/hum', '0.18*sin(2*PI*220*t)+0.10*sin(2*PI*330*t)+0.06*sin(2*PI*440*t+0.5*sin(2*PI*2*t))+0.04*sin(2*PI*660*t)',
          2.0, 'tremolo=f=4:d=0.25,volume=1.4,alimiter=limit=0.9')
    synth('lantern/recharge', '0.5*sin(2*PI*(600*t+900*t*t))*exp(-t*4)+0.1*(2*random(0)-1)*exp(-t*10)', 0.7,
          'aecho=0.7:0.8:60|120:0.35|0.25,volume=1.4,alimiter=limit=0.9')


# ------------------------------------------------------------------ voix
VOICE_FR = 'Microsoft Hortense Desktop'
VOICE_EN = ['Microsoft David Desktop', 'Microsoft Zira Desktop']

WHISPERS = {
    'fr': ["Je te vois.", "Retourne-toi.", "Ce n'est pas lui.", "Il te copie.", "On est déjà là.", "Ne leur fais pas confiance."],
    'en': ["I see you.", "Turn around.", "That's not him.", "It's copying you.", "We're already here.", "Don't trust them."],
}
CALLS = {
    'fr': ["Viens voir !", "Par ici !", "T'es où ?", "Aide-moi !"],
    'en': ["Come here!", "Over here!", "Where are you?", "Help me!"],
}


def tts(jobs):
    """jobs : liste de (voix, vitesse, fichier wav, texte) -> synthèse Windows (System.Speech)."""
    listing = os.path.join(TMP, 'tts.txt')
    with open(listing, 'w', encoding='utf-8') as f:
        for voice, rate, wav, text in jobs:
            f.write(f'{voice}|{rate}|{wav}|{text}\n')
    script = os.path.join(TMP, 'tts.ps1')
    with open(script, 'w', encoding='utf-8-sig') as f:
        f.write(
            "Add-Type -AssemblyName System.Speech\n"
            "$s = New-Object System.Speech.Synthesis.SpeechSynthesizer\n"
            f"foreach ($l in Get-Content -Encoding UTF8 '{listing}') {{\n"
            "  if ($l.Trim() -eq '') { continue }\n"
            "  $p = $l.Split('|')\n"
            "  $s.SelectVoice($p[0]); $s.Rate = [int]$p[1]\n"
            "  $s.SetOutputToWaveFile($p[2]); $s.Speak($p[3])\n"
            "}\n"
            "$s.SetOutputToNull(); $s.Dispose()\n")
    subprocess.run(['powershell', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script], check=True)


WHISPER_AF = ("aresample=44100,highpass=f=250,lowpass=f=5200,"
              "afftfilt=real='hypot(re,im)*cos((random(0)*2-1)*2*3.14)':imag='hypot(re,im)*sin((random(1)*2-1)*2*3.14)':win_size=512:overlap=0.75,"
              "aecho=0.8:0.85:40|85:0.35|0.25,afade=t=in:d=0.04,volume=3.5,alimiter=limit=0.9")
CALL_AF = ("aresample=44100,asetrate=44100*0.84,aresample=44100,highpass=f=120,lowpass=f=6000,"
           "chorus=0.6:0.9:45|55:0.35|0.3:0.25|0.4:2|2.3,aecho=0.8:0.8:90|170:0.3|0.2,volume=2.0,alimiter=limit=0.9")


def voices():
    jobs = []
    for lang, lines in WHISPERS.items():
        for i, text in enumerate(lines, 1):
            voice = VOICE_FR if lang == 'fr' else VOICE_EN[i % 2]
            jobs.append((voice, -2, os.path.join(TMP, f'whisper_{lang}_{i}.wav'), text))
    for lang, lines in CALLS.items():
        for i, text in enumerate(lines, 1):
            voice = VOICE_FR if lang == 'fr' else VOICE_EN[(i + 1) % 2]
            jobs.append((voice, -1, os.path.join(TMP, f'call_{lang}_{i}.wav'), text))
    tts(jobs)
    for _, _, wav, _ in jobs:
        name = os.path.splitext(os.path.basename(wav))[0]
        kind, lang, idx = name.split('_')
        ff(['-i', wav, '-af', WHISPER_AF if kind == 'whisper' else CALL_AF] + ENC + [out(f'voice/{kind}_{lang}_{idx}')])


# ------------------------------------------------------------------ sounds.json
def sounds_json():
    def ev(files, subtitle, stream=False):
        entries = [{'name': f'copieconforme:{f}', 'stream': True} if stream else f'copieconforme:{f}' for f in files]
        return {'sounds': entries, 'subtitle': f'subtitles.copieconforme.{subtitle}'}

    data = {
        'ambient.drone': ev(['ambient/drone_1', 'ambient/drone_2'], 'ambient.drone', stream=True),
        'scare.heartbeat': ev(['scare/heartbeat'], 'scare.heartbeat'),
        'scare.knock': ev(['scare/knock_1', 'scare/knock_2'], 'scare.knock'),
        'scare.sting': ev([f'scare/sting_{i}' for i in (1, 2, 3)], 'scare.sting'),
        'scare.scream': ev(['scare/scream_1', 'scare/scream_2'], 'scare.scream'),
        'scare.glitch': ev(['scare/glitch_1', 'scare/glitch_2'], 'scare.glitch'),
        'imitator.reveal': ev([f'imitator/reveal_{i}' for i in (1, 2, 3)], 'imitator.reveal'),
        'imitator.breath': ev(['imitator/breath_1', 'imitator/breath_2'], 'imitator.breath'),
        'imitator.chase': ev(['imitator/chase_loop'], 'imitator.chase'),
        'imitator.flee': ev(['imitator/flee'], 'imitator.flee'),
        'failed_copy.scream': ev(['scare/scream_small'], 'failed_copy.scream'),
        'lantern.hum': ev(['lantern/hum'], 'lantern.hum'),
        'lantern.recharge': ev(['lantern/recharge'], 'lantern.recharge'),
        'whisper.fr': ev([f'voice/whisper_fr_{i}' for i in range(1, 7)], 'whisper'),
        'whisper.en': ev([f'voice/whisper_en_{i}' for i in range(1, 7)], 'whisper'),
        'call.fr': ev([f'voice/call_fr_{i}' for i in range(1, 5)], 'call'),
        'call.en': ev([f'voice/call_en_{i}' for i in range(1, 5)], 'call'),
    }
    with open(os.path.join(ASSETS, 'sounds.json'), 'w', encoding='utf-8') as f:
        json.dump(data, f, indent=2)


def main():
    # Tous les sons d'horreur (y compris le grésillement) viennent maintenant d'ElevenLabs
    # (make_sounds_eleven.py, qui écrit aussi sounds.json). Ce script ne fabrique plus que la lanterne.
    lantern()
    print('sons synthétisés OK (lanterne) ->', SOUNDS)


if __name__ == '__main__':
    main()
