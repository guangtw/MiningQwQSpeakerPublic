"""Assemble the mod with its license notices and matching dependency source archives."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import urllib.request
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


ROOT = Path(__file__).resolve().parents[2]


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def dependency_source(entry, cache):
    local = cache / entry['file']
    if local.is_file():
        data = local.read_bytes()
        if sha256(data) == entry['sha256']:
            return data
    request = urllib.request.Request(entry['url'], headers={'User-Agent': 'MiningQwQ-Speaker-source-archive'})
    with urllib.request.urlopen(request, timeout=45) as response:
        data = response.read()
    if sha256(data) != entry['sha256']:
        raise ValueError(f"Unexpected source archive hash for {entry['coordinate']}")
    cache.mkdir(parents=True, exist_ok=True)
    local.write_bytes(data)
    return data


def write(archive, name, data):
    entry = ZipInfo(name)
    entry.compress_type = ZIP_DEFLATED
    entry.external_attr = 0o100644 << 16
    archive.writestr(entry, data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path, help='remapped mod JAR from build/libs')
    args = parser.parse_args()
    jar = args.jar.resolve()
    sources = jar.with_name(jar.stem + '-sources.jar')
    with ZipFile(jar) as mod:
        metadata = json.loads(mod.read('fabric.mod.json'))
        target = metadata['depends']['minecraft']
        manifest_name = {'1.21.4': 'upstream-sources.json', '26.3': 'upstream-sources-26.3.json'}[target]
        manifest_path = ROOT / 'scripts/release' / manifest_name
        manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
        bundled = {Path(item['file']).name for item in metadata['jars']}
        if target == '26.3':
            for item in metadata['jars']:
                with ZipFile(io.BytesIO(mod.read(item['file']))) as dependency:
                    nested = json.loads(dependency.read('fabric.mod.json')).get('jars', [])
                    bundled.update(Path(child['file']).name for child in nested)
        expected = {entry.get('binary', entry['file'].replace('-sources.jar', '.jar')) for entry in manifest}
        if bundled != expected:
            raise ValueError(f'Dependency source manifest differs from the JAR: {bundled ^ expected}')
    cache = ROOT / 'build/upstream-sources'
    dependencies = [(entry['file'], dependency_source(entry, cache)) for entry in manifest]
    output = ROOT / 'build/distributions' / (jar.stem + '-distribution.zip')
    output.parent.mkdir(parents=True, exist_ok=True)
    temp = output.with_suffix('.tmp')
    with ZipFile(temp, 'w') as archive:
        for path in (jar, sources, ROOT / 'README.md', ROOT / 'LICENSE', ROOT / 'THIRD_PARTY_NOTICES.md'):
            write(archive, path.name, path.read_bytes())
        for path in sorted((ROOT / 'licenses').glob('*.txt')):
            write(archive, f'licenses/{path.name}', path.read_bytes())
        write(archive, 'upstream-sources/manifest.json', manifest_path.read_bytes())
        for name, data in dependencies:
            write(archive, f'upstream-sources/{name}', data)
    temp.replace(output)
    print(f'{sha256(output.read_bytes())}  {output}')


if __name__ == '__main__':
    main()
