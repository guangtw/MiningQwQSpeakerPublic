"""Export an optional Minecraft 1.21.4 resource pack for inspecting the MQ / FIELD mounts."""
import argparse
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
MESH = Path('assets/miningqwq/field_meshes/block')
BEFORE = '06abc60cdc0caad3e3c82fee9e197e4e85d92b25'
CUTS = {'surround_speaker': 8, 'subwoofer': 15.36, 'line_array_speaker': 16.4, 'tweeter': 8}
REAR_COVERS = ('rear plate surround', 'recessed service panel', 'input jack', 'amp cooling fin',
               'grip', 'cheek', 'roof', 'sole', 'isolation foot', 'stack socket foot',
               'isolation rail', 'stack locator')


def section_part(box, cut):
    if 'frame' not in box:
        box['to'][0] = min(box['to'][0], cut)
    elif box['name'].startswith('cloth '):
        # Cut every long diagonal wire at the tool plane, including the ones whose
        # midpoint is outside the retained side. All square wire stock runs along local X.
        at, axis, _ = box['frame']
        end = (cut - at[0]) / axis[0]
        if axis[0] > 0:
            box['to'][0] = min(box['to'][0], end)
        else:
            box['from'][0] = max(box['from'][0], end)
    else:
        return box['frame'][0][0] <= cut
    return box['to'][0] - box['from'][0] > .0001


def meshes(view, before=False):
    for name, cut in CUTS.items():
        path = Path('src/main/resources') / MESH / (name + '.json')
        raw = (subprocess.check_output(['git', 'show', BEFORE + ':' + path.as_posix()], cwd=ROOT)
               if before else (ROOT / path).read_bytes())
        stock = json.loads(raw)
        if view == 'section':
            stock = [e for e in stock if section_part(e, cut)]
        elif view == 'rear':
            stock = [e for e in stock if not e['name'].startswith(REAR_COVERS)]
        else:
            raise ValueError(view)
        yield name, stock


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('view', choices=('section', 'rear'))
    parser.add_argument('output', type=Path, help='new resource-pack directory')
    parser.add_argument('--before', action='store_true', help='use the preceding MQ / FIELD candidate')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    folder = args.output / MESH
    folder.mkdir(parents=True)
    metadata = {'pack': {'pack_format': 46, 'description': 'MQ / FIELD driver mount inspection'}}
    (args.output / 'pack.mcmeta').write_text(json.dumps(metadata), encoding='utf8')
    for name, stock in meshes(args.view, args.before):
        (folder / (name + '.json')).write_text(json.dumps(stock, separators=(',', ':')), encoding='utf8')
