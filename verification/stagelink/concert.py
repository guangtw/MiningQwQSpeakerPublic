"""End-to-end test. Only run on disposable, offline test-world fixtures."""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
import zipfile
import run

HERE = Path(__file__).resolve().parent


def relay_drained(log):
    """Require every local WebRTC session to close while the clients and relay still run."""
    text = log.read_text('utf8', errors='replace')
    created = set(re.findall(r'\[session ([0-9a-f]+)\] created by ',text))
    closed = set(re.findall(r'\[session ([0-9a-f]+)\] closed:',text))
    return len(created) >= 6 and created == closed


def receiver_samples(lines):
    """Milliseconds since the corresponding video setRemoteDescription call, or -1 if unavailable."""
    keys=('generation','trackMs','iceMs','connectedMs','unmuteMs','receiveMs','decodingMs',
          'presentationMs','callbackMs','framesReceived','framesDecoded','framesDropped',
          'totalJitterBufferMs','emittedFrames','pli','nack')
    return [dict(zip(keys,map(int,match[1].split(',')),strict=True)) for match in
            re.finditer(r'\[FILM-RTP\] ([1-9][0-9]?(?:,-?[0-9]{1,6}){15})\r?$',lines,re.MULTILINE)]


def audio_setup_samples(lines):
    keys=('generation','audioAnswerMs','contextStartMs','contextCreateMs','silentOutput','longestTaskMs')
    return [dict(zip(keys,map(int,m.group(1).split(',')))) for m in
            re.finditer(r'\[FILM-AUDIO-SETUP\] ([1-9][0-9]?(?:,-?[0-9]{1,6}){3},(?:-1|0|1),-?[0-9]{1,6})\r?$',lines,re.MULTILINE)]


def build_mod(tmp, version, cp, jdk, roles='ab', *, console=False, bank=False, account=False, clock=False, stall=False):
    source = (HERE/'Concert.java.in').read_text('utf8')
    modern = version == '26.3'
    opening = '\n'.join((HERE/(part+'.java.in')).read_text('utf8') for part in ('Opening','OpeningDecoder'))
    if modern:
        opening = opening.replace('// OPTIONAL_GL_SAMPLING', 'sample(c,film,b,now);')
        opening += (HERE/'OpeningGPU.java.in').read_text('utf8')
    else:
        source = source.replace('package qa.stagelink;', 'package qa.stagelink;\nimport static org.lwjgl.opengl.GL30.*;')
        opening = opening.replace('// OPTIONAL_GL_SAMPLING', 'sample(c,film,b,now);')
        opening += (HERE/'OpeningGL.java.in').read_text('utf8')
    hook = '    void tick(MinecraftClient c) {'
    parts = [(HERE/(name+'.java.in')).read_text('utf8') for name in ('Mics','Film','Show','Services')]
    if clock:
        parts.append((HERE/'ProgrammeClock.java.in').read_text('utf8'))
        source=source.replace('// OPTIONAL_PROGRAMME_CLOCK','checkProgrammeClock(c,session);')
    if stall:
        parts.append((HERE/'RelayStall.java.in').read_text('utf8'))
        source=source.replace('// OPTIONAL_RELAY_STALL','if (owner) installRelayStall();')
    event='level.LevelRenderEvents.COLLECT_SUBMITS' if modern else 'WorldRenderEvents.START'
    tick='ClientTickEvents.END_CLIENT_TICK.register(this::tick);'
    render='net.fabricmc.fabric.api.client.rendering.v1.'+event
    if bank:
        source=source.replace(tick,tick+' '+render+'.register(context -> frame());')
    else:
        source=source.replace(tick,tick+' if (!owner && Boolean.getBoolean("probe.film")) '+
                              render+'.register(context -> worldRender());')
    if console or bank:
        parts.append((HERE/('Console.java.in' if console else 'Bank.java.in')).read_text('utf8'))
        if account:
            parts[-1]=parts[-1].replace('// OPTIONAL_ACCOUNT_CONSENT',
                    'if (!accountConsent(c,screen,x,y,end,compact)) return;')
            parts.append((HERE/'AccountConsent.java.in').read_text('utf8'))
        source=source.replace('        if (Boolean.getBoolean("probe.turn")) {','''        if (owner) {
            try { RUN_MODE(c); } catch(Exception error) { throw new RuntimeException(error); }
            return;
        }
        if (Boolean.getBoolean("probe.turn")) {'''.replace('RUN_MODE','console' if console else 'bank'))
    source = source.replace(hook, '\n'.join([*parts, opening, hook]))
    if modern:
        source=source.replace('// OPTIONAL_SHOT_OBSERVATION','observeCapture(c,b);')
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
    compile_probe(tmp, version, cp, jdk, roles, 'Concert', source)


