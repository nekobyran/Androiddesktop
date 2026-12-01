import Cocoa
import FlutterMacOS

class MainFlutterWindow: NSWindow {
  override func awakeFromNib() {
    // Forward the real process command line (for example
    // `--android-app <device> <package> <user> [--usb <serial>]`) to the Dart
    // entrypoint, so a shortcut that starts this app opens the requested
    // Android app window instead of the home page.
    let arguments = Array(CommandLine.arguments.dropFirst())
    let project = FlutterDartProject(precompiledDartBundle: nil)
    project.dartEntrypointArguments = arguments
    let flutterViewController = FlutterViewController(project: project)

    // A standalone Android app window is a fixed-size device surface. Only the
    // connection manager keeps normal system resize. AppKit disables the zoom
    // button for a non-resizable window, which is this mode's platform limit.
    if arguments.first == "--android-app" {
      styleMask.remove(.resizable)
    }

    let windowFrame = self.frame
    self.contentViewController = flutterViewController
    self.setFrame(windowFrame, display: true)

    RegisterGeneratedPlugins(registry: flutterViewController)

    super.awakeFromNib()
  }
}
