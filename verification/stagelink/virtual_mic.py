"""Exercise the packaged Java Sound microphone on Linux using only a private null sink."""
import argparse
from contextlib import ExitStack
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import re
import select
import struct
import subprocess
import tempfile
import time

import linux_lab


def check_monitor(env):
    data=subprocess.check_output(['pactl','list','short','sources'],env=env,text=True,timeout=4).splitlines()
    if len(data)!=1 or '\tStageQA.monitor\t' not in data[0] or '48000Hz' not in data[0]:
        raise RuntimeError('Expected exactly one isolated 48 kHz monitor')


def readers(env):
    return subprocess.check_output(['pactl','list','short','source-outputs'],env=env,text=True,timeout=4).strip()


def exercise(root, stack, jar, jdk):
    env=os.environ.copy()
    source=root/'VirtualMic.java'
    source.write_bytes(Path(__file__).with_name('VirtualMic.java.in').read_bytes())
    subprocess.run([jdk/'bin/javac','-proc:none','-encoding','UTF-8','-cp',jar,'-d',root,source],
                   check=True,env=env,timeout=45)
    linux_lab.sound(stack,root,env)
    env.update(PULSE_SOURCE='StageQA.monitor',HOME=str(root/'home'))
    check_monitor(env)
    if readers(env):
        raise RuntimeError('Unexpected input stream')
    # No hardware fallback. Both Pulse and ALSA point at the sole private
    # monitor. The JVM also requires an explicit default ALSA mixer handle.
    address=env['PULSE_SERVER']
    if not re.fullmatch(r'unix:/[A-Za-z0-9_./-]+/runtime/native',address):
        raise RuntimeError('Use a short, plain temporary directory')
    (root/'alsa.conf').write_text('pcm.!default { type pulse server "'+address+
                                  '" device "StageQA.monitor" }\n',encoding='ascii')
    tone=root/'generated.raw'
    tone.write_bytes(b''.join(struct.pack('<h',round(12000*math.sin(2*math.pi*550*n/48000)))
                              for n in range(48000))*30)
    generator=linux_lab.launch(stack,['pacat','--raw','--playback','--device=StageQA',
                               '--rate=48000','--channels=1','--format=s16le','--latency-msec=32',tone],env)
    java=subprocess.Popen([jdk/'bin/java','-cp',os.pathsep.join([str(root),str(jar)]),
                           'com.example.stagelink.VirtualMic'],env=env,stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE,text=True)
    stack.callback(linux_lab.stop,java)
    deadline=time.monotonic()+30
    takes=[]
    for take in (1,2,3):
        seen=False
        while not select.select([java.stdout],[],[],.06)[0]:
            if generator.poll() is not None or time.monotonic()>=deadline:
                raise RuntimeError('Generator stopped or capture did not finish')
            seen=bool(readers(env)) or seen
        sample=re.fullmatch(r'STAGE_CAPTURE (\d+) (\d+) (\d+)',java.stdout.readline().strip())
        if not sample or not seen or int(sample[1])!=take or int(sample[3])<20:
            raise RuntimeError('Expected a live virtual input and at least 20 matching frames')
        takes.append([int(n) for n in sample.groups()])
        released=time.monotonic()+2
        while readers(env):
            if time.monotonic()>=released:
                raise RuntimeError('Input stream was not released while the JVM was alive')
            time.sleep(.05)
        java.stdin.write('+')
        java.stdin.flush()
    java.communicate(timeout=5)
    if java.returncode!=0:
        raise RuntimeError('Capture VM failed')
    check_monitor(env)
    if readers(env):
        raise RuntimeError('Input stream still active')
    return dict(jarSha256=hashlib.sha256(jar.read_bytes()).hexdigest(),virtualInput=True,
                rateHz=48000,toneHz=550,frames=[r[1] for r in takes],
                matched=[r[2] for r in takes],releasedWhileRunning=len(takes),readersAfterExit=0)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',required=True,type=Path)
    parser.add_argument('--jdk',required=True,type=Path)
    args=parser.parse_args()
    if platform.system()!='Linux' or not args.jar.is_file():
        parser.error('Provide a built public JAR on a Linux test machine')
    with tempfile.TemporaryDirectory(prefix='mq-mic-') as folder, ExitStack() as stack:
        result=exercise(Path(folder),stack,args.jar.resolve(),args.jdk.resolve())
    print(json.dumps(result))


if __name__=='__main__':
    main()
