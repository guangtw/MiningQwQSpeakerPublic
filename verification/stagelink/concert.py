"""End-to-end test. Only run on disposable, offline test-world fixtures."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
import zipfile
import run

HERE = Path(__file__).resolve().parent


def build_mod(tmp, version, cp, jdk, roles='ab'):
    source = (HERE/'Concert.java.in').read_text('utf8')
    source=source.replace('    void tick(MinecraftClient c) {',(HERE/'Mics.java.in').read_text('utf8')+'\n    void tick(MinecraftClient c) {')
    source=source.replace('    void tick(MinecraftClient c) {',(HERE/'Film.java.in').read_text('utf8')+'\n    void tick(MinecraftClient c) {')
    source=source.replace('    void tick(MinecraftClient c) {',(HERE/'Show.java.in').read_text('utf8')+'\n    void tick(MinecraftClient c) {')
    source=source.replace('    void tick(MinecraftClient c) {',(HERE/'Services.java.in').read_text('utf8')+'\n    void tick(MinecraftClient c) {')
    modern = version == '26.3'
    if modern:
        source=source.replace("net.minecraft.client.util.ScreenshotRecorder.saveScreenshot(c.runDirectory,",
                              "net.minecraft.client.Screenshot.grab(c.gameDirectory,").replace(
                              'c.getFramebuffer(),','c.gameRenderer.mainRenderTarget(),1,')
        for old, new in [
            ('net.minecraft.client.gui.widget.TextFieldWidget','net.minecraft.client.gui.components.EditBox'),
            ('.setText(','.setValue('), ('box.getText()', 'box.getValue()'),
            ('net.minecraft.util.math','net.minecraft.core'), ('b.getRenderer().getTextureID()>0','b.getRenderer().isTextureReady()'), ('MinecraftClient','Minecraft'), ('c.options.hudHidden=true','{ if (!c.gui.hud.isHidden()) c.gui.hud.toggle(); }'),
            ('c.options.hudHidden=false','{ if (c.gui.hud.isHidden()) c.gui.hud.toggle(); }'),
            ('closeHandledScreen()', 'closeContainer()'), ('scheduleStop','stop'), ('getNetworkHandler','getConnection'), ('getPlayerList','getOnlinePlayers'),
            ('getServer()', 'getSingleplayerServer()'), ('setOnlineMode','setUsesAuthentication'),
            ('getNetworkIo().bind','getConnection().startTcpServerListener'),
            ('getCommandManager().executeWithPrefix(s.getCommandSource()', 'getCommands().performPrefixedCommand(s.createCommandSourceStack()'),
            ('getOverworld()', 'overworld()'), ('c.world.', 'c.level.'),('c.currentScreen','c.gui.screen()'),
            ('currentScreenHandler','containerMenu'),('getPlayers()','players()'),('openHandledScreen','openMenu'),
            ('.get(StageLampBlock.LIT)', '.getValue(StageLampBlock.LIT)')]:
            source = source.replace(old, new)
    if version == '1.21.4':
        source = source.replace("        if (both==65) StageClient.importFiles(desk,List.of(dir.resolve(\"tone.wav\"),dir.resolve(\"next.wav\")));", """
        if (both==30) s.execute(() -> {
            var world=s.getOverworld();
            world.getPlayers().getFirst().openHandledScreen((MusicConsoleBlockEntity)world.getBlockEntity(desk));
        });
        if (both==50 && c.currentScreen instanceof com.example.screen.MusicConsoleScreen screen) try {
            var field = screen.getClass().getDeclaredField("page");
            field.setAccessible(true);
            field.set(screen, Enum.valueOf((Class)field.getType(),"DISCOVER"));
        } catch (Exception error) { throw new RuntimeException(error); }
        if (both==62) net.minecraft.client.util.ScreenshotRecorder.saveScreenshot(c.runDirectory,
                "discovery.png",c.getFramebuffer(),message -> System.out.println("[SL-QA] screenshot"));
        if (both==65 && c.currentScreen instanceof com.example.screen.MusicConsoleScreen screen)
            ((net.minecraft.client.gui.screen.Screen)screen).onFilesDropped(List.of(dir.resolve("tone.wav"),dir.resolve("next.wav")));
        """)
    (tmp/'Concert.java').write_text(source, 'utf8')
    args = ['-cp', cp, '-encoding', 'UTF-8', '-proc:none', '-d', 'qa', 'Concert.java']
    (tmp/'qa.args').write_text('\n'.join('"'+a.replace('\\','/')+'"' for a in args), 'utf8')
    subprocess.run([jdk/'javac.exe','@qa.args'],cwd=tmp, check=True)
    with zipfile.ZipFile(tmp/'qa.jar','w') as z:
        z.writestr('fabric.mod.json',json.dumps(dict(schemaVersion=1,id='qa_concert',version='1',
                   environment='client',entrypoints={'client':['qa.stagelink.Concert']})))
        for f in (tmp/'qa').rglob('*.class'):
            z.write(f, f.relative_to(tmp/'qa').as_posix())
    jar = tmp/'qa.jar'
    if not modern:
        cache = Path(os.environ['GRADLE_USER_HOME'])/'caches'
        repo = cache/'modules-2/files-2.1'
        tr = [next((repo/'net.fabricmc/tiny-remapper/0.10.4').rglob('*.jar')),
              next((repo/'net.fabricmc/mapping-io').rglob('mapping-io-*.jar'))]
        tr += [Path(p) for p in cp.split(';') if Path(p).name.startswith('asm')]
        maps = next((cache/'fabric-loom'/version).rglob('mappings.tiny'))
        subprocess.run([jdk/'java.exe','-cp',';'.join(map(str,tr)),'net.fabricmc.tinyremapper.Main',
                        jar,tmp/'mapped.jar',maps,'named','intermediary',
                        next(k for k in cp.split(';') if 'minecraft-merged-' in k)], cwd=tmp, check=True)
        jar = tmp/'mapped.jar'
    for role in roles:
        shutil.copyfile(jar,tmp/role/'mods/probe.jar')


def graphics(tmp, args, report):
    pack = args.shader.resolve()
    if pack.suffix.lower() != '.zip' or not pack.is_file() or not zipfile.is_zipfile(pack):
        raise ValueError('Select a local Iris shader pack zip')
    report['shader'] = pack.name
    report['graphics'] = [p.name for p in args.graphics_mod]
    # The actor and the close-up meter camera use identical shaders. Never copy an entire mods folder.
    for who in ('ac' if args.mics else 'b'):
        game = tmp/who
        for mod in args.graphics_mod:
            if mod.suffix.lower() != '.jar' or not mod.is_file():
                raise ValueError('Select the Iris/Sodium jars for the exact game version')
            shutil.copyfile(mod,game/'mods'/mod.name)
        (game/'shaderpacks').mkdir(exist_ok=True)
        shutil.copyfile(pack,game/'shaderpacks'/pack.name)
        (game/'config').mkdir(exist_ok=True)
        (game/'config/iris.properties').write_text('enableShaders=true\nshaderPack='+pack.name+'\n',encoding='utf8')


def concert(tmp, args):
    v = args.version
    if args.inband:
        f=tmp/'a/config/miningqwq/stagelink-server.properties'
        f.parent.mkdir(parents=True,exist_ok=True)
        f.write_text('allowInBandAssetRelay=true\nassetRelayHourlyMb=50\nassetRelayMaxSongMb=8\n'
                     'allowInBandVoiceRelay=true\nvoiceRelayHourlyMb=50\n', 'utf8')
    if args.gallery:
        (tmp/'gallery').touch()
    if args.swarm:
        (tmp/'swarm').touch()
    roles='abc' if args.mics or args.swarm else 'ab'
    jdk, report = run.prepare(args.mc.resolve(), v, tmp, None, roles)
    if args.gallery:
        report['gallery']=True
        camera=tmp/'a/game.args'
        camera.write_text(camera.read_text('utf8').replace('"800"\n"--height"\n"480"', '"1440"\n"--height"\n"900"'),'utf8')
    if args.shader:
        graphics(tmp,args,report)
    if args.inband: report['inband']=args.inband
    if args.mics:
        with zipfile.ZipFile(tmp/'a/mods'/report['jar']) as package:
            if 'com/example/stagelink/MicMeter.class' not in package.namelist():
                raise RuntimeError('Rebuild the public jar first. Missing live meter support.')
            for name in ['mic_stand','mic_mixer','mic_receiver','stage_microphone']:
                for lod in ('','far/'):
                    key = 'assets/miningqwq/field_meshes/'+lod+'block/'+name+'.json'
                    if key not in package.namelist():
                        raise RuntimeError('Rebuild the public jar first. Missing '+key)
    build_mod(tmp,v,args.cp.read_text('utf8').strip(),jdk,roles)
    save = tmp/'a/saves/probe'
    save.mkdir(parents=True)
    shutil.copyfile(args.fixture/'level.dat',save/'level.dat')
    if v == '26.3':
        shutil.copytree(args.fixture/'data/minecraft',save/'data/minecraft')
    with socket.socket() as listener:
        listener.bind(('127.0.0.1',0))
        port = listener.getsockname()[1]
    data = (tmp/'tone.wav').read_bytes()
    # A different valid 24-second waveform.
    (tmp/'next.wav').write_bytes(data[:44]+bytes(192000)+data[44+192000:])
    hashes = [hashlib.sha256((tmp/n).read_bytes()).hexdigest() for n in ['tone.wav','next.wav']]
    outputs = [tmp/'b/audio_cache/stagelink'/(h+'.wav') for h in hashes]
    if not args.film and not args.mics and not args.lights and shutil.which("ffmpeg"):
        for ext in ['mp3','ogg','aac','m4a','flac']:
            subprocess.run(['ffmpeg','-loglevel','error','-i',tmp/'tone.wav','-t','1',tmp/('sample.'+ext)], check=True)
    if args.film:
        report['source']=args.source
        if args.reconnect:
            (tmp/'reconnect').touch()
        report['relay']=bool(args.relay)
        report['turn']=bool(args.turn)
        subprocess.run(['ffmpeg','-hide_banner','-loglevel','error','-f','lavfi','-i','testsrc2=size=960x540:rate=30:duration=46',
            '-f','lavfi','-i','aevalsrc=0.12*sin(2*PI*370*t)|0.1*sin(2*PI*740*t):s=48000:d=46',
            '-c:v','libvpx','-deadline','realtime','-cpu-used','6','-b:v','1300k','-c:a','libopus','-b:a','96k',tmp/'test.webm'],check=True)
    browser = None
    proc = []
    def launch(role):
        game = tmp/role
        quick = ['--quickPlaySingleplayer','probe'] if role=='a' else ['--quickPlayMultiplayer','127.0.0.1:'+str(port)]
        with (args.out/(v+'-'+role+'.log')).open('wb') as log:
            proc.append(subprocess.Popen([jdk/'java.exe','-Dprobe.port='+str(port),
                '-Dprobe.first=sl-'+hashes[0],'-Dprobe.second=sl-'+hashes[1],
                '-Dprobe.inband='+(args.inband or ''),'-Dprobe.storage='+(args.storage or ''),'-Dprobe.turn='+str(bool(args.turn)).lower(),'-Dprobe.relay='+str(bool(args.relay)).lower(),'-Dprobe.show='+str(args.source=='show').lower(),'-Dprobe.mics='+str(args.mics).lower(),'-Dprobe.film='+str(args.film).lower(),'-Dprobe.lights='+str(args.lights).lower(),'@game.args',*quick],cwd=game,stdout=log,stderr=subprocess.STDOUT,creationflags=subprocess.CREATE_NO_WINDOW,
                env={**os.environ,'APPDATA':str(game/'appdata'),'LOCALAPPDATA':str(game/'appdata/Local')}))
    def wait(name, test=None, timeout=110):
        print(v, name, flush=True)
        until = time.monotonic()+timeout
        while time.monotonic()<until:
            if (test() if test else (tmp/name).exists()):
                return
            if browser is not None and browser.poll() not in (None,0):
                raise RuntimeError('Screening page failed: '+name)
            if any(p.poll() is not None for p in proc):
                raise RuntimeError('Client terminated: '+name)
            time.sleep(.25)
        raise TimeoutError(name)
    def starts(role):
        log = (args.out/(v+'-'+role+'.log')).read_text('utf8',errors='replace')
        return [line.split('seekBaseMs=')[1].split()[0] for line in log.splitlines() if 'seekBaseMs=' in line and '主时钟开播' in line]
    try:
        launch('a')
        wait('ready')
        launch('b')
        if args.swarm:
            wait('declined')
            launch('c')
            wait('declinedC')
        if args.film:
            wait('guest')
            if args.turn:
                for step in ['turna','turnb']:
                    wait(step)
                    report[step]=True
            wait('hostReady')
            with (args.out/(v+'-operator.log')).open('wb') as log:
                browser=subprocess.Popen(['node',HERE/'screening.cjs',tmp,args.out/(v+'-host.png'),args.source],
                    stdout=log,stderr=subprocess.STDOUT,creationflags=subprocess.CREATE_NO_WINDOW)
            score=['program','scoreMusic','audiencePlaying','seekMix','audienceSeek','videoSeek','audienceRewind',
                   'videoRewind','videoContinue','showDone'] if args.source=='show' else []
            repair = ['offerLost','recovery'] if args.reconnect else []
            restart = ['renewed','restoredIce'] if args.reconnect else []
            for step in ['live','consent',*repair,'projected',*restart,'soundOnly','resumed','audioSeat',*score,'pageDone','restored','cleanWorld']:
                wait(step,timeout=30)
                report[step]=True
            return
        if args.mics:
            wait('joinedb')
            launch('c')
            wait('joinedc')
            for step in ['shortcuta','shortcutb','granta','grantb','speech','noLoop','spotB','meterLive','duet','spotA','muted','unmuted','singing','noDuck','restoredDuck','sendingLamp','revokeda','revokedb','musicOnly']:
                wait(step,timeout=35)
                report[step]=True
            return
        wait('guest' if args.lights else 'declined')
        if args.lights:
            for step in ['dark','restored','white','release','stored','altered','fade','recall','remote','liveBand','view','deleted']:
                wait(step,timeout=30)
                report[step] = True
            time.sleep(.6)
            return
        if args.storage:
            if args.storage=='wizard':
                wait('wizard')
                report['wizard']=True
            wait('probeStorage',timeout=30)
            report['probeStorage']=True
            wait('uploaded',timeout=35)
            report['storage']=args.storage
            report['ownerSharingOff']=args.storage!='corrupt'
        wait('playing',timeout=45)
        wait('host audio',lambda: bool(starts('a')),25)
        time.sleep(2)
        assert not any(p.exists() for p in outputs)
        report['declinedClean'] = True
        (tmp/'accept').touch()
        wait('opted-in')
        if args.storage=='revoke':
            wait('cancelled',timeout=10)
            time.sleep(.60)
            assert not any(p.exists() for p in outputs)
            (tmp/'restart').touch()
            report['revokedBeforeCommit']=True
        wait('download and prefetch',lambda: all(p.exists() for p in outputs),40)
        if args.storage and args.storage!='corrupt':
            wait('cloudOnly',timeout=8)
            report['cloudOnly']=True
        report['exact'] = all(hashlib.sha256(f.read_bytes()).hexdigest()==h for f,h in zip(outputs,hashes))
        assert report['exact']
        wait('listener audio',lambda: bool(starts('b')),10)
        report['prefetchBeforeAdvance'] = len(starts('a'))==1
        assert report['prefetchBeforeAdvance']
        time.sleep(2)
        for role in 'ab':
            text = (args.out/(v+'-'+role+'.log')).read_text('utf8',errors='replace')
            points = [list(map(int,line.split('progress ')[1].split())) for line in text.splitlines() if '[SL-QA] progress ' in line]
            if role == 'a':
                report['route'] = next((line.split('分享完成 · ')[1] for line in text.splitlines()
                        if '分享完成 · ' in line), 'pending')
                report['formatMs'] = [line.split('[SL-QA] format ')[1] for line in text.splitlines() if '[SL-QA] format ' in line]
            report[role+'Anchor'] = [t-p for t,p in points[-12:] if p > 0]
        import statistics
        if args.inband:
            assert report['route']=='游戏中转'
        if args.storage and args.storage!='corrupt':
            report['route']='云端曲库'
        report['estimatedSkewMs'] = abs(statistics.median(report['aAnchor']) - statistics.median(report['bAnchor']))
        del report['aAnchor'], report['bAnchor']
        if args.swarm:
            later=[tmp/'c/audio_cache/stagelink'/(h+'.wav') for h in hashes]
            assert not any(f.exists() for f in later)
            (tmp/'stepDown').touch()
            wait('ownerOff')
            time.sleep(.35)
            (tmp/'acceptC').touch()
            wait('opted-inC')
            wait('listener reshares',lambda: all(f.exists() for f in later),35)
            wait('third client audio',lambda: bool(starts('c')),12)
            assert all(hashlib.sha256(f.read_bytes()).hexdigest()==h for f,h in zip(later,hashes))
            assert not list(later[0].parent.glob('*.part'))
            report['sharedFromCache']=True
            report['thirdStarts']=starts('c')
        (tmp/'revoke').touch()
        wait('revoked')
        (tmp/'replay').touch()
        wait('replayed')
        wait('cached playback',lambda: len(starts('b'))>=2 and len(starts('a'))>=2,12)
        time.sleep(1)
        report['ownerStarts'] = starts('a')
        report['guestStarts'] = starts('b')
        if args.storage:
            report['requests']=dict(args.requests)
        report['noPart'] = not list(outputs[0].parent.glob('*.part'))
        assert report['noPart']
    finally:
        (tmp/'stop').touch()
        if browser is not None:
            try:
                browser.wait(10)
            except subprocess.TimeoutExpired:
                browser.kill()
                browser.wait()
            report['browserExit']=browser.returncode
        for p in proc:
            try:
                p.wait(20)
            except subprocess.TimeoutExpired:
                p.kill()
                p.wait()
        screenshot = tmp/'a/screenshots/discovery.png'
        if screenshot.exists():
            shutil.copyfile(screenshot,args.out/'discovery.png')
        if args.film or args.lights or args.mics or args.storage=='wizard':
            for shot in tmp.glob('*/screenshots/*.png'):
                shutil.copyfile(shot,args.out/(v+'-'+shot.name))
        if args.shader:
            active=[]
            for who in ('ac' if args.mics else 'b'):
                game_log=args.out/(v+'-'+who+'.log')
                lines=game_log.read_text('utf8',errors='replace').splitlines() if game_log.exists() else []
                if any(args.shader.name in line and 'using shaderpack' in line.lower() for line in lines) and not any(
                        token in line.lower() for line in lines for token in ['failed to load shaderpack',
                        'failed to compile shader','error compiling','disabling shaders']):
                    active.append(who)
            report['irisActive']=''.join(active)
        report['exit'] = [p.returncode for p in proc]
        print(report, flush=True)
        (args.out/(v+'.json')).write_text(json.dumps(report,indent=2)+'\n','utf8')
        if args.film and report.get('cleanWorld'):
            assert report['exit']==[0,0] and report['browserExit']==0
            from wall import verify
            report['colourSamples']=verify(args.out,v)
            (args.out/(v+'.json')).write_text(json.dumps(report,indent=2)+'\n','utf8')
    if args.gallery and not args.shader:
        from wall import transmitter
        report['transmitterPixels']=transmitter(args.out,v)
        (args.out/(v+'.json')).write_text(json.dumps(report,indent=2)+'\n','utf8')
    if args.shader:
        assert report['irisActive']==('ac' if args.mics else 'b')
    assert report['exit']==[0]*len(roles)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--mc',type=Path,default=Path('C:/.minecraft'))
    parser.add_argument('--out',required=True,type=Path)
    parser.add_argument('--fixture',required=True,type=Path)
    parser.add_argument('--cp',required=True,type=Path)
    parser.add_argument('--version',required=True,choices=run.PROFILES)
    mode=parser.add_mutually_exclusive_group()
    parser.add_argument('--inband',choices=['only','fallback'])
    parser.add_argument('--storage',choices=['signed','public','corrupt','revoke','wizard'])
    parser.add_argument('--turn',type=Path,help='Temporary Pion TURN test fixture')
    parser.add_argument('--relay',type=Path,help='Run a temporary loopback-only MediaMTX binary (v1.22.1)')
    parser.add_argument('--source', choices=['file','tab','show'],default='file')
    parser.add_argument('--gallery',action='store_true',help='Compare microphone and speaker hardware at 1440x900 without artificial fill')
    parser.add_argument('--shader',type=Path,help='Local Iris shader pack .zip for the camera(s)')
    parser.add_argument('--graphics-mod',action='append',type=Path,default=[],help='Explicit version-specific Iris or Sodium .jar')
    parser.add_argument('--reconnect',action='store_true',help='Lose an offer, then restart ICE on the same seat')
    mode.add_argument('--film', action='store_true')
    mode.add_argument('--lights', action='store_true')
    mode.add_argument('--mics', action='store_true')
    mode.add_argument('--swarm',action='store_true',help='Only the second client may seed both tracks for the third')
    args = parser.parse_args()
    if args.gallery and not args.mics:
        parser.error('Use --gallery with --mics')
    if (args.shader or args.graphics_mod) and not ((args.mics or args.lights or args.film) and args.shader and args.graphics_mod):
        parser.error('Use --shader and --graphics-mod with --mics, --film or --lights')
    if args.reconnect and (not args.film or args.source!='file' or args.relay):
        parser.error('--reconnect requires a direct --film --source file session')
    if args.swarm and (args.turn or args.inband or args.storage or args.relay):
        parser.error('--swarm needs the direct, offline fixture')
    if args.inband and (args.turn or args.storage or args.film or args.lights or args.relay):
        parser.error('Use --inband with music or --mics only')
    args.out.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(prefix='stage-concert-',ignore_cleanup_errors=True) as directory:
        if args.storage:
            if args.turn or args.relay or args.film or args.lights or args.mics:
                parser.error('Use --storage separately with the music fixture')
            from storage import storage_fixture
            with storage_fixture(Path(directory),args.storage) as counts:
                args.requests=counts
                concert(Path(directory),args)
        elif args.turn:
            if args.relay:
                parser.error('Use --turn and --relay separately')
            from local_relay import local_turn
            with local_turn(args.turn,Path(directory)):
                concert(Path(directory),args)
        elif args.relay:
            if not args.film:
                parser.error('--relay requires --film')
            from local_relay import local_relay
            log = args.out / (args.version+'-relay.log')
            with local_relay(args.relay,Path(directory),log):
                concert(Path(directory),args)
            traffic = log.read_text('utf8')
            assert traffic.count('is publishing to path') == 1, 'expected one upstream for the room'
            assert traffic.count('is reading from path') >= 5, 'viewer tracks missing'
        else:
            concert(Path(directory),args)
