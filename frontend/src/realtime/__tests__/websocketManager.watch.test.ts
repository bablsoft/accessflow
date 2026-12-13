import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

class FakeWebSocket {
  static instances: FakeWebSocket[] = [];
  static OPEN = 1;
  static CLOSED = 3;

  url: string;
  readyState = 0;
  sent: string[] = [];
  onopen: ((ev: unknown) => void) | null = null;
  onmessage: ((ev: { data: unknown }) => void) | null = null;
  onclose: ((ev: unknown) => void) | null = null;
  onerror: ((ev: unknown) => void) | null = null;

  constructor(url: string) {
    this.url = url;
    FakeWebSocket.instances.push(this);
  }

  send(data: string) {
    this.sent.push(data);
  }

  close() {
    this.readyState = FakeWebSocket.CLOSED;
  }

  triggerOpen() {
    this.readyState = FakeWebSocket.OPEN;
    this.onopen?.({});
  }

  triggerMessage(payload: unknown) {
    const data = typeof payload === 'string' ? payload : JSON.stringify(payload);
    this.onmessage?.({ data });
  }
}

(globalThis as unknown as { WebSocket: typeof FakeWebSocket }).WebSocket = FakeWebSocket;
vi.stubEnv('VITE_WS_URL', 'ws://test.local/ws');

const { websocketManager } = await import('../websocketManager');

const sock = (i: number): FakeWebSocket => {
  const s = FakeWebSocket.instances[i];
  if (!s) throw new Error(`expected FakeWebSocket at index ${i}`);
  return s;
};

const sentFrames = (s: FakeWebSocket) => s.sent.map((raw) => JSON.parse(raw));

describe('websocketManager query watch (#1366)', () => {
  beforeEach(() => {
    FakeWebSocket.instances = [];
  });

  afterEach(() => {
    websocketManager.disconnect();
  });

  it('sends query.watch at once when the socket is open, and query.unwatch on release', () => {
    websocketManager.connect('tok');
    sock(0).triggerOpen();

    const release = websocketManager.watchQuery('q-1');
    expect(sentFrames(sock(0))).toEqual([{ type: 'query.watch', query_id: 'q-1' }]);

    release();
    expect(sentFrames(sock(0))).toEqual([
      { type: 'query.watch', query_id: 'q-1' },
      { type: 'query.unwatch', query_id: 'q-1' },
    ]);
  });

  it('holds a watch made while connecting and sends it on open', () => {
    websocketManager.connect('tok');
    websocketManager.watchQuery('q-1');
    expect(sock(0).sent).toHaveLength(0);

    sock(0).triggerOpen();

    expect(sentFrames(sock(0))).toEqual([{ type: 'query.watch', query_id: 'q-1' }]);
  });

  it('replays active watches after a reconnect', () => {
    websocketManager.connect('t1');
    sock(0).triggerOpen();
    websocketManager.watchQuery('q-1');

    websocketManager.connect('t2');
    sock(1).triggerOpen();

    expect(sentFrames(sock(1))).toEqual([{ type: 'query.watch', query_id: 'q-1' }]);
  });

  it('counts watchers so the watch ends only with the last one', () => {
    websocketManager.connect('tok');
    sock(0).triggerOpen();

    const first = websocketManager.watchQuery('q-1');
    const second = websocketManager.watchQuery('q-1');
    first();
    first(); // releasing twice must not end the second watcher's watch

    expect(sentFrames(sock(0))).toEqual([{ type: 'query.watch', query_id: 'q-1' }]);

    second();
    expect(sentFrames(sock(0))).toContainEqual({ type: 'query.unwatch', query_id: 'q-1' });
  });

  it('forgets watches on disconnect and ignores a late release', () => {
    websocketManager.connect('t1');
    sock(0).triggerOpen();
    const release = websocketManager.watchQuery('q-1');

    websocketManager.disconnect();
    release();
    websocketManager.connect('t2');
    sock(1).triggerOpen();

    expect(sock(1).sent).toHaveLength(0);
  });
});
