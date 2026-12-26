"""Run a pair of isolated Windows or Linux Fabric clients against already built public jars."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import shutil
import struct
import subprocess
import tempfile
import time
import uuid
import wave
import zipfile

HERE = Path(__file__).resolve().parent
BUILD = HERE.parents[1] / 'build'
PROFILES = {'1.21.4': '0.19.1', '1.21.1': '0.18.6', '26.3': '0.20.1'}


DEFAULT_MC = Path('C:/.minecraft') if os.name == 'nt' else Path.home()/'.minecraft'
NO_WINDOW = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
JCEF = '2eb4ca2648bda91d1dfed81e9a37ba92e757aff9'


def java_tool(jdk, name):
    return jdk / (name + '.exe' if os.name == 'nt' else name)


def libraries_for(entries, system):
    for entry in entries:
        name = entry['name']
        if ':natives-' in name and not name.endswith('natives-' + system):
            continue
        # Launcher rules are ordered. A matching rule overrides the preceding ones.
        allowed = 'rules' not in entry
        for rule in entry.get('rules', []):
            target = rule.get('os', {})
            if target.get('name', system) == system and target.get('arch', 'x86_64') in ('amd64', 'x86_64'):
                allowed = rule['action'] == 'allow'
        if allowed:
            yield name


def installation(mc, version):
    """Accept both a merged launcher profile and the Fabric installer's vanilla inheritance."""
    loader = PROFILES[version]
    for name in (f'{version}-Fabric {loader}', f'fabric-loader-{loader}-{version}'):
        profile = mc/'versions'/name
        descriptor = profile/(name+'.json')
        if not descriptor.is_file():
            continue
        meta = json.loads(descriptor.read_text('utf8'))
        client = profile/(name+'.jar')
        if 'inheritsFrom' in meta:
            if meta['inheritsFrom'] != version:
                raise ValueError('Unexpected Minecraft parent for '+name)
            base = mc/'versions'/version
            parent = json.loads((base/(version+'.json')).read_text('utf8'))
            if parent.get('id') != version or 'inheritsFrom' in parent:
                raise ValueError('Expected an unmodified vanilla parent for '+name)
            meta = {**parent, 'libraries':meta['libraries']+parent['libraries']}
            client = base/(version+'.jar')
        if not any(lib.get('name') == 'net.fabricmc:fabric-loader:'+loader for lib in meta['libraries']):
            raise ValueError('Unexpected loader for '+name)
        return profile, meta, client
    raise FileNotFoundError(f'Install Minecraft {version} and Fabric Loader {loader} in the test directory')


def fabric_api(mc,profile,version):
    for mods in (profile/'mods',mc/'mods'):
        candidates = [f for f in mods.glob('fabric-api-*.jar') if f.name.endswith('+'+version+'.jar')]
        if len(candidates)>1:
            raise ValueError('Multiple Fabric API versions in '+str(mods))
        if candidates:
            return candidates[0]
    raise FileNotFoundError('Install fabric-api-<release>+'+version+'.jar in the test profile')


def native_runtime(mc, profile):
    system = platform.system().lower()
    if system not in ('windows', 'linux') or platform.machine().lower() not in ('x86_64', 'amd64'):
        raise ValueError('Use a Windows x64 or Linux x64 test installation')
    file = 'libcef.dll' if system == 'windows' else 'libcef.so'
    rev = Path('jcef-v1') / (system + '_amd64') / JCEF
    explicit = os.getenv('STAGELINK_RINKU')
    roots = [Path(explicit)] if explicit else [profile/'rinku-libraries', mc/'rinku-libraries',
                                              mc/'versions/1.21.4-Fabric 0.16.14/rinku-libraries']
    for root in roots:
        if not all((root/rev/f).is_file() for f in (file, '.complete', 'DISTRIBUTION-MANIFEST.json')):
            continue
        manifest = json.loads((root/rev/'DISTRIBUTION-MANIFEST.json').read_text('utf8'))
        if manifest.get('java_cef_commit') == JCEF and manifest.get('target') == system + '_amd64':
            return root, rev, system
    raise FileNotFoundError(f'Set STAGELINK_RINKU to rinku-libraries with a complete Rinku install under {rev}')


