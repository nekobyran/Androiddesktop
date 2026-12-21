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
    # StyledButtonGroup uses elementResize, the two segments of Animations.emphasized.
    curve = QEasingCurve(QEasingCurve.Type.BezierSpline)
    curve.addCubicBezierSegment(QPointF(.05, 0), QPointF(.1333, .06), QPointF(.1667, .4))
    curve.addCubicBezierSegment(QPointF(.2083, .82), QPointF(.25, 1), QPointF(1, 1))
    stream.write(struct.pack(">i", 300))
    for ms in range(301):
        stream.write(struct.pack(">d", curve.valueForProgress(ms / 300)))
    # clickBounce uses the default spatial spline, sampled at its own 400 ms duration.
    bounce = QEasingCurve(QEasingCurve.Type.BezierSpline)
    bounce.addCubicBezierSegment(QPointF(.38, 1.21), QPointF(.22, 1), QPointF(1, 1))
    stream.write(struct.pack(">i", 400))
    for ms in range(401):
        stream.write(struct.pack(">d", bounce.valueForProgress(ms / 400)))
