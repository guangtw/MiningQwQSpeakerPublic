"""Reuse one disposable world across three independent client processes of the same game version."""
import argparse
import gzip
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

import concert
import run


def source_for(version):
    source = (run.HERE/'SaveCycle.java.in').read_text('utf8')
    if version != '26.3':
        return source
    for original, adapted in [
            ('net.minecraft.util.math', 'net.minecraft.core'),
        ('net.minecraft.block.Block', 'net.minecraft.world.level.block.Block'),
            ('net.minecraft.server.world.ServerWorld', 'net.minecraft.server.level.ServerLevel'),
            ('MinecraftClient', 'Minecraft'), ('ServerWorld', 'ServerLevel'),
            ('c.getServer()', 'c.getSingleplayerServer()'), ('c.scheduleStop()', 'c.stop()'),
            ('getCommandManager().executeWithPrefix(s.getCommandSource()',
             'getCommands().performPrefixedCommand(s.createCommandSourceStack()'),
            ('s.getOverworld()', 's.overworld()'), ('s.saveAll(', 's.saveEverything(')]:
        source = source.replace(original, adapted)
    return source


def catalog_marker(world):
    # Examine the current managed library, never a backup or an operator's directory.
    options = [world/'data/miningqwq_music_library.dat', world/'data/miningqwq/music_library.dat']
    files = [p for p in options if p.is_file()]
    if len(files) != 1:
        raise AssertionError('Expected one live catalog')
    with gzip.open(files[0], 'rb') as stream:
        body = stream.read(8*1024*1024)
        if b'mq_old' not in body or b'https://stage.example/a.wav' not in body or stream.read(1):
            raise AssertionError('Unknown, missing or oversized catalog data')
    return b'mq-obsolete-test-link' in body


def inspect(log, index):
    lines = log.read_text('utf8', errors='replace')
    saved = re.findall(r'\[SaveSafety\] (saveAll|save) done flush=(\w+) force=(\w+) ok=(\w+) ms=(\d+)',lines)
    explicit = [int(ms) for method, flush, force, ok, ms in saved
                if (method,flush,force,ok)==('saveAll','true','true','true')]
    events = re.findall(r'\[SaveSafety\] world-save window (OPEN|CLOSE) \((\w+)\)',lines)
    stack = []
    for action, name in events:
        if action == 'OPEN':
            stack.append(name)
        elif not stack or stack.pop()!=name:
            raise AssertionError('Unbalanced save window')
    start = lines.find('[SaveSafety] shutdown ENTER')
    end = lines.find('[SaveSafety] shutdown EXIT',start)
    queue = re.search(r'\[SL-SAVE\] queue=(\d+),(\d+),(\d+)',lines)
    if not queue or f'[SL-SAVE] checked pass={index}' not in lines or '[SL-SAVE] failed' in lines:
        raise AssertionError(f'World assertions failed in pass {index}. Inspect the local log.')
    if lines.count('[SL-SAVE] terrain checked') != 1:
        raise AssertionError('Missing terrain check')
    if start<0 or end<=start or '[SaveSafety] save done flush=true' not in lines[start:end]:
        raise AssertionError('Missing integrated-server shutdown flush')
    if (not explicit or stack or ('CLOSE','shutdown') not in events or
            any(flush!='true' or ok!='true' for _,flush,_,ok,_ in saved)
            or re.search(r'\[SaveSafety\].*FAILED|Failed to save (?:chunk|level|data)',lines)):
        raise AssertionError('Save or shutdown safety check failed')
    return dict(queue=list(map(int,queue.groups())), forcedSaveMs=explicit, flushes=len(saved),
                windowsClosed=len(events)//2, shutdown=True, terrain=True)


def check(args, tmp):
    out=args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    summary=out/'persistence.json'
    if summary.exists():
        raise FileExistsError('Use a fresh output directory')
    report=dict(version=args.version,clientC1=args.client_c1,upgrade=bool(args.before),
                passes=[],verified=False)
    previous=None
    try:
        for index, phase in enumerate(('seed','upgrade','reopen')):
            root=tmp/phase
            root.mkdir()
            legacy=index==0 and args.before is not None
            jar=args.before if legacy else args.jar
            jdk, package=run.prepare(args.mc.resolve(),args.version,root,jar,'a')
            item=dict(phase=phase,jarSha256=package['jarSha256'])
            report['passes'].append(item)
            concert.compile_probe(root,args.version,args.cp.read_text('utf8').strip(),jdk,
                                  'a','SaveCycle',source_for(args.version))
            game=root/'a'
            save=game/'saves/probe'
            save.parent.mkdir(exist_ok=True)
            if previous is None:
                save.mkdir()
                shutil.copyfile(args.fixture/'level.dat',save/'level.dat')
                if args.version=='26.3':
                    shutil.copytree(args.fixture/'data/minecraft',save/'data/minecraft')
            else:
                # Both paths belong to this TemporaryDirectory, never to the supplied fixture.
                previous.rename(save)
            command=[run.java_tool(jdk,'java'),f'-Dprobe.pass={index}',
                     '-Dprobe.legacy='+str(legacy).lower(),'-XX:-CreateCoredumpOnCrash',
                     '-XX:ErrorFile='+str(out/'hs_err_pid%p.log')]
            if args.client_c1:
                command.append('-XX:TieredStopAtLevel=1')
            log=out/(phase+'.log')
            with log.open('xb') as stream:
                result=subprocess.run(command+['@game.args','--quickPlaySingleplayer','probe'],
                    cwd=game,env=run.client_environment(game),stdout=stream,stderr=subprocess.STDOUT,
                    creationflags=run.NO_WINDOW,timeout=300)
            item['exit']=result.returncode
            if result.returncode:
                raise AssertionError(f'Client failed in pass {phase}')
            item.update(inspect(log,index))
            item['catalogContainsTestLink']=catalog_marker(save)
            if item['catalogContainsTestLink']!=legacy:
                raise AssertionError('Unexpected temporary reference in stored catalog')
            if item['queue']!=report['passes'][0]['queue']:
                raise AssertionError('Queue entry IDs changed across reload')
            print(args.version,phase,'ok',flush=True)
            previous=save
        report['verified']=True
    finally:
        summary.write_text(json.dumps(report,indent=2)+'\n','utf8')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mc',type=Path,default=run.DEFAULT_MC)
    parser.add_argument('--version',required=True,choices=run.PROFILES)
    parser.add_argument('--cp',type=Path,required=True)
    parser.add_argument('--jar',type=Path,required=True)
    parser.add_argument('--fixture',type=Path,required=True,help='Disposable output of fixture.py')
    parser.add_argument('--before',type=Path,help='Optional same-edition 01f8b91 jar to seed the legacy fields')
    parser.add_argument('--out',type=Path,required=True)
    parser.add_argument('--client-c1',action='store_true')
    args=parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='stage-save-') as directory:
        check(args,Path(directory))
