// Controlled sampling of Nyxuri 31d080c ConnectedRect and StateLayer.
// Use the shapes and timing only. No Quickshell or desktop services needed.
import QtQuick
Rectangle {
    id: root
    width: 128
    height: 64
    property int elapsed: 0
    property real layerOpacity: shade.opacity
    property color ink: "#ff000000"
    color: "#ffffffff"
    property real animatedCorner: 4
    topLeftRadius: animatedCorner
    topRightRadius: animatedCorner
    bottomLeftRadius: animatedCorner
    bottomRightRadius: animatedCorner
    AnimationController {
        progress: root.elapsed / 500
        animation: NumberAnimation {
            target: root; property: "animatedCorner"
            from: 4; to: 28; duration: 500
            easing.type: Easing.BezierSpline
            easing.bezierCurve: [0.38, 1.21, 0.22, 1, 1, 1]
        }
    }
    Rectangle {
        id: shade
        anchors.fill: parent
        radius: 28
        color: root.ink
        opacity: 0
    }
    AnimationController {
        progress: Math.min(root.elapsed / 450, 1)
        animation: SequentialAnimation {
            NumberAnimation {
                target: shade; property: "opacity"
                from: 0; to: 0.08; duration: 150
                easing.type: Easing.BezierSpline
                easing.bezierCurve: [0.31, 0.94, 0.34, 1, 1, 1]
            }
            NumberAnimation {
                target: shade; property: "opacity"
                from: 0.08; to: 0.1; duration: 150
                easing.type: Easing.BezierSpline
                easing.bezierCurve: [0.31, 0.94, 0.34, 1, 1, 1]
            }
            NumberAnimation {
                target: shade; property: "opacity"
                from: 0.1; to: 0; duration: 150
                easing.type: Easing.BezierSpline
                easing.bezierCurve: [0.31, 0.94, 0.34, 1, 1, 1]
            }
        }
    }
}