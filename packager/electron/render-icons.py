#!/usr/bin/env python3
"""Regenerate the icons in icons/ from packager/flatpak/peergos.svg.

Development only, like the GTK host's --render-icon was: it needs GdkPixbuf to
rasterise the SVG and Pillow to write the PNGs, and neither is present in the
flatpak build. The PNGs it produces are committed, so the build just installs
them.

The tray icon is the tower of the Peergos logo, as tall as the icon, with the
Sync page's disc for the state in its corner: the page's colour and the page's
sign, so the two agree and a state can be told by its shape as well as by its
colour. There is an icon for the no-pairs state too: with no sync pairs there is
no disc, but the icon itself must stay, since it is the only way back into a
hidden window and the only way to quit.

Each is drawn twice. A panel that wants 16 pixels - Ubuntu's and XFCE's at their
default size - would blur the sign away shrinking the large one, so it gets a
drawing of its own with a larger disc and a heavier sign.

    ./render-icons.py
"""
import os
import sys

import gi

gi.require_version("GdkPixbuf", "2.0")
from gi.repository import GdkPixbuf, Gio, GLib
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
SVG = os.path.join(HERE, os.pardir, "flatpak", "peergos.svg")
OUT = os.path.join(HERE, "icons")

WINDOW_SIZE = 512
# The tower alone is 18 units tall in a logo of 28: the square it is cropped to,
# as left, top and side, so that it stands as tall as the icon.
LOGO_BOX = 'viewBox="4 0 28 28"'
TOWER_BOX = (8.0, 3.45, 20.0)

# Per size in pixels: the disc's radius and its white ring's width in the units
# above, the sign's share of the disc, and the sign's stroke on its own grid.
TRAY_SIZES = {
    44: (5.1, 0.75, 0.62, 3.4),
    # a 9 pixel disc in a 1 pixel ring, centred on a pixel
    16: (5.625, 1.25, 0.7, 4.4),
}

# The Sync page's colour and sign for each state, the sign on the page's 24 unit
# grid. Pending and error lose the page's circle, which the disc already is, and
# the pause bars stand a unit further apart, to stay two bars at 16 pixels.
DISCS = {
    "synced": ("#146b57", '<path d="M20 6 9 17l-5-5"/>'),
    "syncing": ("#3495f5", '<path d="M21 12a9 9 0 1 1-3-6.7"/><path d="M21 4v5h-5"/>'),
    "paused": ("#b45309", '<path d="M8 5.5v13M16 5.5v13"/>'),
    "pending": ("#566571", '<path d="M12 5v7.6l4.6 3"/>'),
    "error": ("#f15151", '<path d="M12 4.5v9"/><path d="M12 19.2v.01"/>'),
    "idle": None,
}


def rasterise(svg, size):
    """An SVG as a square RGBA image, letterboxed if it is not square."""
    stream = Gio.MemoryInputStream.new_from_bytes(GLib.Bytes.new(svg.encode()))
    pixbuf = GdkPixbuf.Pixbuf.new_from_stream_at_scale(stream, size, size, True, None)
    if not pixbuf.get_has_alpha():
        pixbuf = pixbuf.add_alpha(False, 0, 0, 0)
    width, height = pixbuf.get_width(), pixbuf.get_height()
    stride = pixbuf.get_rowstride()
    raw = bytes(pixbuf.get_pixels())
    rows = b"".join(raw[y * stride:y * stride + width * 4] for y in range(height))
    logo = Image.frombytes("RGBA", (width, height), rows)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    canvas.paste(logo, ((size - width) // 2, (size - height) // 2))
    return canvas


def with_disc(logo, disc, radius, ring, share, stroke):
    """The tower, with the disc ringed in white for contrast in the bottom right."""
    left, top, side = TOWER_BOX
    if LOGO_BOX not in logo:
        raise ValueError("the logo is no longer drawn in " + LOGO_BOX)
    tower = logo.replace(LOGO_BOX, 'viewBox="%s %s %s %s"' % (left, top, side, side))
    if disc is None:
        return tower
    colour, sign = disc
    x, y = left + side - radius - ring, top + side - radius - ring
    scale = radius * 2 * share / 24
    badge = ('<circle cx="%s" cy="%s" r="%s" fill="#fff"/><circle cx="%s" cy="%s" r="%s" fill="%s"/>'
             '<g transform="translate(%s %s) scale(%s)" fill="none" stroke="#fff" stroke-width="%s"'
             ' stroke-linecap="round" stroke-linejoin="round">%s</g>'
             % (x, y, radius + ring, x, y, radius, colour, x - 12 * scale, y - 12 * scale, scale, stroke, sign))
    return tower.replace("</svg>", badge + "</svg>")


def main():
    os.makedirs(OUT, exist_ok=True)
    logo = open(SVG).read()
    for state, disc in DISCS.items():
        for size, shape in TRAY_SIZES.items():
            # the large one keeps the name it had when it was the only one
            path = os.path.join(OUT, "tray-" + state + ("" if size == 44 else "-" + str(size)) + ".png")
            rasterise(with_disc(logo, disc, *shape), size).save(path)
            print("wrote " + path)
    path = os.path.join(OUT, "peergos.png")
    rasterise(logo, WINDOW_SIZE).save(path)
    print("wrote " + path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
