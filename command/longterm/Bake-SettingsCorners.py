"""Render Qt uniform integer-radius masks for state layers and search highlights."""
from pathlib import Path
from PySide6.QtGui import QImage, QPainter
from PySide6.QtCore import Qt, QRectF
import numpy as np
import io
import struct


def coverage(radius):
    side = 2 * radius
    rect = QRectF(0, 0, side, side)
    img = QImage(side, side, QImage.Format_ARGB32_Premultiplied)
    img.fill(0)
    with QPainter(img) as painter:
        painter.setRenderHint(QPainter.Antialiasing)
        painter.setBrush(Qt.white)
        painter.setPen(Qt.NoPen)
        painter.drawRoundedRect(rect, radius, radius)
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
    offsets = []
    data = io.BytesIO()
    for radius in range(1, 113):
        offsets.append(data.tell())
        write_mask(data, coverage(radius))
    output.write_bytes(struct.pack(">112I", *offsets) + data.getvalue())
