"""Only for disposable localhost QA, never points at a configured production host."""
from contextlib import contextmanager
from pathlib import Path
import os, secrets, socket, subprocess, time
from media_path import BACKEND, PROFILES, media_path


def free_port(kind):
    with socket.socket(type=kind) as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


@contextmanager
def local_relay(binary, tmp, log, link=None):
    binary = Path(binary).resolve(strict=True)
    port = free_port(socket.SOCK_STREAM)
    udp = link.port if link else free_port(socket.SOCK_DGRAM)
    secret = secrets.token_hex(32)
    url = f'http://127.0.0.1:{port}'
    config = tmp / 'local-relay.yml'
    config.write_text(f"""logLevel: info
rtsp: false
rtmp: false
hls: false
srt: false
moq: false
webrtcAddress: 127.0.0.1:{port}
webrtcLocalUDPAddress: {BACKEND if link else '127.0.0.1'}:{udp}
webrtcIPsFromInterfaces: false
webrtcAdditionalHosts: [127.0.0.1]
authInternalUsers:
  - user: stage
    pass: "{secret}"
    permissions:
      - action: publish
        path: "~^mq-[a-f0-9-]+$"
      - action: read
        path: "~^mq-[a-f0-9-]+$"
paths:
  all_others:
""", 'utf8')
    props = tmp / 'a/config/miningqwq/stagelink-server.properties'
    props.parent.mkdir(parents=True, exist_ok=True)
    props.write_text(f'relay.baseUrl={url}\nrelay.user=stage\nrelay.password={secret}\nrelay.capacity=100\n', 'utf8')
    with log.open('wb') as stream:
        p = subprocess.Popen([binary, config], cwd=tmp, stdout=stream, stderr=subprocess.STDOUT,
            env={k:v for k,v in os.environ.items() if not k.upper().startswith(('MTX_', 'RTSP_'))},
            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        try:
            for _ in range(60):
                if p.poll() is not None:
                    raise RuntimeError('Local relay could not start')
                try:
                    with socket.create_connection(('127.0.0.1', port), timeout=.3):
                        break
                except OSError:
                    time.sleep(.1)
            else:
                raise TimeoutError('Local relay unavailable')
            yield url, secret
        finally:
            p.terminate()
            p.wait(timeout=6)
            props.unlink(missing_ok=True)
            config.unlink(missing_ok=True)

@contextmanager
def local_turn(binary, tmp):
    secret = secrets.token_hex(32)
    p = subprocess.Popen([Path(binary).resolve(strict=True)], cwd=tmp, env={**os.environ, 'QA_SECRET': secret},
                         stdout=subprocess.PIPE, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    config = tmp / 'a/config/miningqwq/stagelink-server.properties'
    try:
        host = p.stdout.readline().decode('ascii').strip()
        assert host.startswith('127.0.0.1:') and host[10:].isdigit()
        config.parent.mkdir(parents=True, exist_ok=True)
        config.write_text(f'turn.secret={secret}\nturn.urls=turn:{host}?transport=tcp\n','utf8')
        yield
    finally:
        p.terminate()
        p.wait(timeout=6)
        config.unlink(missing_ok=True)


def main():
    import argparse
    import json
    import tempfile
    import zipfile
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('binary', type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--count', type=int, choices=range(1,101), metavar='N',
                      help='Transport-only receivers, 1 to 100 (default 30)')
    mode.add_argument('--opening', action='store_true', help='Real host/viewer pages with synthetic timeline cues')
    parser.add_argument('--jar', type=Path, help='Test --opening using the JS and HTML from this exact build')
    parser.add_argument('--media-path', choices=PROFILES, help='Local UDP impairment for --opening only')
    parser.add_argument('--clip-cache', type=Path, help='Disposable directory for the synthetic opening clip')
    args = parser.parse_args()
    if not __debug__:
        parser.error('Run without -O. Verification requires assertions.')
    if args.jar and not args.opening:
        parser.error('--jar requires --opening')
    if args.media_path and not args.opening:
        parser.error('--media-path requires --opening')
    if args.clip_cache and not args.opening:
        parser.error('--clip-cache requires --opening')
    count = args.count or 30
    with tempfile.TemporaryDirectory(prefix='stage-audience-') as temp:
        tmp = Path(temp)
        log = tmp/'local.log'
        if args.opening:
            from media import clip
            sample = tmp/'test.webm'
            clip(sample, seconds=12, cache=args.clip_cache)
            cmd = ['node', Path(__file__).with_name('opening.cjs'), sample]
            if args.jar:
                resources = tmp/'screening'
                resources.mkdir()
                with zipfile.ZipFile(args.jar) as package:
                    if 'com/example/screening/cue.js' in package.namelist():
                        (resources/'cue.js').write_bytes(package.read('com/example/screening/cue.js'))
                    for file in ('host-screening.html', 'viewer-screening.html', 'screen.css',
                                 'link.js', 'host.js', 'viewer.js', 'stereo.js'):
                        (resources/file).write_bytes(package.read('com/example/screening/'+file))
                cmd.append(resources)
            count = 2
        else:
            cmd = ['node', Path(__file__).with_name('fanout.cjs'), str(count)]
        with media_path(args.media_path) as link:
            with local_relay(args.binary, tmp, log, link) as (address, password):
                try:
                    subprocess.run(cmd, env={**os.environ, 'TEST_RELAY':address, 'TEST_PASSWORD':password},
                                   check=True, timeout=120)
                finally:
                    if link:
                        print(json.dumps({'simulatedMediaPath':link.report()}),flush=True)
            if link:
                link.verify()
        traffic = log.read_text('utf8')
        assert traffic.count('is publishing to path') == 1
        # The opening fixture releases and re-subscribes to just the picture.
        assert traffic.count('is reading from path') == count*2 + int(args.opening)


if __name__ == '__main__':
    from lab_children import supervise
    supervise(main)
