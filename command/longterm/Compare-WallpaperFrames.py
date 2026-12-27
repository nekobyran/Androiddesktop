"""Render Nyxuri's unmodified QSBs and compare opaque RGBA frames from Android PixelCopy."""
from pathlib import Path
import gzip
import os
import sys
import numpy as np

os.environ.update(QSG_RHI_BACKEND="d3d11", QT_SCALE_FACTOR="1")
from PySide6.QtCore import Qt, QUrl
from PySide6.QtGui import QGuiApplication, QImage
from PySide6.QtQuick import QQuickView
from PySide6.QtQml import QQmlComponent

root = Path(__file__).resolve().parents[2]
files = root / "test" / "longterm"
names = ["fade", "wipe", "disc", "stripes", "iris_bloom", "pixelate", "portal"]
width, height = 64, 40
times = [(n * 1000 + 30) // 60 for n in range(61)]
shape = (len(names), len(times), height, width, 4)

def render():
    app = QGuiApplication([])
    window = QQuickView()
    window.setFlags(Qt.FramelessWindowHint | Qt.Tool | Qt.WindowDoesNotAcceptFocus)
    window.setGeometry(-12000, -12000, width, height)
    sequence = np.empty(shape, np.uint8)
    for index, name in enumerate(names):
        shader = root / "test" / "shortterm" / ("wp_" + name + ".frag.qsb")
        if not shader.is_file():
            raise FileNotFoundError(shader)
        url = QUrl("qrc:/WallpaperTest.qml")
        component = QQmlComponent(window.engine())
        qml = """
import QtQuick
Item {
    id: scene
    width: 64
    height: 40
    property real phase: 0
    Rectangle {
        id: oldLayer
        anchors.fill: parent
        color: "#ff0000"
    }
    Item {
        id: newLayer
        anchors.fill: parent
        Repeater {
            model: 64
            Rectangle {
                required property int index
                width: 8
                height: 5
                x: (index % 8) * width
                y: Math.floor(index / 8) * height
                color: (index + Math.floor(index / 8)) % 2 ? "#00ffff" : "#0000ff"
            }
        }
    }
    ShaderEffectSource {
        id: previous
        sourceItem: oldLayer
        hideSource: true
        live: true
        mipmap: false
        recursive: false
        textureSize: Qt.size(scene.width, scene.height)
    }
    ShaderEffectSource {
        id: incoming
        sourceItem: newLayer
        hideSource: true
        live: true
        mipmap: false
        recursive: false
        textureSize: Qt.size(scene.width, scene.height)
    }
    ShaderEffect {
        anchors.fill: parent
        property variant source1: previous
        property variant source2: incoming
        property real progress: scene.phase
        property real smoothness: 0.1
        property real direction: 1
        property real aspectRatio: width / height
        property real centerX: CENTERX
        property real centerY: CENTERY
        property real stripeCount: 11
        property real angle: 37
        property real fillMode: 2
        property vector4d fillColor: Qt.vector4d(0, 0, 0, 1)
        property real imageWidth1: width
        property real imageHeight1: height
        property real imageWidth2: width
        property real imageHeight2: height
        property real screenWidth: width
        property real screenHeight: height
        fragmentShader: "SHADER"
    }
}
"""
        qml = qml.replace("SHADER", QUrl.fromLocalFile(str(shader)).toString())
        qml = qml.replace("CENTERX", "0.5" if name == "iris_bloom" else "0.375")
        qml = qml.replace("CENTERY", "0.5" if name == "iris_bloom" else "0.625")
        component.setData(qml.encode(), url)
        if component.isError():
            raise RuntimeError(component.errorString())
        item = component.create()
        window.setContent(url, component, item)
        window.show()
        app.processEvents()
        for n, ms in enumerate(times):
            item.setProperty("phase", ms / 1000)
            app.processEvents()
            img = window.grabWindow().convertToFormat(QImage.Format.Format_RGBA8888)
            assert (img.width(), img.height()) == (width, height)
            sequence[index, n] = np.frombuffer(img.bits(), np.uint8).reshape(height, width, 4)
        first = sequence[index, 0]
        last = sequence[index, -1]
        assert np.all(first == [255, 0, 0, 255]), (name, first[0, 0])
        assert np.all(last[:, :, 2] == 255) and np.all(last[:, :, 0] == 0), (name, last[0, 0])
        assert np.unique(last[:, :, 1]).size == 2
        print(name, "61 frames", flush=True)
    window.close()
    sequence.tofile(files / "wallpaper175-qt.rgba")

def compare():
    def archive(name):
        with gzip.open(files / name, "rb") as stream:
            return np.frombuffer(stream.read(), np.uint8).reshape(shape)

    if sys.argv[1] == "compat":
        reference = archive("wallpaper-qt.rgba.gz")
        actual = archive("wallpaper-compat.rgba.gz")
    else:
        reference = np.fromfile(files / "wallpaper175-qt.rgba", np.uint8).reshape(shape)
        actual = np.fromfile(files / "wallpaper175-android.rgba", np.uint8).reshape(shape)
    if sys.argv[1] == "edges":
        actual[[0, 5]] = np.fromfile(files / "edges175.rgba", np.uint8).reshape((2,) + shape[1:])
    total = 0
    max_delta = 0
    for i, name in enumerate(names):
        diff = np.abs(reference[i].astype(np.int16) - actual[i])
        total += np.count_nonzero(diff)
        max_delta = max(max_delta, diff.max())
        pixels = diff.max(axis=3)
        print(name, "frames", np.count_nonzero(pixels.max(axis=(1, 2))),
              "pixels", np.count_nonzero(pixels), "bytes", np.count_nonzero(diff),
              "peak", diff.max(), "over1", np.count_nonzero(pixels > 1),
              "abs", diff.sum(), "ends", np.count_nonzero(pixels[[0, -1]]))
    print("different bytes", total, "of", reference.size, "peak", max_delta)
    if sys.argv[1] == "compat":
        assert np.array_equal(reference[:, [0, -1]], actual[:, [0, -1]])
        for name, source, rendered in zip(names, reference, actual):
            assert np.any(rendered[30] != rendered[0]), name
            assert np.any(rendered[30] != rendered[-1]), name

if sys.argv[1] == "render":
    render()
else:
    compare()