def client_environment(game):
    local = game/'appdata/Local'
    env = {**os.environ, 'APPDATA': str(local.parent), 'LOCALAPPDATA': str(local)}
    if os.name != 'nt':
        # JCEF locks its persistent profile. Two processes must never share a profile,
        # especially the developer's real Rinku cookies.
        env.setdefault('XAUTHORITY', str(Path.home()/'.Xauthority'))
        env.update(HOME=str(game), XDG_DATA_HOME=str(game/'.local/share'),
                   XDG_CACHE_HOME=str(game/'.cache'), XDG_CONFIG_HOME=str(game/'.config'))
    display = os.getenv('STAGELINK_DISPLAY_' + game.name.upper())
    if display:
        env['DISPLAY'] = display
    return env


def prepare(mc, version, tmp, jar, roles='ab', *, prototype=False):
    modern = version == '26.3'
    jdk = Path(os.environ['JAVA25_HOME' if modern else 'JAVA21_HOME']) / 'bin'
    profile, meta, client = installation(mc, version)
    api = fabric_api(mc,profile,version)
    cef, revision, system = native_runtime(mc, profile)
    libs = []
    for name in libraries_for(meta['libraries'], system):
        if name == 'org.ow2.asm:asm:9.6' and not modern:
            continue
        group, art, ver, *ext = name.split(':')
        libs.append(mc / 'libraries' / group.replace('.', '/') / art / ver / ('-'.join([art, ver]+ext)+'.jar'))
    libs.append(client)
    if not jar:
        folder = BUILD if version == '1.21.4' else BUILD / ('minecraft-' + version)
        jar = max((f for f in (folder / 'libs').glob('*public*.jar') if 'sources' not in f.name),
                  key=lambda f: f.stat().st_mtime)
    with zipfile.ZipFile(jar) as z:
        metadata = json.loads(z.read('fabric.mod.json'))
        if metadata['id']!='miningqwq' or metadata['depends']['minecraft']!=version:
            raise ValueError('The mod JAR does not match the selected Minecraft version')
        rinku, = [f for f in z.namelist() if f.startswith('META-INF/jars/rinku') and f.endswith('.jar')]
        (tmp / 'rinku.jar').write_bytes(z.read(rinku))
    missing = [lib for lib in libs if not lib.is_file()]
    if missing:
        raise FileNotFoundError(f'{len(missing)} missing client libraries, first is {missing[0]}')
    cp = os.pathsep.join(map(str, libs))
    if prototype:
        subprocess.run([java_tool(jdk,'javac'), '-cp', cp+os.pathsep+'rinku.jar', '-proc:none', '-encoding', 'UTF-8',
                        '-d', 'classes', HERE/'Probe.java'], cwd=tmp, check=True)
        with zipfile.ZipFile(tmp / 'probe.jar', 'w') as z:
            z.writestr('fabric.mod.json', json.dumps(dict(schemaVersion=1, id='qa_stagelink', version='1',
                        environment='client', entrypoints={'client': ['qa.stagelink.Probe']})))
            for f in (tmp / 'classes').rglob('*.class'):
                z.write(f, f.relative_to(tmp / 'classes').as_posix())
            for name in ['probe.js', 'meter.js']:
                z.write(HERE / name, name)
    with wave.open(str(tmp / 'tone.wav'), 'wb') as wav:
        wav.setparams((1, 2, 48000, 0, 'NONE', 'not compressed'))
        wav.writeframes(b''.join(struct.pack('<h', int(3100*math.sin(i*math.pi*660/48000)))
                                 for i in range(48000))*24)
    for role in roles:
        game = tmp / role
        mods = game / 'mods'
        mods.mkdir(parents=True)
        if prototype:
            shutil.copy2(tmp/'probe.jar', mods)
        for f in (jar,api):
            shutil.copy2(f, mods)
        # Never copy the operator's browser cache or unrelated installed runtimes.
        shutil.copytree(cef/revision, game/'rinku-libraries'/revision)
        (game/'appdata/Local').mkdir(parents=True)
        (game/'options.txt').write_text(('version:5023' if modern else 'version:3955') +
            '\nchatVisibility:2\nonboardAccessibility:false\ntutorialStep:none\npreferredGraphicsBackend:"opengl"'
            '\nrenderDistance:3\nsimulationDistance:5\npauseOnLostFocus:false\nmaxFps:45\n'
            + ('fov:-0.77\n' if role=='c' else ''), 'utf8')
        args = ['-Duser.home='+str(game), '-Dprobe.dir='+str(tmp), '-Dprobe.role='+role,
                '-Dprobe.stop='+('stop' if modern else 'method_1592'),
                '-Xmx2G', '-XX:ActiveProcessorCount=5', '-XX:StackShadowPages=32', '--enable-native-access=ALL-UNNAMED',
                '--add-exports', 'java.base/jdk.internal.misc=ALL-UNNAMED', '-Dfile.encoding=UTF-8',
                '--add-opens', 'java.base/java.nio=ALL-UNNAMED', '-cp', cp,
                'net.fabricmc.loader.impl.launch.knot.KnotClient', '--version', version, '--gameDir', game,
                '--assetsDir', mc/'assets', '--assetIndex', meta['assets'], '--versionType', 'release',
                '--username', 'StageQA'+role, '--accessToken', '0', '--uuid', uuid.uuid4(), '--width', '1280' if role=='c' else '800',
                '--height', '800' if role=='c' else '480']
        (game/'game.args').write_text('\n'.join('"'+str(x).replace('\\','/')+'"' for x in args), 'utf8')
    return jdk, dict(version=version, jar=jar.name, rinku=Path(rinku).name, platform=system,
                     loader=PROFILES[version], fabricApi=api.name,
                     jarSha256=hashlib.sha256(jar.read_bytes()).hexdigest())