def compile_probe(tmp, version, cp, jdk, roles, name, source):
    (tmp/(name+'.java')).write_text(source, 'utf8')
    args = ['-cp', cp, '-encoding', 'UTF-8', '-proc:none', '-d', 'qa', name+'.java']
    (tmp/'qa.args').write_text('\n'.join('"'+a.replace('\\','/')+'"' for a in args), 'utf8')
    subprocess.run([run.java_tool(jdk,'javac'),'@qa.args'],cwd=tmp, check=True)
    with zipfile.ZipFile(tmp/'qa.jar','w') as z:
        z.writestr('fabric.mod.json',json.dumps(dict(schemaVersion=1,id='qa_concert',version='1',
                   environment='client',entrypoints={'client':['qa.stagelink.'+name]})))
        for f in (tmp/'qa').rglob('*.class'):
            z.write(f, f.relative_to(tmp/'qa').as_posix())
    jar = tmp/'qa.jar'
    if version != '26.3':
        cache = Path(os.environ['GRADLE_USER_HOME'])/'caches'
        repo = cache/'modules-2/files-2.1'
        tr = [next((repo/'net.fabricmc/tiny-remapper/0.10.4').rglob('*.jar')),
              next((repo/'net.fabricmc/mapping-io/0.6.1').rglob('mapping-io-0.6.1.jar'))]
        tr += [Path(p) for p in cp.split(os.pathsep) if Path(p).name.startswith('asm')]
        maps = next((cache/'fabric-loom'/version).rglob('mappings.tiny'))
        subprocess.run([run.java_tool(jdk,'java'),'-cp',os.pathsep.join(map(str,tr)),'net.fabricmc.tinyremapper.Main',
                        jar,tmp/'mapped.jar',maps,'named','intermediary',
                        next(k for k in cp.split(os.pathsep) if 'minecraft-merged-' in k)], cwd=tmp, check=True)
        jar = tmp/'mapped.jar'
    for role in roles:
        shutil.copyfile(jar,tmp/role/'mods/probe.jar')


def camera_roles(args):
    return 'a' if args.lamp_bank else 'ac' if args.mics else 'b'


