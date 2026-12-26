"""Run a local test with independent X displays and a clocked, virtual audio sink."""
import argparse
from contextlib import ExitStack
import os
from pathlib import Path
import platform
import secrets
import shutil
import subprocess
import tempfile
import time


def stop(proc):
    if proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()


def launch(stack, args, env, ready=None):
    log = stack.enter_context(tempfile.TemporaryFile())
    proc = subprocess.Popen(args, env=env, stdin=subprocess.DEVNULL, stdout=log, stderr=log)
    stack.callback(stop, proc)
    if ready:
        for _ in range(100):
            if proc.poll() is not None:
                break
            if subprocess.run(ready, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                              timeout=3).returncode == 0:
                return proc
            time.sleep(.1)
        raise RuntimeError(f'{args[0]} could not initialize the disposable test session')
    return proc


def display(stack, root, env):
    # Never touch an existing display. Keep the random cookie out of argv.
    for _ in range(100):
        n = 120 + secrets.randbelow(800)
        if not Path(f'/tmp/.X11-unix/X{n}').exists() and not Path(f'/tmp/.X{n}-lock').exists():
            break
    else:
        raise RuntimeError('No unused X display')
    name = f':{n}'
    subprocess.run(['xauth', '-q', '-f', root/'Xauthority'], check=True, text=True, env=env,
                   input=f'add {name} MIT-MAGIC-COOKIE-1 {secrets.token_hex(16)}\n')
    launch(stack, ['Xvfb', name, '-nolisten','tcp','-noreset','-auth',root/'Xauthority',
                   '-screen','0','1920x1080x24','+extension','GLX','+render'],
           env, ['xdpyinfo','-display',name])
    return name


def sound(stack, root, env):
    for folder in ('state','runtime','home'):
        (root/folder).mkdir(mode=0o700)
    socket = root/'runtime/native'
    env.update(PULSE_STATE_PATH=str(root/'state'), PULSE_RUNTIME_PATH=str(root/'runtime'),
               PULSE_COOKIE=str(root/'cookie'), PULSE_SERVER='unix:'+str(socket),
               PULSE_SINK='StageQA', ALSOFT_DRIVERS='null', ALSA_CONFIG_PATH=str(root/'alsa.conf'))
    (root/'alsa.conf').write_text('</usr/share/alsa/alsa.conf>\npcm.!default { type pulse }\n'
                                  'ctl.!default { type pulse }\n', 'utf8')
    server = ['pulseaudio','--daemonize=no','--disallow-exit=yes','--disable-shm=true',
              '--high-priority=no','--realtime=no','--use-pid-file=no','--exit-idle-time=-1']
    if env.get('STAGELINK_PA_MODULES'):
        server.append('--dl-search-path='+env['STAGELINK_PA_MODULES'])
    server.extend(['-n', '-L', 'module-null-sink sink_name=StageQA rate=48000 channels=2',
                   '-L', 'module-native-protocol-unix socket='+str(socket)])
    launch(stack, server, dict(env, HOME=str(root/'home')), ['pactl','info'])
    # Keep the clock running when both media elements are paused. This stream
    # only writes zero samples. It never opens or records a physical input.
    silence = launch(stack, ['pacat','--latency-msec=32','--raw','--channels=2','--rate=48000',
                             '--playback','/dev/zero'], env)
    for _ in range(50):
        if silence.poll() is not None:
            break
        state = subprocess.check_output(['pactl','list','short','sinks'], env=env, text=True,
                                        timeout=3).splitlines()
        if (len(state)==1 and '\tStageQA\t' in state[0] and '48000Hz' in state[0]
                and state[0].endswith('RUNNING')):
            return
        time.sleep(.1)
    raise RuntimeError('Expected one private, clocked 48 kHz output')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--clients', type=int, choices=[1,2,3], default=2)
    parser.add_argument('--smoke', action='store_true', help='Check displays and audio, then stop')
    parser.add_argument('command', nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1]==['--'] else args.command
    if not args.smoke and not command:
        parser.error('Provide a verification command after --, or use --smoke')
    if platform.system()!='Linux':
        parser.error('This wrapper is for Linux only')
    missing = [name for name in ('Xvfb','xauth','xdpyinfo','pulseaudio','pactl','pacat')
               if not shutil.which(name)]
    if missing:
        parser.error('Missing utilities: '+', '.join(missing))
    # Short UNIX socket paths, permission 0700. All resources belong to this run.
    with tempfile.TemporaryDirectory(prefix='mq-lab-',dir='/tmp') as folder, ExitStack() as stack:
        root = Path(folder)
        (root/'Xauthority').touch(mode=0o600)
        (root/'desktop').mkdir(mode=0o700)
        env = dict(os.environ, XAUTHORITY=str(root/'Xauthority'), LIBGL_ALWAYS_SOFTWARE='1',
                   XDG_SESSION_TYPE='x11', XDG_RUNTIME_DIR=str(root/'desktop'), SDL_VIDEODRIVER='x11')
        for key in ('WAYLAND_DISPLAY','WAYLAND_SOCKET','DBUS_SESSION_BUS_ADDRESS','SESSION_MANAGER'):
            env.pop(key,None)
        env.setdefault('LP_NUM_THREADS','1')
        for role in 'ABC':
            env.pop('STAGELINK_DISPLAY_'+role,None)
        for role in 'ABC'[:args.clients]:
            env['STAGELINK_DISPLAY_'+role] = display(stack,root,env)
        env['DISPLAY'] = env['STAGELINK_DISPLAY_A']
        sound(stack,root,env)
        print(f'{args.clients} private X display(s), clocked virtual stereo output at 48000 Hz',flush=True)
        if not args.smoke:
            return subprocess.run(command,env=env).returncode
    return 0


if __name__=='__main__':
    from lab_children import supervise
    raise SystemExit(supervise(main))