def run(mc, version, tmp, out, jar):
    jdk, report = prepare(mc, version, tmp, jar, prototype=True)
    clients = []
    try:
        for role in 'ab':
            game = tmp / role
            with (out / (version+'-'+role+'.log')).open('wb') as log:
                clients.append(subprocess.Popen([java_tool(jdk,'java'), '@game.args'], cwd=game,
                    env=client_environment(game),
                    stdout=log, stderr=subprocess.STDOUT, creationflags=NO_WINDOW))
        for _ in range(150):
            if all((tmp / (role+'-result')).exists() for role in 'ab') or any(p.poll() is not None for p in clients):
                break
            time.sleep(1)
    finally:
        (tmp/'stop').touch()
        for p in clients:
            try:
                p.wait(15)
            except subprocess.TimeoutExpired:
                p.kill()
                p.wait()
    report['exit'] = [p.returncode for p in clients]
    for role in 'ab':
        result = tmp / (role+'-result')
        data = json.loads(result.read_text('utf8')) if result.exists() else {'failure': 'no result'}
        pcm = tmp / (role+'-pcm')
        if pcm.exists():
            samples = [x for x, in struct.iter_unpack('<f', pcm.read_bytes())]
            data['pcmBytes'] = pcm.stat().st_size
            data['pcmHz'] = round(sum(x <= 0 < y for x, y in zip(samples, samples[1:])) * 48000 / len(samples), 1)
            data['pcmRms'] = round(math.sqrt(sum(x*x for x in samples) / len(samples)), 4)
        report[role] = data
    dest = tmp/'b-received.wav'
    report['exact'] = dest.exists() and dest.read_bytes() == (tmp/'tone.wav').read_bytes()
    report['pass'] = report['exact'] and report['b'].get('rejectedBadFile', False) and report['exit'] == [0, 0] and all(
        report[r].get('ok', False) and report[r].get('pcmBytes') == 576000
        and abs(report[r].get('pcmHz', 0)-hz) < 12 and report[r]['pcmRms'] > 0.01
        for r, hz in [('a',660), ('b',440)])
    print(json.dumps(report), flush=True)
    (out/(version+'.json')).write_text(json.dumps(report, indent=2)+'\n', 'utf8')
    return report['pass']


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--mc', type=Path, default=DEFAULT_MC)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--version', choices=PROFILES)
    parser.add_argument('--jar', type=Path)
    args = parser.parse_args()
    if args.jar and not args.version:
        parser.error('--jar requires --version')
    args.out.mkdir(parents=True, exist_ok=True)
    passed = True
    for version in ([args.version] if args.version else PROFILES):
        print('Testing', version, flush=True)
        with tempfile.TemporaryDirectory(prefix='stage-rtc-') as td:
            passed &= run(args.mc.resolve(), version, Path(td), args.out, args.jar)
    raise SystemExit(0 if passed else 1)
