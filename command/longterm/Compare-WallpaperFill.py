"""Compare the seven Nyxuri fill modes with Qt Quick Image, at density 1."""
import os
from pathlib import Path
import sys

os.environ.update(QSG_RHI_BACKEND="d3d11", QT_SCALE_FACTOR="1")
import numpy as np
from PIL import Image
from PySide6.QtCore import Qt, QUrl
from PySide6.QtGui import QGuiApplication, QImage
from PySide6.QtQuick import QQuickView
from PySide6.QtQml import QQmlComponent

app = QGuiApplication([])
view = QQuickView()
view.setFlags(Qt.FramelessWindowHint | Qt.Tool | Qt.WindowDoesNotAcceptFocus)
view.setGeometry(-12000, -12000, 96, 560)
modes = ["Stretch", "PreserveAspectFit", "PreserveAspectCrop", "Tile", "TileVertically", "TileHorizontally", "Pad"]
source = QUrl.fromLocalFile(str(Path(sys.argv[1]).resolve())).toString()
parts = ['import QtQuick', 'Rectangle { width:96; height:560; color:"black"']
for index, mode in enumerate(modes):
    parts.append('Image { width:96; height:80; y:%d; clip:true; smooth:false; fillMode:Image.%s; source:"%s" }'
                 % (index * 80, mode, source))
parts.append("}")
url = QUrl("qrc:/Fill.qml")
component = QQmlComponent(view.engine())
component.setData("\n".join(parts).encode(), url)
if component.isError():
    raise RuntimeError(component.errorString())
root = component.create()
view.setContent(url, component, root)
view.show()
app.processEvents()
frame = view.grabWindow().convertToFormat(QImage.Format_RGBA8888)
view.hide()
assert (frame.width(), frame.height()) == (96, 560)
qt = np.frombuffer(frame.bits(), dtype=np.uint8).reshape(560, 96, 4)
android = np.asarray(Image.open(sys.argv[2]).convert("RGBA"))
assert android.shape == qt.shape
for mode, delta in zip(modes, np.split(abs(qt.astype(int) - android), 7)):
    print(mode, "pixel differences", int(np.count_nonzero(delta.max(axis=2))), "peak", int(delta.max()))
