"""Generate disposable Anvil *format* samples for CI, never playable worlds.

Each sample contains an actual uniform section. Inputs exercise negative coordinates,
both directory layouts, three codecs and an external chunk. Release checks use the
separate disposable Fabric-generated saves, never these storage fixtures.
"""
import gzip
from pathlib import Path
import struct
import zlib


def string(text):
    data = text.encode('ascii')
    return struct.pack('>H', len(data)) + data


def tag(kind, name, payload):
    return bytes([kind]) + string(name) + payload


def integer(name, value):
    return tag(3, name, struct.pack('>i', value))


def terrain(x, z):
    # Big-endian NBT, including typed non-empty lists and an actual block palette.
    stone = tag(8, 'Name', string('minecraft:stone')) + b'\0'
    palette = tag(9, 'palette', struct.pack('>Bi', 10, 1) + stone)
    biomes = tag(9, 'palette', struct.pack('>Bi', 8, 1) + string('minecraft:plains'))
    section = (tag(1, 'Y', b'\xfc') + tag(10, 'block_states', palette + b'\0')
               + tag(10, 'biomes', biomes + b'\0') + b'\0')
    return tag(10, '', integer('DataVersion', 3955) + integer('xPos', x) + integer('zPos', z)
               + integer('yPos', -4) + tag(8, 'Status', string('minecraft:full'))
               + tag(9, 'sections', struct.pack('>Bi', 10, 1) + section) + b'\0')


def generate(saves: Path):
    saves.mkdir(parents=True, exist_ok=False)
    for layout, rx, rz in [('region', -1, 0), ('dimensions/minecraft/overworld/region', 0, -2)]:
        directory = saves / 'format-only' / layout
        directory.mkdir(parents=True)
        sectors = bytearray(8192)
        for index, codec in [(0, 1), (1, 2), (512, 3), (1023, 130)]:
            x, z = rx*32 + index%32, rz*32 + index//32
            raw = terrain(x, z)
            data = {1: gzip.compress(raw, mtime=0), 2: zlib.compress(raw), 3: raw}[codec & 127]
            if codec & 128:
                (directory / f'c.{x}.{z}.mcc').write_bytes(data)
                data = b''
            payload = struct.pack('>IB', len(data)+1, codec) + data
            count = (len(payload)+4095)//4096
            location = (len(sectors)//4096 << 8) | count
            struct.pack_into('>I', sectors, index*4, location)
            sectors += payload.ljust(count*4096, b'\0')
        (directory / f'r.{rx}.{rz}.mca').write_bytes(sectors)
