"""Generate a disposable saves/probe with the actual client, without any user save."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

import concert
import run


def source_for(version):
    source = (run.HERE/'Fixture.java.in').read_text('utf8')
    if version == '1.21.4':
        return source.replace('CreateWorldScreen.create(', 'CreateWorldScreen.showTestWorld(')
    if version != '26.3':
        return source
    # Use the normal flat overworld. testWorld enables experimental dimensions.
    return (source.replace('world.gen.WorldPresets', 'world.level.levelgen.presets.WorldPresets')
            .replace('gui.screen.world', 'gui.screens.worldselection').replace('gui.screen.TitleScreen', 'gui.screens.TitleScreen')
            .replace('WorldCreator', 'WorldCreationUiState').replace('MinecraftClient', 'Minecraft')
            .replace('c.getOverlay()', 'c.gui.overlay()').replace('c.currentScreen', 'c.gui.screen()')
            .replace('CreateWorldScreen.create(c, c.gui.screen())', 'CreateWorldScreen.openFresh(c, c::stop)')
            .replace('getNormalWorldTypes()', 'getNormalPresetList()').replace('.matchesKey(', '.is(')
            .replace('screen.getWorldCreationUiState()', 'screen.getUiState()')
            .replace('settings.setWorldName(', 'settings.setName(')
            .replace('WorldCreationUiState.Mode.', 'WorldCreationUiState.SelectedGameMode.')
            .replace('"method_2736"', '"onCreate"').replace('c.getServer()', 'c.getSingleplayerServer()')
            .replace('c.scheduleStop()', 'c.stop()'))


def generate(args, tmp):
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out/'saves').exists():
        raise FileExistsError('Choose an output directory without an existing saves folder')
    jdk, report = run.prepare(args.mc.resolve(), args.version, tmp, args.jar, 'a')
    concert.compile_probe(tmp, args.version, args.cp.read_text('utf8').strip(), jdk,
                          'a', 'Fixture', source_for(args.version))
    game = tmp/'a'
    with (out/'fixture.log').open('wb') as log:
        subprocess.run([run.java_tool(jdk, 'java'), '@game.args'], cwd=game, check=True,
                       env=run.client_environment(game), stdout=log, stderr=subprocess.STDOUT,
                       creationflags=run.NO_WINDOW, timeout=240)
    world = game/'saves/probe'
    regions = [p for p in world.rglob('*.mca') if p.parent.name == 'region' and p.stat().st_size > 8192]
    if (not regions or not (world/'level.dat').is_file() or
            b'[SL-QA] fixture loaded' not in (out/'fixture.log').read_bytes()):
        raise RuntimeError('No saved terrain. Check fixture.log')
    report['regions'] = len(regions)
    shutil.copytree(world, out/'saves/probe')
    (out/'fixture.json').write_text(json.dumps(report, indent=2)+'\n', 'utf8')
    print(out/'saves/probe')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mc', type=Path, default=run.DEFAULT_MC)
    parser.add_argument('--version', required=True, choices=run.PROFILES)
    parser.add_argument('--cp', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--jar', type=Path)
    with tempfile.TemporaryDirectory(prefix='stage-world-') as work:
        generate(parser.parse_args(), Path(work))
