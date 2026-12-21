// Layout model from Nyxuri 31d080c ThemePage and ShortcutKeycap.
// Numeric measurements use physical pixels at the requested density.
import QtQuick

Flow {
    id: root
    property real scaleFactor: 1
    property int available: 300
    width: Math.round(available * scaleFactor)
    spacing: 8 * scaleFactor
    Repeater {
        model: ["Super", "⌘"]
        delegate: Item {
            required property string modelData
            width: 84 * root.scaleFactor
            height: 56 * root.scaleFactor
            Rectangle {
                anchors.centerIn: parent
                width: Math.max(30 * root.scaleFactor, label.implicitWidth + 14 * root.scaleFactor)
                height: 32 * root.scaleFactor
                radius: 5 * root.scaleFactor
                Text {
                    id: label
                    anchors.centerIn: parent
                    text: parent.parent.modelData
                    font.family: "JetBrains Mono"
                    font.pixelSize: 16 * root.scaleFactor
                    renderType: Text.NativeRendering
                }
            }
        }
    }
}