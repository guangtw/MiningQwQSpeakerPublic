"""Stage a version-specific source tree. Never patch the original repositories."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

PORT = Path(__file__).resolve().parent
SHARED = PORT.parents[1]
EDITION, OUT = (Path(a).resolve() for a in sys.argv[1:])
if OUT != EDITION / 'build/minecraft-1.21.1/generated/src':
    raise ValueError(OUT)
if OUT.exists():
    shutil.rmtree(OUT)
shutil.copytree(SHARED / 'src', OUT)
shutil.copytree(PORT / 'java', OUT / 'main/java', dirs_exist_ok=True)
shutil.copytree(PORT / 'test', OUT / 'test', dirs_exist_ok=True)
shutil.copyfile(PORT / 'build.gradle', OUT.parent / 'build.gradle')
RES = OUT / 'main/resources'


def apply_patch(patch):
    # A Windows checkout may use CRLF on either side of a patch.
    for source in OUT.rglob('*.java'):
        text = source.read_text(encoding='utf8').rstrip('\n') + '\n'
        source.write_text(text, encoding='utf8', newline='\n')
    subprocess.run(['git', 'apply', '--no-index', '--whitespace=nowarn', '-'],
                   input=patch.read_text(encoding='utf8').encode('utf8'), cwd=OUT,
                   env={**os.environ, 'GIT_CEILING_DIRECTORIES': str(OUT.parent)}, check=True)


def dump(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False), encoding='utf8')


apply_patch(PORT / 'api.patch')

# 1.21.1 still uses object ingredients, builtin/entity item models and named core shaders.
assets = RES / 'assets/miningqwq'
for recipe in (RES / 'data/miningqwq/recipe').glob('*.json'):
    data = json.loads(recipe.read_text(encoding='utf8'))
    if 'key' in data:
        for k, v in data['key'].items():
            if isinstance(v, str):
                data['key'][k] = {'item': v}
        dump(recipe, data)
for item in (assets / 'items').glob('*.json'):
    model = json.loads(item.read_text(encoding='utf8'))['model']
    if model.get('type') == 'minecraft:model':
        dump(assets / 'models/item' / item.name, {'parent':model['model']})
        item.unlink()
        continue
    if model.get('type') != 'minecraft:special':
        raise ValueError(f'Unsupported item model: {item}')
    base = assets / 'models' / (model['base'].split(':')[1] + '.json')
    data = json.loads(base.read_text(encoding='utf8'))
    data['parent'] = 'builtin/entity'
    dump(assets / 'models/item' / item.name, data)
    item.unlink()

shader = assets / 'shaders/core/wire_coverage.json'
data = json.loads(shader.read_text(encoding='utf8'))
for stage in ('vertex', 'fragment'):
    data[stage] = data[stage].replace('miningqwq:core/', 'miningqwq:')
dump(shader, data)

if EDITION != SHARED:
    variant = EDITION / 'ports/1.21.1'
    for relative in json.loads((variant / 'edition.json').read_text(encoding='utf8')):
        source = (EDITION / 'src' / relative).resolve()
        target = (OUT / relative).resolve()
        if not source.is_relative_to(EDITION / 'src') or not target.is_relative_to(OUT):
            raise ValueError(relative)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
    shutil.copytree(variant / 'overrides', OUT, dirs_exist_ok=True)
    apply_patch(variant / 'edition.patch')

metadata = json.loads((RES / 'fabric.mod.json').read_text(encoding='utf8'))
metadata['depends'].update({'minecraft': '1.21.1', 'fabric': '>=0.116.8+1.21.1', 'java': '>=21'})
dump(RES / 'fabric.mod.json', metadata)
