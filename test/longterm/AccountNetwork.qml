import QtQuick

// Only the account network background, isolated from the native ripple and label.
Rectangle {
    id: root
    property color ink
    property int elapsed: 0
    property real layerOpacity: shade.opacity
    Rectangle {
        id: shade
        anchors.fill: parent
        radius: height / 2
        color: root.ink
        opacity: 0
    }
    AnimationController {
        progress: root.elapsed / 450
        animation: SequentialAnimation {
            NumberAnimation {
                target: shade
                property: "opacity"
                from: 0
                to: 0.5
                duration: 150
                easing.type: Easing.BezierSpline
                easing.bezierCurve: [0.31, 0.94, 0.34, 1, 1, 1]
            }
            NumberAnimation {
                target: shade
                property: "opacity"
                from: 0.5
                to: 0.7
                duration: 150
                easing.type: Easing.BezierSpline
                easing.bezierCurve: [0.31, 0.94, 0.34, 1, 1, 1]
            }
            NumberAnimation {
                target: shade
                property: "opacity"
                from: 0.7
                to: 0
                duration: 150
                easing.type: Easing.BezierSpline
                easing.bezierCurve: [0.31, 0.94, 0.34, 1, 1, 1]
            }
        }
    }
}