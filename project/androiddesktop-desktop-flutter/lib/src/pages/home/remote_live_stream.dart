import 'dart:async';

/// Reopens a live relay after EOF or a player error.
class RemoteLiveStream {
  RemoteLiveStream({required this.open, required this.onError});

  final Future<void> Function(String uri) open;
  final void Function(Object error) onError;
  Timer? _retry;
  String? _uri;
  bool _disposed = false;
  Future<void> _pending = Future<void>.value();
  String? _reportedError;

  void load(String uri) {
    if (_disposed) return;
    _retry?.cancel();
    _retry = null;
    _uri = uri;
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
    if (position > Duration.zero) _reportedError = null;
  }

  void _scheduleRetry() {
    if (_disposed || _uri == null || _retry != null) return;
    _retry = Timer(const Duration(seconds: 1), () {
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
