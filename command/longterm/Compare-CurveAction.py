"""Compare 60 Hz Android control transforms and alpha silhouettes with Qt Quick 6."""
import os
import struct
import sys
os.environ.update(QSG_RHI_BACKEND="d3d11", QT_SCALE_FACTOR="1")
from PySide6.QtCore import Qt, QUrl, QEasingCurve, QPointF
from PySide6.QtGui import QGuiApplication, QImage
from PySide6.QtQuick import QQuickView
from PySide6.QtQml import QQmlComponent
import numpy as np

app = QGuiApplication([])
window = QQuickView()
window.setFlags(Qt.FramelessWindowHint | Qt.Tool | Qt.WindowDoesNotAcceptFocus)
window.setGeometry(-12000, -12000, 120, 120)
component = QQmlComponent(window.engine())
url = QUrl("qrc:/CurveAction.qml")
component.setData(b"""
import QtQuick
Rectangle {
    width: 120
    height: 120
    color: "black"
    property real phase: 0
    Rectangle {
        anchors.right: parent.right
        anchors.bottom: parent.bottom
        width: 108 - 33 * parent.phase
        height: width
        radius: Math.min(width / 2, 27 + 10.5 * parent.phase)
        antialiasing: true
        color: "white"
    }
}
""", url)
if component.isError():
    raise RuntimeError(component.errorString())
root = component.create()
window.setContent(url, component, root)
window.show()
app.processEvents()
curve = QEasingCurve(QEasingCurve.Type.BezierSpline)
curve.addCubicBezierSegment(QPointF(.42, 1.67), QPointF(.21, .90), QPointF(1, 1))
with open(sys.argv[1], "rb") as stream:
    for opening, duration in [(True, 404), (False, 386)]:
        changed = []
        transforms = []
        for i in range(1 + (duration * 60 + 999) // 1000):
            ms, = struct.unpack(">i", stream.read(4))
            assert ms == min(duration, (i * 1000 + 30) // 60)
            def phase(delay):
                u = curve.valueForProgress(min(1, max(0, (ms - delay) / 350)))
                return u if opening else 1 - u
            p = phase(0)
            delays = [0, 18, 36, 54] if opening else [36, 24, 12, 0]
            expected = struct.pack(">5f", 45 * p, *(.72 + .28 * phase(t) for t in delays))
            actual = stream.read(20)
            transforms.append(sum(a != b for a, b in zip(actual, expected)))
            root.setProperty("phase", p)
            app.processEvents()
            image = window.grabWindow().convertToFormat(QImage.Format.Format_Grayscale8)
            assert (image.width(), image.height()) == (120, 120)
            ref = np.frombuffer(image.bits(), np.uint8)
            measured = np.frombuffer(stream.read(14400), np.uint8)
            changed.append(int(np.count_nonzero(ref != measured)))
        print("expand" if opening else "collapse", len(changed), "frames", sum(transforms),
              "transform bytes different", sum(changed), "pixels different", changed)
    assert not stream.read(1)
window.close()