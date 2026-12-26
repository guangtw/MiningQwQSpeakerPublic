"""Menu-only cancellation regression for the bundled Rinku/JCEF lifecycle."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile

import concert
import run


def source_for(version):
    source = (run.HERE/'Lifecycle.java.in').read_text('utf8')
    if version != '26.3':
        return source
    return (source.replace('gui.screen.TitleScreen', 'gui.screens.TitleScreen')
            .replace('MinecraftClient', 'Minecraft').replace('c.getOverlay()', 'c.gui.overlay()')
            .replace('c.currentScreen', 'c.gui.screen()').replace('c.scheduleStop()', 'c.stop()'))


def check(args, tmp):
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    jdk, report = run.prepare(args.mc.resolve(), args.version, tmp, args.jar, 'a')
    concert.compile_probe(tmp, args.version, args.cp.read_text('utf8').strip(), jdk,
                          'a', 'Lifecycle', source_for(args.version))
    game = tmp/'a'
    command = [run.java_tool(jdk, 'java'), '-Dprobe.count='+str(args.count), '-XX:-CreateCoredumpOnCrash',
               '-XX:ErrorFile='+str(out/'hs_err_pid%p.log')]
    if args.client_c1:
        command.append('-XX:TieredStopAtLevel=1')
    log = out/'lifecycle.log'
    with log.open('xb') as stream:
        result = subprocess.run(command+['@game.args'], cwd=game, env=run.client_environment(game),
                                stdout=stream, stderr=subprocess.STDOUT, creationflags=run.NO_WINDOW, timeout=210)
    report.update(exit=result.returncode, requested=args.count, clientC1=args.client_c1, verified=False)
    marker = re.search(r'\[SL-LIFETIME\] closed=(\d+) early=(\d+) pending=(\d+) signaled=(\d+)',
                       log.read_text('utf8', errors='replace'))
    if marker:
        report.update(zip(('closed','early','pending','signaled'), map(int, marker.groups())))
        report['verified'] = (result.returncode==0 and report['closed']==args.count and
                              report['early']>0 and report['pending']>0 and report['signaled']==0)
    (out/'lifecycle.json').write_text(json.dumps(report, indent=2)+'\n', 'utf8')
    print(json.dumps(report), flush=True)
    if not report['verified']:
        raise SystemExit('Browser cancellation failed. Keep client and JVM logs local.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mc', type=Path, default=run.DEFAULT_MC)
    parser.add_argument('--version', required=True, choices=run.PROFILES)
    parser.add_argument('--cp', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--jar', type=Path)
    parser.add_argument('--client-c1', action='store_true')
    parser.add_argument('--count', type=int, default=16)
    args = parser.parse_args()
    if not 2 <= args.count <= 64:
        parser.error('Choose a count from 2 through 64')
    with tempfile.TemporaryDirectory(prefix='stage-close-') as work:
        check(args, Path(work))
