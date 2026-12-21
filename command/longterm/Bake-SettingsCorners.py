"""Bake theme-independent quarter-circle coverage with Qt 6.10.2's raster painter."""
from pathlib import Path
from PySide6.QtGui import QImage, QPainter, QPainterPath
from PySide6.QtCore import Qt, QRectF
import numpy as np
import io
import struct


def coverage(radius, uniform):
    size = int(np.ceil(radius))
    side = 2 * size
    rect = QRectF(0, 0, side, side)
    img = QImage(side, side, QImage.Format_ARGB32_Premultiplied)
    img.fill(0)
    with QPainter(img) as painter:
        painter.setRenderHint(QPainter.Antialiasing)
        painter.setBrush(Qt.white)
        painter.setPen(Qt.NoPen)
        if uniform:
            painter.drawRoundedRect(rect, radius, radius)
        else:
            path = QPainterPath()
            path.moveTo(side - radius, 0)
            d = 2 * radius
            for x, y, angle in [(side-d, 0, 90), (side-d, side-d, 0),
                                (0, side-d, -90), (0, 0, -180)]:
                path.arcTo(QRectF(x, y, d, d), angle, -90)
            path.closeSubpath()
            painter.drawPath(path)
    return np.frombuffer(img.bits(), dtype=np.uint8).reshape(side, side, 4)[:, :, 3].copy()


def write_mask(stream, mask):
    # Store only the transition between clear and opaque spans in each scanline.
    for half in np.split(mask, 2):
        for row in half:
            start = int(np.argmax(row != 0))
            end = len(row) - int(np.argmax(row[::-1] != 0))
            solid = np.flatnonzero(row == 255)
            left, right = (solid[0], solid[-1] + 1) if solid.size else (end, end)
            stream.write(bytes((start, left, right, end)))
            stream.write(row[start:left].tobytes())
            stream.write(row[right:end].tobytes())


if __name__ == "__main__":
    output = Path(__file__).resolve().parents[2] / "app/src/main/assets/settings-corners.dat"
    masks = {}
    offsets = []
    data = io.BytesIO()
    def add(radius, uniform=False):
        block = io.BytesIO()
        write_mask(block, coverage(radius, uniform))
        value = block.getvalue()
        if value not in masks:
            masks[value] = data.tell()
            data.write(value)
        offsets.append(masks[value])

    for step in range(1, 32 * 256 + 1):
        add(step / 256)
    for step in range(32 * 32 + 1, 112 * 32 + 1):
        add(step / 32)
    for radius in range(1, 113):
        add(radius, True)
    with output.open("wb") as stream:
        stream.write(struct.pack(f">{len(offsets)}I", *offsets))
        stream.write(data.getvalue())
