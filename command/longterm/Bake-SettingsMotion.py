"""Bake Nyxuri settings easing functions with Qt 6.10.2, without a runtime Qt dependency."""
from pathlib import Path
import struct
from PySide6.QtCore import QEasingCurve, QPointF

output = Path(__file__).resolve().parents[2] / "app/src/main/assets/settings-motion.dat"
curves = [
    (350, (0.42, 1.67), (0.21, 0.90)),
    (200, (0.34, 0.80), (0.34, 1.00)),
    (150, (0.31, 0.94), (0.34, 1.00)),
    (500, (0.38, 1.21), (0.22, 1.00)),
    (200, (0.0, 0.0), (0.0, 1.0)),
    # DefaultLock, DefaultLockContent and CaelestiaLock in Nyxuri 31d080c
    (850, (0.2, 0.0), (0.0, 1.0)),
    (300, (0.3, 0.0), (1.0, 1.0)),
    (380, (0.4, 0.0), (0.2, 1.0)),
    (460, (0.16, 1.0), (0.3, 1.0)),
    (240, (0.3, 0.0), (0.8, 0.15)),
    (360, (0.4, 0.0), (0.2, 1.0)),
    (350, (0.3, 0.0), (1.0, 1.0)),
    (400, (0.2, 0.0), (0.0, 1.0)),
    (600, (0.2, 0.0), (0.0, 1.0)),
    (400, (0.0, 0.0), (0.0, 1.0)),
    (200, (0.2, 0.0), (0.0, 1.0)),
    # VerticalFadeFlickable, Animations.expressiveSlowEffects
    (300, (0.34, 0.88), (0.34, 1.0)),
    # PersonalizationConfig.transitionBezierCurve, maximum duration 5000 ms
    (5000, (0.43, 1.19), (1.0, 0.4)),
]
with output.open("wb") as stream:
    for duration, start, end in curves:
        curve = QEasingCurve(QEasingCurve.Type.BezierSpline)
        curve.addCubicBezierSegment(QPointF(*start), QPointF(*end), QPointF(1, 1))
        stream.write(struct.pack(">i", duration))
        for ms in range(duration + 1):
            stream.write(struct.pack(">d", curve.valueForProgress(ms / duration)))
