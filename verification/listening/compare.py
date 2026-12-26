"""Compare deterministic renders without normalizing one room against another."""
import argparse
from array import array
import csv
from hashlib import sha256
import json
import math
from pathlib import Path
import sys
import wave

RATE = 48000
ORDER = ('open', 'hall', 'rock', 'lined')
FRAMES = RATE * 13 // 2
CONCERT = '966726af26b365afed40431c2e02df406565b68e281dd7aff036ce3832c34498'


def db(amplitude):
    return None if amplitude == 0 else round(20 * math.log10(amplitude / 32768), 3)


def analyze(data):
    if len(data) != FRAMES * 4:
        raise ValueError('Expected a 6.5-second stereo S16LE render')
    samples = array('h', data)
    if sys.byteorder == 'big':
        samples.byteswap()
    direct = samples[:RATE * 4 * 2]
    tail = samples[RATE * 435 // 100 * 2:]

    def rms(block):
        return math.sqrt(sum(n*n for n in block) / len(block))

    left, right = direct[::2], direct[1::2]
    energy = sum(n*n for n in left) * sum(n*n for n in right)
    if not energy:
        raise ValueError('Missing stereo signal')
    peak = max(map(abs, samples))
    if peak >= 32767:
        raise ValueError('Clipped output')
    return dict(pcmSha256=sha256(data).hexdigest(), peakDbfs=db(peak), programRmsDbfs=db(rms(direct)),
                tailRmsDbfs=db(rms(tail)), stereoCosine=round(sum(l*r for l, r in zip(left, right)) /
                                                             math.sqrt(energy), 6))


def analyze_alignment(data):
    if len(data) != RATE * 10:
        raise ValueError('Expected a 2.5-second stereo calibration tone')
    samples = array('h', data)
    if sys.byteorder == 'big':
        samples.byteswap()
    left = samples[::2]
    def pitch(start):
        # One second, with a 250 ms gap after binding or the manual edit.
        crossings = [i - left[i] / (left[i+1]-left[i]) for i in range(start, start+RATE-1)
                     if left[i] <= 0 < left[i+1]]
        if len(crossings) < 2:
            raise ValueError('No sustained calibration tone')
        return round((len(crossings)-1) * RATE / (crossings[-1]-crossings[0]), 4)
    return dict(sha256=sha256(data).hexdigest(), peakDbFS=db(max(map(abs, samples))),
                firstNonzeroS16Frame=next(i for i, level in enumerate(left) if level),
                firstWindowHz=pitch(RATE//4), secondWindowHz=pitch(RATE*3//2))


def load(directory):
    clips = {}
    readings = {}
    for name in ORDER:
        root = directory / 'geometry'
        data = (root / (name + '.pcm')).read_bytes()
        with (root / (name + '.csv')).open(encoding='utf8', newline='') as src:
            [trace] = csv.DictReader(src)
        values = {k: float(v) for k, v in trace.items()}
        if not all(math.isfinite(v) for v in values.values()):
            raise ValueError('Non-finite trace')
        readings[name] = dict(trace=values, **analyze(data))
        clips[name] = data
    concert = directory / 'concert.pcm'
    metrics = dict(geometry=readings)
    alignment = directory / 'alignment.pcm'
    if alignment.exists():
        clips['alignment'] = alignment.read_bytes()
        metrics['alignment'] = analyze_alignment(clips['alignment'])
    if concert.exists():
        data = concert.read_bytes()
        if sha256(data).hexdigest() != CONCERT:
            raise ValueError('Historical concert reference differs')
        metrics['concertPcmSha256'] = CONCERT
        clips['concert'] = data
    timings = {}
    for name in ['voices-1', 'voices-8', 'voices-32', 'two-fields-32']:
        path = directory / (name + '.txt')
        if path.exists():
            median, p95 = map(int, path.read_text('utf8').split())
            if not 0 < median <= p95:
                raise ValueError('Unexpected timing data')
            timings[name] = dict(medianMs=median/1e6, p95Ms=p95/1e6, p95WithinBlock=p95/1e9 < 512/RATE)
    metrics['timings512Frames'] = timings
    return clips, metrics


def write_wav(path, data):
    with wave.open(str(path), 'wb') as output:
        output.setparams((2, 2, RATE, 0, 'NONE', 'not compressed'))
        output.writeframes(data)
    with wave.open(str(path), 'rb') as sound:
        if sound.readframes(sound.getnframes()) != data:
            raise ValueError('WAV did not round-trip')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('capture', nargs='+', type=Path, help='One or more MQ_AUDIO_CAPTURE directories in order')
    parser.add_argument('--out', required=True, type=Path, help='New comparison directory')
    args = parser.parse_args()
    reference, first = load(args.capture[0])
    results = [first]
    for other in args.capture[1:]:
        clips, metrics = load(other)
        if reference.get('alignment') != clips.get('alignment'):
            raise ValueError(f'Delay calibration PCM differs in input {len(results)+1}')
        for name in ORDER:
            if reference[name] != clips[name]:
                raise ValueError(f'{name} PCM differs in input {len(results)+1}')
            if first['geometry'][name]['trace'] != metrics['geometry'][name]['trace']:
                raise ValueError(f'{name} ray tracing differs in input {len(results)+1}')
        results.append(metrics)
    args.out.mkdir(exist_ok=False, parents=True)
    for name, data in reference.items():
        write_wav(args.out/(name+'.wav'), data)
    write_wav(args.out/'comparison.wav', b''.join(reference[name] for name in ORDER))
    summary = dict(sampleRate=RATE, clipSeconds=FRAMES/RATE, musicStopsSec=4, tailStartsSec=4.35,
                   order=ORDER, captures=results)
    (args.out/'metrics.json').write_text(json.dumps(summary, indent=2, allow_nan=False)+'\n', 'utf8')
    print(f'{len(results)} renders compared at {RATE} Hz, {len(ORDER)} geometries')


if __name__ == '__main__':
    main()
