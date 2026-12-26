"""Read actual in-game captures. Do not modify the screenshots."""
from PIL import Image

SHOTS = ('wall', 'motion', 'pause', 'resume')


def bands(path):
    # Camera is centred on a north-facing 7x4 wall. Allow the 16:10 tab's black bars,
    # the crosshair and the moving ribbon in the FFmpeg fixture.
    with Image.open(path) as shot:
        w, h = shot.size
        result = []
        for i, primary in enumerate((4, 2, 6, 1, 5, 3)):
            x = round(w * (.5 + (i - 2.5) * .075))
            count = 0
            for row in range(26, 44):
                rgb = shot.getpixel((x, round(h * row / 100)))[:3]
                value = sum(bit for bit, channel in zip((4, 2, 1), rgb) if channel > 100)
                if value == primary:
                    count += 1
            result.append(count)
    return result


def measure(folder, version, names=SHOTS):
    return {name: bands(folder / (version + '-film-' + name + '.png'))
            for name in names}


def visible(counts):
    return len(counts) == 6 and min(counts) >= 9


def verify_samples(samples):
    if set(samples) != set(SHOTS):
        raise AssertionError(f'incomplete set of screenshots: {samples}')
    for name in ('wall', 'motion', 'resume'):
        if not visible(samples[name]):
            raise AssertionError(f'{name} colour bars missing: {samples}')
    if len(samples['pause']) != 6 or sum(samples['pause']) >= 5:
        raise AssertionError(f'video visible during pause: {samples}')


def fresh_rejoin(times):
    """A retained CEF surface can pass all six bars with the old track.

    Use the actual screenshot request as the deadline, including on Vulkan.
    Browser phase notifications can arrive out of order via separate HTTP
    calls. Only enforce order for the signals with a causal dependency.
    """
    chain = ('resubscribe', 'videoOffer', 'videoSent', 'videoAnswer',
             'firstVideoFrame', 'viewPaint', 'worldFrame', 'shot')
    values = [times.get(key) for key in chain]
    return (all(type(t) is int and t >= 0 for t in values)
            and values == sorted(values)
            and times['videoAnswer'] <= times.get('videoTrack', -1) <= times['shot'])


def verify(folder, version):
    samples = measure(folder, version)
    verify_samples(samples)
    return samples


def transmitter(folder, version):
    """Count the mint lamp pixels on the handheld, excluding the HUD and other players."""
    counts = {}
    for state in ('live', 'off'):
        with Image.open(folder / (version + '-hand-' + state + '.png')) as shot:
            w, h = shot.size
            count = 0
            for y in range(round(.72*h), round(.80*h)):
                for x in range(round(.17*w), round(.26*w)):
                    r,g,b = shot.getpixel((x, y))[:3]
                    if g > 190 and g > r+75 and g > b+48:
                        count += 1
            counts[state] = count
    assert counts['live'] > counts['off'] + 10, counts
    return counts
