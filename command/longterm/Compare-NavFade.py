"""Compare the nav rail's center alpha scanline against Qt Quick MultiEffect."""
import os
import struct
import sys
from pathlib import Path
os.environ.update(QSG_RHI_BACKEND="d3d11", QT_SCALE_FACTOR="1")
from PySide6.QtCore import Qt, QUrl, QEasingCurve, QPointF
from PySide6.QtGui import QGuiApplication, QImage
from PySide6.QtQuick import QQuickView
from PySide6.QtQml import QQmlComponent
import numpy as np

app = QGuiApplication([])
window = QQuickView()
window.setFlags(Qt.FramelessWindowHint | Qt.Tool | Qt.WindowDoesNotAcceptFocus)
window.setGeometry(-12000, -12000, 64, 200)
component = QQmlComponent(window.engine())
url = QUrl("qrc:/NavigationFade.qml")
component.setData(b"""
import QtQuick
import QtQuick.Effects
Rectangle {
    id: root
    width: 64; height: 200; color: "black"
    property real progress: 0
    Rectangle {
        anchors.fill: parent
        color: "white"
        layer.enabled: true
        layer.effect: MultiEffect {
            maskEnabled: true
            maskSource: edges
            maskThresholdMin: 0.5
            maskSpreadAtMin: 1
        }
    }
    Rectangle {
        id: edges
        anchors.fill: parent
        visible: false
        layer.enabled: true
        gradient: Gradient {
            GradientStop { position: 0; color: Qt.rgba(0,0,0,1-root.progress) }
            GradientStop { position: 0.2; color: "black" }
            GradientStop { position: 0.8; color: "black" }
            GradientStop { position: 1; color: Qt.rgba(0,0,0,root.progress) }
        }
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
curve.addCubicBezierSegment(QPointF(.34, .88), QPointF(.34, 1), QPointF(1, 1))
data = Path(sys.argv[1]).read_bytes()
assert len(data) == 61 * 208
parameters = 0
diffs = []
for i in range(61):
    progress = curve.valueForProgress(i / 60)
    row = data[i*208:(i+1)*208]
    parameters += sum(a != b for a,b in zip(struct.pack(">d", progress), row[:8]))
    root.setProperty("progress", progress)
    app.processEvents()
    image = window.grabWindow().convertToFormat(QImage.Format_RGBA8888)
    assert (image.width(), image.height()) == (64, 200)
    qt = np.frombuffer(image.bits(), dtype=np.uint8).reshape(200,64,4)[:,32,0].astype(int)
    actual = np.frombuffer(row[8:], dtype=np.uint8)
    if i in (0,30,60):
        print(i*5, qt[[0,20,100,180,199]], actual[[0,20,100,180,199]])
    diffs.append(abs(qt - actual))
window.close()
d = np.array(diffs)
print("parameter bytes different", parameters, "of 488")
print("scanline differences", np.count_nonzero(d), "of", d.size, "peak", d.max(), "center", np.count_nonzero(d[:,40:160]))
