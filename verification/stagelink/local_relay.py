"""Only for disposable localhost QA, never points at a configured production host."""
from contextlib import contextmanager
from pathlib import Path
import os, secrets, socket, subprocess, time


def free_port(kind):
    with socket.socket(type=kind) as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


@contextmanager
def local_relay(binary, tmp, log):
    binary = Path(binary).resolve(strict=True)
    port = free_port(socket.SOCK_STREAM)
    udp = free_port(socket.SOCK_DGRAM)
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
webrtcLocalUDPAddress: 127.0.0.1:{udp}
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
            creationflags=subprocess.CREATE_NO_WINDOW)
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

if __name__ == '__main__':
    import argparse
    import tempfile
    parser = argparse.ArgumentParser()
    parser.add_argument('binary', type=Path)
    parser.add_argument('--count', type=int, default=30)
    with tempfile.TemporaryDirectory(prefix='stage-audience-') as temp:
        args = parser.parse_args()
        log = Path(temp) / 'local.log'
        with local_relay(args.binary, Path(temp), log) as (address, password):
            subprocess.run(['node', Path(__file__).with_name('fanout.cjs'), str(args.count)],
                           env={**os.environ, 'TEST_RELAY':address, 'TEST_PASSWORD':password},
                           check=True, timeout=120)
        traffic = log.read_text('utf8')
        assert traffic.count('is publishing to path') == 1
        assert traffic.count('is reading from path') == args.count*2

@contextmanager
def local_turn(binary, tmp):
    secret = secrets.token_hex(32)
    p = subprocess.Popen([Path(binary).resolve(strict=True)], cwd=tmp, env={**os.environ, 'QA_SECRET': secret},
                         stdout=subprocess.PIPE, creationflags=subprocess.CREATE_NO_WINDOW)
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
