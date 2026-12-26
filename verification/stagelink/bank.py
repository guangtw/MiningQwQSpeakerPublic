"""Compare the same loaded lamp grid with emitters off and on."""
from pathlib import Path
import json
import statistics


def summarize(samples):
    # One complete window, no removal of hitches or startup outliers.
    if (len(samples)!=120 or any(type(s) is not int or s<=0 for s in samples)):
        raise ValueError('Expected 120 positive nanosecond frame intervals')
    values=sorted(samples)
    return dict(count=len(values),medianMs=round(statistics.median(values)/1e6,3),
                p95Ms=round(values[113]/1e6,3),p99Ms=round(values[118]/1e6,3),
                maxMs=round(values[-1]/1e6,3),meanMs=round(statistics.mean(values)/1e6,3))


def prepare(game:Path):
    options=game/'options.txt'
    text=options.read_text('utf8').replace('renderDistance:3','renderDistance:5').replace('maxFps:45','maxFps:260')
    options.write_text(text+'enableVsync:false\n','utf8')


def run(tmp,wait,report):
    data=report['lampBank']
    for phase in ('dark','lit'):
        wait('bankLoaded-'+phase,timeout=180)
        wait('bankSampled-'+phase,timeout=360)
        values=json.loads((tmp/(phase+'.json')).read_text('utf8'))
        data[phase]=summarize(values)
        data[phase]['intervalsNs']=values


def check(out,version,report):
    from PIL import Image
    data=report['lampBank']
    # Ignore sky and screen edges. Verify the lit pass changes visible geometry.
    with Image.open(out/(version+'-bank-dark.png')) as dark, Image.open(out/(version+'-bank-lit.png')) as lit:
        if dark.size!=lit.size or dark.size!=(800,480):
            raise ValueError('Lamp-bank camera dimensions differ')
        a,b=dark.load(),lit.load()
        data['brightenedPixels']=sum(max(j-i for i,j in zip(a[x,y][:3],b[x,y][:3]))>=40
                                     for y in range(65,415) for x in range(60,740))
        if data['brightenedPixels']<100:
            raise ValueError('Lamp-bank emitters did not become visible')
