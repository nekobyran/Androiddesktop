import 'package:flutter/services.dart';

/// Platform channel for the native Windows close request of an Android app
/// window. Kept outside the page layer so widgets stay presentation-only.
class AndroidAppClosePlatform {
  const AndroidAppClosePlatform();

  static const MethodChannel _channel = MethodChannel('app/android_app_close');

  void setHandler(Future<Object?> Function(MethodCall call)? handler) {
    _channel.setMethodCallHandler(handler);
  }
}
