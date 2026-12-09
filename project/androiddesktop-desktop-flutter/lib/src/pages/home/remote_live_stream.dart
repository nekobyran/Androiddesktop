import 'dart:async';
import 'dart:math' as math;

/// Reopens a live relay after EOF or a player error.
///
/// A transient wireless drop is retried with exponential backoff so a device
/// that is rebooting or switching networks is not hammered, while a stream that
/// produced frames resets to the fast retry delay.
class RemoteLiveStream {
  RemoteLiveStream({required this.open, required this.onError});

  static const Duration _initialRetry = Duration(milliseconds: 400);
  static const Duration _maxRetry = Duration(seconds: 5);

  final Future<void> Function(String uri) open;
  final void Function(Object error) onError;
  Timer? _retry;
  String? _uri;
  bool _disposed = false;
  Future<void> _pending = Future<void>.value();
  String? _reportedError;
  Duration _retryDelay = _initialRetry;

  void load(String uri) {
    if (_disposed) return;
    _retry?.cancel();
    _retry = null;
    _uri = uri;
    _retryDelay = _initialRetry;
    _pending = _pending.then((_) => _load(uri));
  }

  Future<void> _load(String uri) async {
    if (_disposed || _uri != uri) return;
    try {
      await open(uri);
    } catch (error) {
      if (!_disposed && _uri == uri) onPlayerError(error);
    }
  }

  void onCompleted(bool completed) {
    if (completed) _scheduleRetry();
  }

  void onPlayerError(Object error) {
    if (_disposed || _uri == null) return;
    final message = error.toString();
    if (_reportedError != message) {
      _reportedError = message;
      onError(error);
    }
    _scheduleRetry();
  }

  void onPosition(Duration position) {
    if (position <= Duration.zero) return;
    _reportedError = null;
    _retryDelay = _initialRetry;
  }

  void _scheduleRetry() {
    if (_disposed || _uri == null || _retry != null) return;
    final delay = _retryDelay;
    _retryDelay = Duration(
      milliseconds: math.min(
        _maxRetry.inMilliseconds,
        (delay.inMilliseconds * 2),
      ),
    );
    _retry = Timer(delay, () {
      _retry = null;
      final uri = _uri;
      if (uri != null) load(uri);
    });
  }

  void dispose() {
    _disposed = true;
    _retry?.cancel();
    _retry = null;
  }
}
