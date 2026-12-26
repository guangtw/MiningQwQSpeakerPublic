"""Generate only the synthetic colour bars and stereo test tones used by StageLink QA."""
from hashlib import sha256
from pathlib import Path
import shutil
import subprocess
import tempfile


def clip(target, seconds=46, cache=None):
    args = ['-nostdin', '-hide_banner', '-loglevel', 'error',
            '-f', 'lavfi', '-i', f'testsrc2=size=960x540:rate=30:duration={seconds}',
            '-f', 'lavfi', '-i', f'aevalsrc=0.12*sin(2*PI*370*t)|0.1*sin(2*PI*740*t):s=48000:d={seconds}',
            '-c:v', 'libvpx', '-deadline', 'realtime', '-cpu-used', '6', '-b:v', '1300k',
            '-c:a', 'libopus', '-b:a', '96k']
    if cache is None:
        subprocess.run(['ffmpeg', *args, target], check=True, timeout=360)
        return sha256(target.read_bytes()).hexdigest()

    # Opt-in, dedicated cache for repeated runs on the same lab machine. Refuse
    # unrecognised files. Never implicitly open a clip from a game or user directory.
    version = subprocess.check_output(['ffmpeg', '-version']).splitlines()[0]
    recipe = sha256(version + '\0'.join(args).encode('ascii')).hexdigest()
    folder = Path(cache).resolve() / recipe
    if not folder.exists():
        folder.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=folder.parent) as work:
            source = Path(work)/'test.webm'
            digest = clip(source, seconds)
            (Path(work)/'sha256').write_text(digest, encoding='ascii')
            try:
                Path(work).rename(folder)
            except OSError:
                if not folder.is_dir():
                    raise
    video = folder/'test.webm'
    if folder.is_symlink() or video.is_symlink() or video.stat().st_size>64*1024*1024:
        raise ValueError('Unexpected fixture cache entry')
    shutil.copyfile(video, target)
    digest = sha256(target.read_bytes()).hexdigest()
    if digest != (folder/'sha256').read_text('ascii'):
        raise ValueError('Fixture cache checksum mismatch. Choose a new empty cache.')
    return digest
