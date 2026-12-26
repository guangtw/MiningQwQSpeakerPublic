"""Resolve the edition's actual Loom sources, migrate Yarn names, then apply 26.3 API changes."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile


# Identifiers renamed by Mojang/Fabric after 1.21.4. Preserve wire names,
# resources and literal strings including Java text blocks.
JAVA_TOKENS = re.compile(r'"""[\s\S]*?"""|//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|'
                         r"'(?:\\.|[^'\\])*'|[\w$]+")
RENAMES = {"ResourceLocation": "Identifier", "readResourceLocation": "readIdentifier",
           "writeResourceLocation": "writeIdentifier", "playS2C": "clientboundPlay",
           "playC2S": "serverboundPlay"}

# Replaced by the target's world/item submission and Rinku GPU texture path.
REPLACED_RENDERERS = {"LineArrayBakedModel", "LineArrayModelPlugin", "WebScreenRenderLayer",
                      "ExternalGlTexture", "WebScreenTextureBinder", "SodiumCabinetBatch"}


def prepare(edition, destination):
    if destination != (edition / "build/minecraft-26.3/generated/sources").resolve():
        raise ValueError("Unexpected generated source directory")
    port = Path(__file__).resolve().parent
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="migrate-", dir=destination.parent) as directory:
        work = Path(directory)
        stage, migrated, output = work / "inputs", work / "official", work / "output"
        wrapper = edition / ("gradlew.bat" if os.name == "nt" else "gradlew")
        options = ["--offline"] if os.environ.get("MQ_GRADLE_OFFLINE") == "1" else []
        subprocess.run([str(wrapper), *options, "-I", str(port / "stage-sources.gradle"),
                        f"-PportStage={stage}", "stageSourcesFor26", "migrateMappings",
                        "--input", str(stage), "--output", str(migrated),
                        "--mappings", "net.minecraft:mappings:1.21.4", "--console=plain"],
                       cwd=edition, check=True)
        for group in ("main", "test"):
            root = stage / group
            for source in root.rglob("*.java"):
                relative = source.relative_to(root)
                target = output / group / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(migrated / relative, target)
        # Keep the temporary patch tree outside the containing repository's index.
        env = {**os.environ, "GIT_CEILING_DIRECTORIES": str(work)}
        edition_patches = port / "patches-public" if edition == port.parents[1] else edition / "ports/26.3/patches"
        for patch_dir in (port / "patches", edition_patches):
            for patch in sorted(patch_dir.glob("*.patch")):
                subprocess.run(["git", "apply", "--no-index", "--whitespace=nowarn", str(patch)],
                               cwd=output, env=env, check=True)
        for group in ("main", "test"):
            overlay = port / "src" / group / "java"
            for source in (output / group).rglob("*.java"):
                relative = source.relative_to(output / group)
                if (source.stem == "IntegratedServerSaveFlushMixin" or (overlay / relative).is_file() or
                        (relative.as_posix().startswith("com/example/client/render/") and
                         source.stem in REPLACED_RENDERERS)):
                    source.unlink()
                    continue
                code = source.read_text(encoding="utf-8")
                code = JAVA_TOKENS.sub(lambda m: RENAMES.get(m[0], m[0]), code)
                source.write_text(code, encoding="utf-8", newline="\n")
        if destination.exists():
            shutil.rmtree(destination)
        output.rename(destination)


if __name__ == "__main__":
    prepare(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
