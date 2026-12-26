"""Recheck complete *and failed* two-client MediaMTX show trials before sharing their measurements."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re

from wall import SHOTS, fresh_rejoin, measure, verify_samples, visible

EDITIONS = ('1.21.1','1.21.4','26.3')
OPENING = ('invite','accept','prepare','grant','seat','texture','configRequest','page','hold','play',
           'videoOffer','videoSent','videoAnswer','videoTrack','connected','refresh','frame','pcm',
           'viewPaint','worldFrame','meter','shot','decodedBands','paintBands','liveBands','displayBands','wallBands')
RESUME = ('resubscribe','videoOffer','videoSent','videoAnswer','videoTrack','refresh',
          'firstVideoFrame','viewPaint','worldFrame','shot')
CHECKS = ('live','consent','projected','soundOnly','resumed','audioSeat','program','scoreMusic','audiencePlaying',
          'seekMix','audienceSeek','videoSeek','audienceRewind','videoRewind','videoContinue','showDone',
          'pageDone','restored','cleanWorld')


def numbers(values, names):
    return {k: values[k] for k in names if type(values.get(k)) is int and 0 <= values[k] <= 2_147_483_647}


def digest(value):
    if not isinstance(value,str) or not re.fullmatch('[0-9a-f]{64}', value):
        raise ValueError('Missing or invalid SHA-256')
    return value


def trial(path, artifacts):
    data = json.loads(path.read_text('utf8'))
    version = data['version']
    if (version not in EDITIONS or data.get('clients') != 2 or data.get('source') != 'show'
            or data.get('relay') is not True or data.get('turn') is not False):
        raise ValueError('Expected two clients, a show and a MediaMTX relay')
    jar = digest(data.get('jarSha256'))
    if jar != artifacts[version]:
        raise ValueError('Trial JAR does not match the verified build')
    raw = data.get('colourSamples',{})
    if not set(raw) <= set(SHOTS):
        raise ValueError('Unexpected screenshot name')
    samples = measure(path.parent, version, raw.keys())
    if samples != raw:
        raise ValueError('PNG samples differ from the saved report')
    opening = numbers(data.get('openingMs',{}), OPENING)
    resume = numbers(data.get('resumeMs',{}), RESUME)
    chain = [opening.get(k) for k in ('frame','viewPaint','worldFrame','shot')]
    handoff = None not in chain and chain == sorted(chain)
    colours = True
    try:
        verify_samples(samples)
    except AssertionError:
        colours = False
    passed = [name for name in CHECKS if data.get(name) is True]
    stats = data.get('simulatedMediaPath',{})
    label = stats.get('profile','loopback')
    if label not in ('loopback','delay','loss'):
        raise ValueError('Unknown media path simulation')
    initial = 'projected' in passed and visible(samples.get('wall',())) and handoff
    rejoin = 'resumed' in passed and visible(samples.get('resume',())) and fresh_rejoin(resume)
    result = dict(version=version, media=label, c1=data.get('clientC1Requested') is True,
                  readback=data.get('readback') is True, paintOnly=data.get('paintOnly') is True,
                  openingMs=opening, resumeMs=resume, colourSamples=samples,
                  pngSha256={k:sha256((path.parent/f'{version}-film-{k}.png').read_bytes()).hexdigest()
                             for k in samples},
                  missingChecks=[name for name in CHECKS if name not in passed],
                  opening=initial, freshRejoin=rejoin, rejoinWithin450ms=rejoin and resume['worldFrame']<=450,
                  verified=bool(data.get('verified') is True and initial and rejoin and colours and
                                len(passed)==len(CHECKS) and data.get('browserExit')==0 and
                                data.get('exit')==[0,0] and data.get('upstreams')==1 and
                                data.get('subscriptions',0)>=5))
    result.update(numbers(data,('resumeFrames','upstreams','subscriptions')))
    if stats:
        result['path'] = numbers(stats,('delayMs','jitterMs','dropEvery','rejected','peers'))
        for direction in ('toRelay','fromRelay'):
            result['path'][direction] = numbers(stats.get(direction,{}),('datagrams','media','dropped','mediaBytes'))
    return digest(data.get('clipSha256')),result


def report(paths, build):
    if not paths or len({(s.st_dev,s.st_ino) for s in map(Path.stat,paths)}) != len(paths):
        raise ValueError('Pass distinct result files')
    artifacts = {v: digest(build['editions'][v]['jarSha256']) for v in EDITIONS if v in build['editions']}
    trials = [trial(path,artifacts) for path in paths]
    if len({clip for clip,_ in trials}) != 1:
        raise ValueError('Do not combine different fixture clips')
    records = [r for _,r in trials]
    conditions = ('version','media','c1','readback','paintOnly')
    groups = {}
    for record in records:
        mode = tuple(record[k] for k in conditions)
        group = groups.setdefault(mode,dict(zip(conditions,mode),trials=0))
        group['trials'] += 1
        for key in ('opening','freshRejoin','rejoinWithin450ms','verified'):
            group[key] = group.get(key,0) + int(record[key])
    return dict(jarSha256=artifacts,clipSha256=trials[0][0],total=len(records),
                groups=list(groups.values()),results=records)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build',required=True,type=Path,help='verified.json from verification/ci/check.py')
    parser.add_argument('--out',required=True,type=Path,help='New aggregate JSON, including failed trials')
    parser.add_argument('trials',nargs='+',type=Path,help='Original concert.py result JSONs beside their PNG files')
    args = parser.parse_args()
    summary = report(args.trials,json.loads(args.build.read_text('utf8')))
    with args.out.open('x',encoding='utf8') as stream:
        json.dump(summary,stream,indent=2)
        stream.write('\n')
    for group in summary['groups']:
        print(group)
    if not all(r['verified'] for r in summary['results']):
        raise SystemExit(1)
