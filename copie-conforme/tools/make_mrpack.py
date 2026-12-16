"""Construit dist/Copie-Conforme-<version>.mrpack : une instance Modrinth prête à jouer.

Contenu : le mod (build/libs), GeckoLib, Simple Voice Chat, Sodium, Iris et les shaders Hysteria,
avec Iris réglé pour démarrer directement avec Hysteria. Les mods tiers sont référencés par leur
lien Modrinth officiel (avec empreintes), jamais copiés dans le pack.

Usage : python tools/make_mrpack.py   (après ./gradlew build)
"""
import hashlib
import json
import os
import sys
import urllib.parse
import urllib.request
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..'))
UA = {'User-Agent': 'copie-conforme-pack-builder/1.0'}

GAME = '1.21.1'
LOADER = 'neoforge'

# projet Modrinth -> (côté client, côté serveur)
MODS = {
    'geckolib': ('required', 'required'),
    'simple-voice-chat': ('required', 'required'),
    'sodium': ('required', 'unsupported'),
    'iris': ('required', 'unsupported'),
}
SHADER_PROJECT = 'hysteria-shaders'


def props():
    values = {}
    with open(os.path.join(ROOT, 'gradle.properties'), encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith('#') and '=' in line:
                k, v = line.split('=', 1)
                values[k.strip()] = v.strip()
    return values


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=30) as r:
        return json.load(r)


def version(project, version_id=None, loaders=None, game=True):
    if version_id:
        return get(f'https://api.modrinth.com/v2/version/{version_id}')
    query = {}
    if loaders:
        query['loaders'] = json.dumps(loaders)
    if game:
        query['game_versions'] = json.dumps([GAME])
    versions = get(f'https://api.modrinth.com/v2/project/{project}/version?' + urllib.parse.urlencode(query))
    releases = [v for v in versions if v['version_type'] == 'release'] or versions
    if not releases:
        raise SystemExit(f'Aucune version trouvée pour {project}')
    return releases[0]


# Packs de textures horreur 16x16 (du moins prioritaire au plus prioritaire).
RESOURCE_PACKS = ['haunted-hills', 'spooky-birch', 'horror-environment']


def entry(v, folder, client, server):
    f = next((x for x in v['files'] if x['primary']), v['files'][0])
    return {
        'path': f'{folder}/{f["filename"]}',
        'hashes': {'sha1': f['hashes']['sha1'], 'sha512': f['hashes']['sha512']},
        'env': {'client': client, 'server': server},
        'downloads': [f['url']],
        'fileSize': f['size'],
    }


def main():
    p = props()
    mod_version = p['mod_version']
    pinned = {
        'geckolib': p.get('geckolib_version'),
        'simple-voice-chat': p.get('voicechat_version'),
        'sodium': p.get('sodium_version'),
        'iris': p.get('iris_version'),
    }
    files = []
    for project, (client, server) in MODS.items():
        v = version(project, pinned.get(project), [LOADER])
        files.append(entry(v, 'mods', client, server))
        print(f'  {project}: {v["version_number"]}')
    try:
        shader = version(SHADER_PROJECT, loaders=['iris'])
    except Exception:
        shader = version(SHADER_PROJECT, loaders=['iris'], game=False)
    shader_entry = entry(shader, 'shaderpacks', 'required', 'unsupported')
    files.append(shader_entry)
    shader_file = os.path.basename(shader_entry['path'])
    print(f'  shaders: {shader["version_number"]} ({shader_file})')

    packs = []
    for project in RESOURCE_PACKS:
        v = version(project)
        e = entry(v, 'resourcepacks', 'required', 'unsupported')
        files.append(e)
        packs.append(os.path.basename(e['path']))
        print(f'  pack de textures {project}: {v["version_number"]}')

    jar = os.path.join(ROOT, 'build', 'libs', f'copieconforme-{mod_version}.jar')
    if not os.path.exists(jar):
        sys.exit(f'Introuvable : {jar} (lancez ./gradlew build)')

    index = {
        'formatVersion': 1,
        'game': 'minecraft',
        'versionId': mod_version,
        'name': f'Copie Conforme {mod_version}',
        'summary': "Mod d'horreur à jouer entre potes : quelque chose copie tout ce qu'il voit.",
        'files': files,
        'dependencies': {'minecraft': GAME, 'neoforge': p['neo_version']},
    }
    out_dir = os.path.join(ROOT, 'dist')
    os.makedirs(out_dir, exist_ok=True)
    out = os.path.join(out_dir, f'Copie-Conforme-{mod_version}.mrpack')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('modrinth.index.json', json.dumps(index, indent=2, ensure_ascii=False))
        z.write(jar, f'overrides/mods/{os.path.basename(jar)}')
        order = ['vanilla', 'mod_resources'] + [f'file/{n}' for n in packs]
        z.writestr('client-overrides/options.txt', 'resourcePacks:' + json.dumps(order) + '\n')
        z.writestr('client-overrides/config/iris.properties', f'enableShaders=true\nshaderPack={shader_file}\n')
    sha = hashlib.sha256(open(out, 'rb').read()).hexdigest()[:16]
    print(f'Pack prêt : {out} ({os.path.getsize(out) // 1024} Ko, sha256 {sha}…)')


if __name__ == '__main__':
    main()
