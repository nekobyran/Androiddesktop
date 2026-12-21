import QtQuick
Rectangle {
    id: bar
    width: 180
    height: 56
    radius: 28
    property int elapsed: 0
    property color foreground
    Rectangle {
        id: feedback
        anchors.fill: parent
        radius: bar.radius
        color: bar.foreground
        opacity: 0
    }
    component FeedbackStep: NumberAnimation {
        target: feedback
        property: "opacity"
        duration: 150
        easing.type: Easing.BezierSpline
        easing.bezierCurve: [0.31, 0.94, 0.34, 1, 1, 1]
    }
    AnimationController {
        progress: bar.elapsed / 450
        animation: SequentialAnimation {
            FeedbackStep { from: 0; to: 0.08 }
            FeedbackStep { from: 0.08; to: 0.10 }
            FeedbackStep { from: 0.10; to: 0 }
        }
    }
}