"""Compare a superKeySelectionAndGeometry export with the Nyxuri keycap layout."""
import os
import sys
import struct
import math
import pathlib
os.environ['QT_QPA_PLATFORM']='offscreen'
from PySide6.QtCore import QUrl,QMetaObject
from PySide6.QtGui import QGuiApplication,QFontDatabase
from PySide6.QtQuick import QQuickView
app=QGuiApplication([])
assert QFontDatabase.addApplicationFont('app/src/main/assets/fonts/JetBrainsMono.ttf')>=0
v=QQuickView()
v.setSource(QUrl.fromLocalFile(str(pathlib.Path("test/longterm/ShortcutKeycap.qml").resolve())))
root=v.rootObject()
v.show()
f=open(sys.argv[1],"rb")
different=set()
count=0
for dpi in [160,240,320]:
    root.setProperty('scaleFactor',dpi/160)
    for width in [120,175,176,300]:
        root.setProperty('available',width)
        QMetaObject.invokeMethod(root,"forceLayout")
        app.processEvents()
        items=[i for i in root.childItems() if i.width()>0][:2]
        assert len(items)==2
        for i,b in enumerate(items):
            key=b.childItems()[0]
            for name,item in [('button',b),('key',key)]:
                qt=tuple(math.floor(k+0.5) for k in [item.x(),item.y(),item.width(),item.height()])
                android=f.read(16)
                if android!=struct.pack('>iiii',*qt):
                    different.add((dpi,name,i,qt,struct.unpack('>iiii',android)))
                    count+=1
assert not f.read()
f.close()
print("mismatched rectangles",count,"of 48")
for k in sorted(different)[:12]:print(k)
v.close()
if count:
    raise SystemExit(1)