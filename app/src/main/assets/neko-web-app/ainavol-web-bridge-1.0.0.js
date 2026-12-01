// SPDX-License-Identifier: MIT
// Ainavol upstream Web Bridge 1.0.0; authority belongs to the host.
(function (root) {
  'use strict';

  const VERSION = '1.0.0';
  const WIRE_VERSION = 1;
  const own = (value, key) => Object.prototype.hasOwnProperty.call(value, key);

  function create({ sessionId, send }) {
    if (typeof sessionId !== 'string' || !sessionId || typeof send !== 'function') {
      throw new TypeError('A bridge session requires a sessionId and send function');
    }

    let nextId = 1;
    let closed = false;
    const pending = new Map();
    const listeners = new Map();

    function request(method, params = {}) {
      if (closed) return Promise.reject(new Error('Bridge session closed'));
      if (typeof method !== 'string' || !method) {
        return Promise.reject(new TypeError('Bridge method must be a non-empty string'));
      }
      if (!Number.isSafeInteger(nextId)) {
        return Promise.reject(new Error('Bridge request IDs exhausted'));
      }
      const id = nextId++;
      return new Promise((resolve, reject) => {
        let raw;
        try {
          raw = JSON.stringify({ version: WIRE_VERSION, session: sessionId, type: 'request', id, method, params });
        } catch (error) {
          reject(error);
          return;
        }
        pending.set(id, { resolve, reject });
        try {
          Promise.resolve(send(raw)).catch(error => {
            if (pending.delete(id)) reject(error);
          });
        } catch (error) {
          if (pending.delete(id)) reject(error);
        }
      });
    }

    function receive(raw) {
      if (closed) return false;
      let message;
      try {
        message = typeof raw === 'string' ? JSON.parse(raw) : raw;
      } catch {
        return false;
      }
      if (!message || typeof message !== 'object' || Array.isArray(message) ||
          message.version !== WIRE_VERSION || message.session !== sessionId) return false;

      if (message.type === 'reply') {
        if (!Number.isSafeInteger(message.id) || message.id < 1 ||
            typeof message.ok !== 'boolean' ||
            (message.ok ? !own(message, 'result') : typeof message.error !== 'string')) return false;
        const item = pending.get(message.id);
        if (!item) return false;
        pending.delete(message.id);
        if (message.ok) item.resolve(message.result);
        else item.reject(new Error(message.error));
        return true;
      }
      if (message.type === 'event' && typeof message.event === 'string' &&
          message.event && own(message, 'data')) {
        for (const handler of [...(listeners.get(message.event) || [])]) handler(message.data);
        return true;
      }
      return false;
    }

    function on(event, handler) {
      if (closed) throw new Error('Bridge session closed');
      if (typeof event !== 'string' || !event || typeof handler !== 'function') {
        throw new TypeError('Bridge event and handler are required');
      }
      let handlers = listeners.get(event);
      if (!handlers) listeners.set(event, handlers = new Set());
      handlers.add(handler);
      return () => {
        handlers.delete(handler);
        if (!handlers.size && listeners.get(event) === handlers) listeners.delete(event);
      };
    }

    function close(reason = 'Bridge session closed') {
      if (closed) return;
      closed = true;
      const error = new Error(String(reason));
      for (const item of pending.values()) item.reject(error);
      pending.clear();
      listeners.clear();
    }

    return Object.freeze({ request, receive, on, close });
  }

  const api = Object.freeze({ VERSION, create });
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.AinavolWebBridge = api;
})(typeof globalThis !== 'undefined' ? globalThis : window);