def graphics(tmp, args, report):
    pack = args.shader.resolve() if args.shader else None
    if pack and (pack.suffix.lower() != '.zip' or not pack.is_file() or not zipfile.is_zipfile(pack)):
        raise ValueError('Select a local Iris shader pack zip')
    if pack:
        report['shader'] = pack.name
    elif len(args.graphics_mod)!=1:
        raise ValueError('Use only Sodium for the no-shader graphics check')
    report['graphics'] = [p.name for p in args.graphics_mod]
    # The actor and the close-up meter camera use identical shaders. Never copy an entire mods folder.
    for who in camera_roles(args):
        game = tmp/who
        for mod in args.graphics_mod:
            if mod.suffix.lower() != '.jar' or not mod.is_file():
                raise ValueError('Select the Iris/Sodium jars for the exact game version')
            if not pack:
                with zipfile.ZipFile(mod) as archive:
                    if json.loads(archive.read('fabric.mod.json'))['id']!='sodium':
                        raise ValueError('Expected Sodium without a shader pack')
            shutil.copyfile(mod,game/'mods'/mod.name)
        if not pack:
            continue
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
    roles='a' if args.console or args.lamp_bank else 'abc' if args.mics or args.swarm else 'ab'
    jdk, report = run.prepare(args.mc.resolve(), v, tmp, args.jar, roles)
    report['clientC1Requested'] = args.client_c1
    report['clients'] = len(roles)
    if args.lamp_bank:
        import bank
        bank.prepare(tmp/'a')
        report['lampBank']=dict(lamps=args.lamp_bank,warmupSeconds=3,
                                callback='COLLECT_SUBMITS' if v=='26.3' else 'START')
    if args.console:
        report['console'] = args.console
        size,scale=args.console.split('@')
        width,height=size.split('x')
        game=tmp/'a'
        camera=game/'game.args'
        settings=camera.read_text('utf8').replace('"800"\n"--height"\n"480"', f'"{width}"\n"--height"\n"{height}"')
        camera.write_text(settings,'utf8')
        with (game/'options.txt').open('a',encoding='utf8') as out:
            out.write('guiScale:'+scale+'\nlang:zh_cn\n')
    if args.gallery:
        report['gallery']=True
        camera=tmp/'a/game.args'
        camera.write_text(camera.read_text('utf8').replace('"800"\n"--height"\n"480"', '"1440"\n"--height"\n"900"'),'utf8')
    if args.graphics_mod:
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
    build_mod(tmp,v,args.cp.read_text('utf8').strip(),jdk,roles,console=bool(args.console),
              bank=bool(args.lamp_bank),account=args.check_sharing,clock=args.check_clock,stall=args.stall_relay)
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
    if not args.console and not args.lamp_bank and not args.film and not args.mics and not args.lights and shutil.which("ffmpeg"):
        for ext in ['mp3','ogg','aac','m4a','flac']:
            subprocess.run(['ffmpeg','-loglevel','error','-i',tmp/'tone.wav','-t','1',tmp/('sample.'+ext)], check=True)
    if args.film:
        report['source']=args.source
        if args.reconnect:
            (tmp/'reconnect').touch()
        if args.revoke_relay:
            (tmp/'revokeRelay').touch()
        report['relay']=bool(args.relay)
        report['turn']=bool(args.turn)
        from media import clip
        report['clipSha256']=clip(tmp/'test.webm', cache=args.clip_cache)
    browser = None
    proc = []
    def launch(role):
        game = tmp/role
        quick = ['--quickPlaySingleplayer','probe'] if role=='a' else ['--quickPlayMultiplayer','127.0.0.1:'+str(port)]
        with (args.out/(v+'-'+role+'.log')).open('wb') as log:
            compilation = ['-XX:TieredStopAtLevel=1'] if args.client_c1 else []
            proc.append(subprocess.Popen([run.java_tool(jdk,'java'),*compilation,'-Dprobe.port='+str(port),
                '-Dprobe.lamps='+str(args.lamp_bank or 0),
                '-Dprobe.paint='+str(args.observe_paint).lower(),
                '-Dprobe.sample='+str(args.sample_pixels).lower(),'-Dprobe.first=sl-'+hashes[0],'-Dprobe.second=sl-'+hashes[1],
                '-Dprobe.inband='+(args.inband or ''),'-Dprobe.storage='+(args.storage or ''),'-Dprobe.turn='+str(bool(args.turn)).lower(),'-Dprobe.relay='+str(bool(args.relay)).lower(),'-Dprobe.show='+str(args.source=='show').lower(),'-Dprobe.mics='+str(args.mics).lower(),'-Dprobe.film='+str(args.film).lower(),'-Dprobe.lights='+str(args.lights).lower(),'@game.args',*quick],cwd=game,stdout=log,stderr=subprocess.STDOUT,creationflags=run.NO_WINDOW,
                env=run.client_environment(game)))
    def wait(name, test=None, timeout=110):
        print(v, name, flush=True)
        report['waitingFor']=name
        until = time.monotonic()+timeout
        while time.monotonic()<until:
            if (test() if test else (tmp/name).exists()):
                report.pop('waitingFor',None)
                return
            if args.console and (tmp/'uiFailed').exists():
                raise AssertionError('Console input failed: '+name)
            if browser is not None and browser.poll() not in (None,0):
                raise RuntimeError('Screening page failed: '+name)
            if any(p.poll() is not None for p in proc):
                raise RuntimeError('Client terminated: '+name)
            time.sleep(.25)
        raise TimeoutError(name)
    def starts(role):
        log = (args.out/(v+'-'+role+'.log')).read_text('utf8',errors='replace')
        return [line.split('seekBaseMs=')[1].split()[0] for line in log.splitlines() if 'seekBaseMs=' in line and '主时钟开播' in line]
    def edit_clock(index):
        name = f'clock-{index}'
        (tmp/(name+'-bind')).touch()
        for side in 'ab':
            wait(name+'-bound-'+side,timeout=10)
        (tmp/(name+'-edit')).touch()
        for side in 'ab':
            wait(name+'-applied-'+side,timeout=10)
        for side in 'ab':
            assert len(starts(side))==index+1, 'Editing an active speaker restarted the decoder'
        report[name] = dict(delayMs=(37,61)[index], channel=('LEFT','RIGHT')[index], decodersKept=2)
    def exercise():
        nonlocal browser
        launch('a')
        if args.lamp_bank:
            bank.run(tmp,wait,report)
            return
        if args.console:
            steps=['consoleOpen','keyboard','modal','editAfterStop','scoreReady','dragStart','dragCommit',
                   'protectedDrop','cancelDrag','protectedDelete']
            if args.check_sharing:
                steps+=['cancelSharing','voluntaryReply','withdrawSharing']
            for step in steps+['uiDone']:
                wait(step,timeout=110 if step=='consoleOpen' else 25)
                report[step]=True
            return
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
                    stdout=log,stderr=subprocess.STDOUT,creationflags=run.NO_WINDOW)
            score=['program','scoreMusic','audiencePlaying','seekMix','audienceSeek','videoSeek','audienceRewind',
                   'videoRewind','videoContinue','showDone'] if args.source=='show' else []
            repair = ['offerLost','recovery'] if args.reconnect else []
            restart = ['renewed','restoredIce'] if args.reconnect else []
            revoke = ['removingRelay','removedRelay','relayRevoked'] if args.revoke_relay else []
            for step in ['live','consent',*repair,'projected',*restart,'soundOnly','resumed','audioSeat',
                         *score,*revoke,'pageDone','restored','cleanWorld']:
                wait(step,timeout=30)
                report[step]=True
            if args.revoke_relay:
                wait('relayDrained',lambda:relay_drained(args.out/(v+'-relay.log')),timeout=8)
                config=tmp/'a/config/miningqwq/stagelink-server.properties'
                assert 'relay.' not in config.read_text('utf8'), 'local relay settings were retained'
                report['relayDrained']=True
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
        if args.repair_cache:
            # A previous session left one truncated file and one valid WAV
            # with the wrong body. Both names match the currently advertised URIs.
            outputs[0].parent.mkdir(parents=True,exist_ok=True)
            outputs[0].write_bytes(b'RIFF')
            outputs[1].write_bytes(data)
            assert all(hashlib.sha256(f.read_bytes()).hexdigest()!=h for f,h in zip(outputs,hashes))
        (tmp/'accept').touch()
        wait('opted-in')
        if args.storage=='revoke':
            wait('cancelled',timeout=10)
            time.sleep(.60)
            assert not any(p.exists() for p in outputs)
            (tmp/'restart').touch()
            report['revokedBeforeCommit']=True
        if args.repair_cache:
            def repaired():
                try:
                    return all(hashlib.sha256(f.read_bytes()).hexdigest()==h for f,h in zip(outputs,hashes))
                except FileNotFoundError:
                    return False
            wait('replace corrupt current and next',repaired,40)
            report['cacheRepaired']=True
        else:
            wait('download and prefetch',lambda: all(p.exists() for p in outputs),40)
        if args.storage and args.storage!='corrupt':
            wait('cloudOnly',timeout=8)
            report['cloudOnly']=True
        report['exact'] = all(hashlib.sha256(f.read_bytes()).hexdigest()==h for f,h in zip(outputs,hashes))
        assert report['exact']
        if args.stall_relay:
            # The pause must actually bunch more than a second's worth of
            # fragments. Re-downloading from scratch is not a successful run.
            delayed=tmp/'relay-stall'
            assert delayed.is_file(), 'relay did not reach the two-transfer stall'
            elapsed,burst,kept=map(int,delayed.read_text('ascii').split())
            report['serverStallMs']=elapsed
            report['relayWindowArrivals']=burst
            report['retainedTransfers']=kept
            assert elapsed>=650 and burst>48 and kept==2, 'stall did not keep both original transfers'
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
        if args.check_clock:
            edit_clock(0)
        (tmp/'revoke').touch()
        wait('revoked')
        (tmp/'replay').touch()
        wait('replayed')
        wait('cached playback',lambda: len(starts('b'))>=2 and len(starts('a'))>=2,12)
        if args.check_clock:
            edit_clock(1)
        time.sleep(1)
        report['ownerStarts'] = starts('a')
        report['guestStarts'] = starts('b')
        if args.check_clock:
            for side in ['ownerStarts','guestStarts']:
                assert len(report[side]) == 2 and report[side][1] == '0', side+' skipped the cached attack'
        if args.storage:
            report['requests']=dict(args.requests)
        report['noPart'] = not list(outputs[0].parent.glob('*.part'))
        assert report['noPart']

    captured = set()
    try:
        exercise()
    except Exception as error:
        # Exception text may contain environment paths or an ephemeral URL.
        report['failureType']=type(error).__name__
        raise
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
        if args.console or args.lamp_bank or args.film or args.lights or args.mics or args.storage=='wizard':
            for shot in tmp.glob('*/screenshots/*.png'):
                shutil.copyfile(shot,args.out/(v+'-'+shot.name))
                captured.add(shot.name)
        if args.graphics_mod:
            active=[]
            sodium=[]
            for who in camera_roles(args):
                game_log=args.out/(v+'-'+who+'.log')
                lines=game_log.read_text('utf8',errors='replace').splitlines() if game_log.exists() else []
                if any(re.search(r'- sodium [0-9]',line) for line in lines):
                    sodium.append(who)
                if args.shader and any(args.shader.name in line and 'using shaderpack' in line.lower() for line in lines) and not any(
                        token in line.lower() for line in lines for token in ['failed to load shaderpack',
                        'failed to compile shader','error compiling','disabling shaders']):
                    active.append(who)
            report['irisActive']=''.join(active)
            report['sodiumLoaded']=''.join(sodium)
        report['exit'] = [p.returncode for p in proc]
        guest = args.out/(v+'-b.log')
        if args.film and len(proc)>=2 and guest.is_file():
            lines=guest.read_text('utf8',errors='replace')
            report['openingMs']={key:int(value) for key,value in
                                  re.findall(r'\[FILM-OPEN\] ([a-zA-Z]+)=([0-9]+)',lines)}
            resumed={key:int(value) for key,value in
                     re.findall(r'\[FILM-RESUME\] ([a-zA-Z]+)=([0-9]+)',lines)}
            if resumed:
                report['resumeFrames']=resumed.pop('renderCount',None)
                report['resumeMs']=resumed
            cadence=re.search(r'\[FILM-CADENCE\] (.+)',lines)
            if cadence:
                report['openingFrames']={k:int(n) for k,n in re.findall(r'([a-zA-Z]+)=(-?\d+)',cadence[1])}
            report['readback']=args.sample_pixels
            report['paintOnly']=args.observe_paint
            if args.sample_pixels:
                report['videoReceiver']=receiver_samples(lines)
                report['audioSetup']=audio_setup_samples(lines)
                checkpoints=['probeReady','firstSample','decodedBands','paintBands']
                checkpoints+=['liveBands','wallBands']
                if v!='26.3':
                    checkpoints.append('displayBands')
                else:
                    checkpoints+=['liveCaptureComplete','wallCaptureComplete']
                report['missingObservations']=[k for k in checkpoints if k not in report['openingMs']]
            elif args.observe_paint:
                report['missingObservations']=[k for k in ['paintBands'] if k not in report['openingMs']]
        if args.film:
            from wall import measure, SHOTS, fresh_rejoin
            names = [name for name in SHOTS if f'film-{name}.png' in captured]
            report['colourSamples']=measure(args.out,v,names)
            if args.relay:
                times=report.get('resumeMs',{})
                report['freshRejoin']=fresh_rejoin(times)
                report['rejoinWithin450ms']=report['freshRejoin'] and times['worldFrame']<=450
            if args.media_path:
                report['simulatedMediaPath']=args.test_link.report()
        # Also persist partial results and failed colour counts. Never reuse a previous PNG.
        report['verified']=False
        report_file=args.out/(v+'.json')
        report_file.write_text(json.dumps(report,indent=2)+'\n','utf8')
    assert report['exit']==[0]*len(roles), report['exit']
    if args.lamp_bank:
        bank.check(args.out,v,report)
    if args.console:
        from PIL import Image
        expected={f'ui-{name}.png' for name in ('input','queue','timeline','drag','moved','conflict',
                                                'confirm','lights','mix','network')}
        if args.check_sharing:
            expected.update({'ui-sources.png','ui-consent.png','ui-sharing.png'})
            log=(args.out/(v+'-a.log')).read_text('utf8',errors='replace')
            if any(marker in log for marker in ['mq-offline-consent-marker','offline-test-only-no-account']):
                raise AssertionError('account fixture appeared in logs')
            report['accountDiagnosticsClean']=True
        assert expected <= captured, sorted(expected-captured)
        size=tuple(int(n) for n in args.console.split('@')[0].split('x'))
        for name in sorted(expected):
            with Image.open(args.out/(v+'-'+name)) as shot:
                assert shot.size==size,(name, shot.size, size)
        report['screenshots']=sorted(expected)
    if args.film:
        from wall import verify_samples
        if args.media_path:
            report['simulatedMediaPath']=args.test_link.verify()
        assert report['cleanWorld'] and report['browserExit']==0, 'screening failed to shut down'
        verify_samples(report['colourSamples'])
        if args.sample_pixels or args.observe_paint:
            assert not report['missingObservations'], report['missingObservations']
        if args.relay:
            traffic=(args.out/(v+'-relay.log')).read_text('utf8')
            report['upstreams']=traffic.count('is publishing to path')
            report['subscriptions']=traffic.count('is reading from path')
            assert report['upstreams']==1, 'expected one upstream for the room'
            assert report['subscriptions']>=5, 'viewer tracks missing'
            assert report['freshRejoin'], 'new WHEP picture did not reach the renderer by the resume shot'
    if args.gallery and not args.shader:
        from wall import transmitter
        assert {'hand-live.png', 'hand-off.png'} <= captured
        report['transmitterPixels']=transmitter(args.out,v)
    if args.shader:
        assert report['irisActive']==camera_roles(args)
    elif args.graphics_mod:
        assert report['sodiumLoaded']==camera_roles(args)
    report['verified']=True
    report_file.write_text(json.dumps(report,indent=2)+'\n','utf8')
    print(report, flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--mc',type=Path,default=run.DEFAULT_MC)
    parser.add_argument('--out',required=True,type=Path)
    parser.add_argument('--fixture',required=True,type=Path)
    parser.add_argument('--jar',type=Path,help='Exact public jar to test (default: newest build)')
    parser.add_argument('--cp',required=True,type=Path)
    parser.add_argument('--version',required=True,choices=run.PROFILES)
    mode=parser.add_mutually_exclusive_group()
    parser.add_argument('--inband',choices=['only','fallback'])
    parser.add_argument('--stall-relay', action='store_true', help='Stall the isolated server for 650 ms during two game music transfers')
    parser.add_argument('--storage',choices=['signed','public','corrupt','revoke','wizard'])
    parser.add_argument('--turn',type=Path,help='Temporary Pion TURN test fixture')
    from media_path import PROFILES, media_path
    parser.add_argument('--media-path',choices=PROFILES,help='Delay/jitter or loss on the local MediaMTX UDP link')
    parser.add_argument('--relay',type=Path,help='Run a temporary loopback-only MediaMTX binary (v1.22.1)')
    parser.add_argument('--revoke-relay',action='store_true',help='Remove the test relay through StageSetup during a live screening')
    parser.add_argument('--source', choices=['file','tab','show'],default='file')
    parser.add_argument('--gallery',action='store_true',help='Compare microphone and speaker hardware at 1440x900 without artificial fill')
    parser.add_argument('--shader',type=Path,help='Local Iris shader pack .zip for the camera(s)')
    parser.add_argument('--graphics-mod',action='append',type=Path,default=[],help='Explicit version-specific Iris or Sodium .jar')
    parser.add_argument('--clip-cache',type=Path,help='Private, disposable directory for reusing the generated test clip')
    parser.add_argument('--sample-pixels',action='store_true',help='Probe synthetic viewer and CEF pixels, plus live and game textures. 1.21.x also checks delayed textures')
    parser.add_argument('--observe-paint',action='store_true',help='Only observe synthetic CEF paints, without JS instrumentation or GPU readback')
    parser.add_argument('--client-c1',action='store_true',help='Use C1-only HotSpot compilation for the game clients on constrained test machines. Record this separately.')
    parser.add_argument('--reconnect',action='store_true',help='Lose an offer, then restart ICE on the same seat')
    mode.add_argument('--film', action='store_true')
    mode.add_argument('--console',choices=['640x480@2','800x480@2','960x720@3','1280x720@2','1440x900@3','1920x1080@3'],
                      help='Single-client console input regression. Select window size and GUI scale.')
    parser.add_argument('--check-sharing',action='store_true',
                        help='Exercise the account opt-in and withdrawal using only a fake in-memory response.')
    mode.add_argument('--lights', action='store_true')
    mode.add_argument('--lamp-bank',type=int,choices=[16,64,128,256,512],
                      help='Single-client comparison of a fixed grid of dark and lit fixtures')
    mode.add_argument('--mics', action='store_true')
    mode.add_argument('--swarm',action='store_true',help='Only the second client may seed both tracks for the third')
    mode.add_argument('--repair-cache',action='store_true',help='Insert damaged current/next entries before the listener opts in')
    mode.add_argument('--check-clock',action='store_true',help='Verify cached cue zero and live cabinet edits on both clients')
    args = parser.parse_args()
    if not __debug__:
        parser.error('Run without -O. Verification requires assertions.')
    if args.check_sharing and not args.console:
        parser.error('--check-sharing requires --console')
    if (args.console or args.lamp_bank) and (args.turn or args.inband or args.storage or args.relay):
        parser.error('Console input and lamp-bank checks use a single local client')
    if args.revoke_relay and not (args.film and args.relay):
        parser.error('--revoke-relay requires --film and --relay')
    if args.sample_pixels and not args.film:
        parser.error('--sample-pixels requires --film')
    if args.observe_paint and (args.sample_pixels or not args.film):
        parser.error('--observe-paint requires --film without --sample-pixels')
    if args.gallery and not args.mics:
        parser.error('Use --gallery with --mics')
    if (args.shader or args.graphics_mod) and not ((args.mics or args.lights or args.film or args.lamp_bank) and args.graphics_mod):
        parser.error('Use --graphics-mod with --mics, --film, --lights or --lamp-bank, optionally with --shader')
    if args.reconnect and (not args.film or args.source!='file' or args.relay):
        parser.error('--reconnect requires a direct --film --source file session')
    if args.swarm and (args.turn or args.inband or args.storage or args.relay):
        parser.error('--swarm needs the direct, offline fixture')
    if args.repair_cache and (args.turn or args.inband or args.storage or args.relay):
        parser.error('--repair-cache runs with the direct music fixture')
    if args.inband and (args.turn or args.storage or args.film or args.lights or args.relay):
        parser.error('Use --inband with music or --mics only')
    if args.stall_relay and (args.inband!='only' or args.mics):
        parser.error('--stall-relay requires the music fixture with --inband only')
    if args.media_path and not args.relay:
        parser.error('--media-path requires --relay')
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
            with media_path(args.media_path) as link, local_relay(args.relay,Path(directory),log,link):
                args.test_link=link
                concert(Path(directory),args)
        else:
            concert(Path(directory),args)
