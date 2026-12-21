import QtQuick

// Controlled two-phase replay of the middle segment of StyledButtonGroup.
// The press ends at 100 ms. Selection leaves the radius animation uninterrupted.
Item {
    id: root
    width: 256
    height: 60
    property real density: 1.5
    property int elapsed: 0
    property bool released: false
    property int initialWidth: 100
    property int finalWidth: 100
    property color inactive
    property color inactiveInk
    property color active
    property color activeInk
    property color pressed: Qt.rgba(
        inactive.r * .54 + inactiveInk.r * .46,
        inactive.g * .54 + inactiveInk.g * .46,
        inactive.b * .54 + inactiveInk.b * .46, 1)
    property var resize: [.05, 0, .1333, .06, .1667, .4, .2083, .82, .25, 1, 1, 1]
    property var spatial: [.38, 1.21, .22, 1, 1, 1]
    property var effects: [.34, .80, .34, 1, 1, 1]
    property real atWidth: initialWidth
    property real atScale: 1
    property color atFill: inactive
    property real afterWidth: initialWidth
    property real afterScale: 1
    property color afterFill: inactive
    property color ink: inactiveInk
    property real roundness: 6
    Rectangle {
        id: surface
        width: Math.round(root.elapsed < 100 ? root.atWidth : root.afterWidth)
        height: root.height
        scale: root.elapsed < 100 ? root.atScale : root.afterScale
        color: root.elapsed < 100 ? root.atFill : root.afterFill
        topLeftRadius: root.roundness * root.density
        topRightRadius: topLeftRadius
        bottomLeftRadius: topLeftRadius
        bottomRightRadius: topLeftRadius
        antialiasing: true
    }
    AnimationController {
        progress: Math.min(1, (root.elapsed + .5) / 300)
        animation: NumberAnimation {
            target: root
            property: "roundness"
            duration: 300
            from: 6
            to: 20
            easing.type: Easing.BezierSpline
            easing.bezierCurve: root.resize
        }
    }
    AnimationController {
        progress: (Math.min(100, root.elapsed) + .5) / 400
        animation: ParallelAnimation {
            NumberAnimation {
                target: root
                property: "atWidth"
                from: root.initialWidth
                to: root.initialWidth + 10 * root.density
                duration: 300
                easing.type: Easing.BezierSpline
                easing.bezierCurve: root.resize
            }
            NumberAnimation {
                target: root
                property: "atScale"
                from: 1
                to: .97
                duration: 400
                easing.type: Easing.BezierSpline
                easing.bezierCurve: root.spatial
            }
            ColorAnimation {
                target: root
                property: "atFill"
                from: root.inactive
                to: root.pressed
                duration: 200
                easing.type: Easing.BezierSpline
                easing.bezierCurve: root.effects
            }
        }
    }
    Loader {
        active: root.released
        sourceComponent: AnimationController {
        progress: Math.min(1, Math.max(0, (root.elapsed - 100 + .5) / 400))
        animation: ParallelAnimation {
            NumberAnimation {
                target: root
                property: "afterWidth"
                from: root.atWidth
                to: root.finalWidth
                duration: 300
                easing.type: Easing.BezierSpline
                easing.bezierCurve: root.resize
            }
            NumberAnimation {
                target: root
                property: "afterScale"
                from: root.atScale
                to: 1
                duration: 400
                easing.type: Easing.BezierSpline
                easing.bezierCurve: root.spatial
            }
            ColorAnimation {
                target: root
                property: "afterFill"
                from: root.atFill
                to: root.active
                duration: 200
                easing.type: Easing.BezierSpline
                easing.bezierCurve: root.effects
            }
            ColorAnimation {
                target: root
                property: "ink"
                from: root.inactiveInk
                to: root.activeInk
                duration: 200
                easing.type: Easing.BezierSpline
                easing.bezierCurve: root.effects
            }
        }
        }
    }
}
