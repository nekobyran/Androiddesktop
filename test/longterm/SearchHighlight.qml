import QtQuick

// SettingsSearchAnchor and Metrics on the pinned Nyxuri revision, 2 px per dp.
Rectangle {
    id: root
    width: 240
    height: 112
    property int elapsed: 0
    property color ink
    Rectangle {
        id: shade
        anchors.fill: parent
        radius: 17 * 0.85 * 2
        color: Qt.rgba(root.ink.r, root.ink.g, root.ink.b, 0.10)
        border.width: 2
        border.color: Qt.rgba(root.ink.r, root.ink.g, root.ink.b, 0.38)
        opacity: 0
    }
    AnimationController {
        // AnimationController truncates to integer milliseconds. Use the middle
        // of the millisecond so floating point division cannot step back one tick.
        progress: Math.min(1, (root.elapsed + 0.5) / 1300)
        animation: SequentialAnimation {
            NumberAnimation {
                target: shade
                property: "opacity"
                from: 0
                to: 1
                duration: 200
            }
            PauseAnimation { duration: 900 }
            NumberAnimation {
                target: shade
                property: "opacity"
                from: 1
                to: 0
                duration: 200
            }
        }
    }
}
