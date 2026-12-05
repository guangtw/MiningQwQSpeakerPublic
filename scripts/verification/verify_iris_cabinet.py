"""Exercise the 26.3 cabinet transform on an OpenGL driver (requires moderngl and numpy)."""
from pathlib import Path

import moderngl
import numpy as np


ROOT = Path(__file__).resolve().parents[2]
SHADER = ROOT / "ports/26.3/src/main/resources/assets/miningqwq/shaders/field/iris_cabinet.comp"


def main():
    ctx = moderngl.create_standalone_context(require=330)
    shader = ctx.compute_shader(SHADER.read_text(encoding="utf-8"))
    # A box face, a slanted cone facet and a thin grille strip. UVs follow FIELD's corner order.
    points = np.array([
        [[0, 0, 0], [0, 1, 0], [1, 1, 0], [1, 0, 0]],
        [[1, 2, 3], [2, 2, 4], [2, 1, 4], [1, 1, 3]],
        [[0, 0, 0], [.7, .3, 0], [.7, .3, .001], [0, 0, .001]],
    ], dtype="f4")
    normal = np.cross(points[:, 2]-points[:, 0], points[:, 3]-points[:, 1])
    normal /= np.linalg.norm(normal, axis=1, keepdims=True)
    tangent = points[:, 1]-points[:, 0]
    tangent /= np.linalg.norm(tangent, axis=1, keepdims=True)
    source = np.arange(points.size // 3 * 13, dtype="u4").reshape(-1, 13)
    source[:, :3] = points.reshape(-1, 3).view("u4")
    source[:, 11] |= np.uint32(0x81000000)
    source[:, 12] |= np.uint32(0x0f000000)
    colors = np.array([0x00A06040, 0xFF453025, 0x00363938], dtype="u4")
    metadata = np.column_stack((normal.view("u4"), colors))
    output = ctx.buffer(reserve=source.nbytes)
    template = ctx.buffer(source.tobytes())
    lighting = ctx.buffer(metadata.tobytes())
    for i, buf in enumerate((template, output, lighting)):
        buf.bind_to_storage_buffer(i)

    for degrees, shift, sun in [(0, (0, 0, 0), 1), (90, (7, -.5, -12), .25), (-32, (-25, 4.25, 2), 0)]:
        a = np.deg2rad(degrees)
        c, s = np.cos(a), np.sin(a)
        model = np.eye(4, dtype="f4")
        model[:3, :3] = [[c, 0, s], [0, 1, 0], [-s, 0, c]]
        model[:3, 3] = shift
        shader["model"].write(model.T.copy().tobytes())
        shader["count"].value = len(source)
        shader["localBlock"].value = (0, 0, 0)
        shader["relight"].value = 1
        neg, pos = [.6, .5, .8], [.7, 1, .8]
        shader["negativeAndBrightness"].value = (*neg, .75)
        shader["positiveAndSun"].value = (*pos, sun)
        shader["sunDirection"].value = (.8, .6, 0)
        shader.run(group_x=(len(source)+63)//64)
        ctx.memory_barrier()
        data = np.frombuffer(output.read(), dtype="u4").reshape(-1, 13)
        expected = points.reshape(-1, 3) @ model[:3, :3].T + model[:3, 3]
        np.testing.assert_allclose(data[:, :3].copy().view("f4"), expected, atol=3e-6)
        for offset, axis in [(7, normal), (11, tangent)]:
            packed = data[:, offset].copy().view("i1").reshape(-1, 4)
            np.testing.assert_allclose(packed[:, :3], (axis @ model[:3, :3].T).repeat(4, axis=0)*127, atol=1.01)
            np.testing.assert_array_equal(data[:, offset] >> 24, source[:, offset] >> 24)
        for i in (4, 5, 6, 8, 9, 10):
            np.testing.assert_array_equal(data[:, i], source[:, i])
        mid = (((.5-expected)*64).astype("i4") & 255).astype("u4")
        np.testing.assert_array_equal(data[:, 12], mid[:, 0] | mid[:, 1]<<8 | mid[:, 2]<<16 | (source[:, 12]&0xff000000))
        shade = np.sum(normal**2 * np.where(normal >= 0, pos, neg), axis=1)
        diffuse = np.where(colors>>24, np.minimum(1.28, shade*(1-.27*sun)+.68*sun*np.maximum(0, normal@[.8, .6, 0])), shade)
        rgb = (colors[:, None] >> np.array([16, 8, 0], dtype="u4")) & 255
        expected_rgb = np.floor(np.minimum(255, rgb*diffuse[:, None]*.75)+.5).repeat(4, axis=0)
        actual_rgb = (data[:, 3:4] >> np.array([0, 8, 16], dtype="u4")) & 255
        np.testing.assert_allclose(actual_rgb, expected_rgb, atol=1)
    print(f"Cabinet position, normal, tangent, light, midBlock and material passed on {ctx.info['GL_RENDERER']}")


if __name__ == "__main__":
    main()
