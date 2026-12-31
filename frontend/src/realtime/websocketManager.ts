import type { QueryClient } from '@tanstack/react-query';
import { getWsUrl } from '@/config/runtimeConfig';
import {
  WS_EVENT_NAMES,
  type CollabOutboundFrame,
  type QueryWatchOutboundFrame,
  type WsEnvelope,
  type WsEventName,
  type WsEventPayloadMap,
} from '@/types/ws';

type Handler<E extends WsEventName> = (data: WsEventPayloadMap[E]) => void;
type AnyHandler = Handler<WsEventName>;

/** `idle` = signed out or not started; `reconnecting` = the socket dropped and is being retried. */
export type ConnectionStatus = 'idle' | 'connecting' | 'open' | 'reconnecting';

const BACKOFF_SCHEDULE_MS = [1_000, 2_000, 4_000, 8_000, 16_000, 30_000];

const isWsEventName = (value: unknown): value is WsEventName =>
  typeof value === 'string' && (WS_EVENT_NAMES as ReadonlyArray<string>).includes(value);

class WebSocketManager {
  private socket: WebSocket | null = null;
  private currentToken: string | null = null;
  private reconnectAttempts = 0;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private intentionallyClosed = false;
  private queryClient: QueryClient | null = null;
  private readonly subscribers = new Map<WsEventName, Set<AnyHandler>>();
  // Query ids whose collaboration room we have joined, so we can re-join after a reconnect.
  private readonly joinedRooms = new Set<string>();
  // Query ids with an open detail page, counted per mounted watcher, replayed after a reconnect.
  private readonly watchedQueries = new Map<string, number>();
  private status: ConnectionStatus = 'idle';
  private readonly statusListeners = new Set<() => void>();

  getStatus = (): ConnectionStatus => this.status;

  subscribeStatus = (listener: () => void): (() => void) => {
    this.statusListeners.add(listener);
    return () => {
      this.statusListeners.delete(listener);
    };
  };

  private setStatus(next: ConnectionStatus): void {
    if (this.status === next) return;
    this.status = next;
    this.statusListeners.forEach((listener) => listener());
  }

  bindQueryClient(client: QueryClient): void {
    this.queryClient = client;
  }

  connect(token: string): void {
    if (!token) return;
    if (this.socket && this.currentToken === token) return;
    this.intentionallyClosed = false;
    this.currentToken = token;
    this.closeSocket();
    this.openSocket();
  }

  disconnect(): void {
    this.intentionallyClosed = true;
    this.currentToken = null;
    this.reconnectAttempts = 0;
    this.joinedRooms.clear();
    // watchedQueries is deliberately kept: RealtimeBridge disconnects and reconnects on every
    // access-token refresh, and a page that is still mounted must be watching again on the new
    // socket. Each watch is released by its own page on unmount.
    if (this.reconnectTimer != null) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    this.closeSocket();
    this.setStatus('idle');
  }

  subscribe<E extends WsEventName>(event: E, handler: Handler<E>): () => void {
    let set = this.subscribers.get(event);
    if (!set) {
      set = new Set();
      this.subscribers.set(event, set);
    }
    set.add(handler as AnyHandler);
    return () => {
      const current = this.subscribers.get(event);
      if (!current) return;
      current.delete(handler as AnyHandler);
      if (current.size === 0) this.subscribers.delete(event);
    };
  }

  /**
   * Sends a collaboration frame back over the socket. Returns false if the socket is not open
   * (the caller's CRDT layer is resilient to dropped frames and re-syncs on reconnect). Tracks
   * room membership so joins are replayed automatically after a reconnect.
   */
  send(frame: CollabOutboundFrame): boolean {
    if (frame.type === 'collab.join') this.joinedRooms.add(frame.query_id);
    if (frame.type === 'collab.leave') this.joinedRooms.delete(frame.query_id);
    return this.rawSend(frame);
  }

  /**
   * Asks the server for this query's `review.decision_made` / `query.status_changed` triggers
   * while a page showing it is open. The server admits the watch under the same rule as
   * `GET /queries/{id}` and never answers. The watch outlives the socket: it is re-sent on every
   * open, including the reconnect that follows a token refresh. Returns the function that ends it.
   */
  watchQuery(queryId: string): () => void {
    const count = this.watchedQueries.get(queryId) ?? 0;
    this.watchedQueries.set(queryId, count + 1);
    if (count === 0) this.rawSend({ type: 'query.watch', query_id: queryId });
    let released = false;
    return () => {
      if (released) return;
      released = true;
      const current = this.watchedQueries.get(queryId) ?? 0;
      if (current > 1) {
        this.watchedQueries.set(queryId, current - 1);
        return;
      }
      this.watchedQueries.delete(queryId);
      this.rawSend({ type: 'query.unwatch', query_id: queryId });
    };
  }

  private rawSend(frame: CollabOutboundFrame | QueryWatchOutboundFrame): boolean {
    if (!this.socket || this.socket.readyState !== WebSocket.OPEN) return false;
    try {
      this.socket.send(JSON.stringify(frame));
      return true;
    } catch {
      return false;
    }
  }

  private openSocket(): void {
    if (!this.currentToken) return;
    const base = getWsUrl();
    const url = `${base}?token=${encodeURIComponent(this.currentToken)}`;
    let ws: WebSocket;
    try {
      ws = new WebSocket(url);
    } catch {
      this.scheduleReconnect();
      return;
    }
    this.socket = ws;
    if (this.status !== 'reconnecting') this.setStatus('connecting');
    ws.onopen = () => {
      this.reconnectAttempts = 0;
      this.setStatus('open');
      // Re-join any active collaboration rooms; peers re-sync state on the fresh join.
      for (const queryId of this.joinedRooms) {
        this.rawSend({ type: 'collab.join', query_id: queryId });
      }
      for (const queryId of this.watchedQueries.keys()) {
        this.rawSend({ type: 'query.watch', query_id: queryId });
      }
    };
    ws.onmessage = (event: MessageEvent) => this.handleMessage(event.data);
    ws.onerror = () => {
      // Browsers don't expose useful error data; the close handler will follow.
    };
    ws.onclose = () => {
      this.socket = null;
      if (!this.intentionallyClosed && this.currentToken) {
        this.setStatus('reconnecting');
        this.scheduleReconnect();
      }
    };
  }

  private closeSocket(): void {
    if (!this.socket) return;
    const sock = this.socket;
    this.socket = null;
    sock.onopen = null;
    sock.onmessage = null;
    sock.onerror = null;
    sock.onclose = null;
    try {
      sock.close(1000);
    } catch {
      // best-effort
    }
  }

  private scheduleReconnect(): void {
    const idx = Math.min(this.reconnectAttempts, BACKOFF_SCHEDULE_MS.length - 1);
    const delay = BACKOFF_SCHEDULE_MS[idx];
    this.reconnectAttempts += 1;
    if (this.reconnectAttempts > 3) {
      console.debug('[ws] reconnect attempt', this.reconnectAttempts, 'in', delay, 'ms');
    } else {
      console.warn('[ws] connection lost; reconnecting in', delay, 'ms');
    }
    if (this.reconnectTimer != null) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      if (this.intentionallyClosed || !this.currentToken) return;
      this.openSocket();
    }, delay);
  }

  private handleMessage(raw: unknown): void {
    if (typeof raw !== 'string') return;
    let parsed: unknown;
    try {
      parsed = JSON.parse(raw);
    } catch {
      console.warn('[ws] dropped non-JSON frame');
      return;
    }
    if (!parsed || typeof parsed !== 'object') return;
    const envelopeShape = parsed as { event?: unknown; data?: unknown };
    if (!isWsEventName(envelopeShape.event)) {
      console.warn('[ws] unknown event name', envelopeShape.event);
      return;
    }
    const envelope = parsed as WsEnvelope;
    this.invokeDefault(envelope);
    const handlers = this.subscribers.get(envelope.event);
    if (!handlers) return;
    for (const handler of handlers) {
      try {
        handler(envelope.data);
      } catch (err) {
        console.error('[ws] subscriber threw', err);
      }
    }
  }

  private invokeDefault(envelope: WsEnvelope): void {
    if (!this.queryClient) return;
    const queryId = (envelope.data as { query_id?: string }).query_id;
    switch (envelope.event) {
      case 'query.status_changed':
        // A query entering or leaving review changes the queue even when no decision was made
        // (cancel, timeout, ticket resolution), and reviewers receive those transitions (#1366).
        this.queryClient.invalidateQueries({ queryKey: ['reviews', 'pending'] });
        if (queryId) this.queryClient.invalidateQueries({ queryKey: ['queries', 'detail', queryId] });
        this.queryClient.invalidateQueries({ queryKey: ['queries', 'list'] });
        break;
      case 'query.executed':
        if (queryId) this.queryClient.invalidateQueries({ queryKey: ['queries', 'detail', queryId] });
        this.queryClient.invalidateQueries({ queryKey: ['queries', 'list'] });
        break;
      case 'ai.analysis_complete':
      case 'query.estimate_complete':
        if (queryId) this.queryClient.invalidateQueries({ queryKey: ['queries', 'detail', queryId] });
        break;
      case 'query.prediction_complete':
        if (queryId) this.queryClient.invalidateQueries({ queryKey: ['queries', 'detail', queryId] });
        this.queryClient.invalidateQueries({ queryKey: ['reviews', 'pending'] });
        break;
      case 'review.new_request':
        this.queryClient.invalidateQueries({ queryKey: ['reviews', 'pending'] });
        break;
      case 'review.decision_made':
        this.queryClient.invalidateQueries({ queryKey: ['reviews', 'pending'] });
        if (queryId) this.queryClient.invalidateQueries({ queryKey: ['queries', 'detail', queryId] });
        break;
      case 'notification.created': {
        this.queryClient.invalidateQueries({ queryKey: ['notifications', 'list'] });
        this.queryClient.invalidateQueries({ queryKey: ['notifications', 'unread-count'] });
        // Deployment WS status events go to the submitter only; reviewers learn about queue
        // changes through their own notification (#696).
        const eventType = (envelope.data as { event_type?: string }).event_type;
        if (eventType === 'DEPLOYMENT_SUBMITTED') {
          this.queryClient.invalidateQueries({ queryKey: ['deployment-reviews', 'list'] });
        } else if (eventType === 'DEPLOYMENT_OUTCOME_FAILED') {
          this.queryClient.invalidateQueries({ queryKey: ['deployment-rollback-reviews'] });
        } else if (eventType === 'DEPLOYMENT_VERIFICATION_FAILED') {
          // #1026: approvers get no deployment.status_changed push, so an open detail page or
          // list refreshes off the notification (EXECUTED → FAILED).
          this.queryClient.invalidateQueries({ queryKey: ['deployments', 'detail'] });
          this.queryClient.invalidateQueries({ queryKey: ['deployments', 'list'] });
        } else if (eventType === 'API_REQUEST_SUBMITTED') {
          // Same shape for API requests (#772): there is no reviewer-side WS event, so the
          // unified queue's API tab and its badge count refresh off the notification.
          this.queryClient.invalidateQueries({ queryKey: ['api-reviews', 'queue'] });
        } else if (eventType === 'SCHEMA_CHANGE_PROMOTION_SUBMITTED') {
          // A promotion is reviewed as a request group (#882); its group WS event reaches only the
          // promoter, so the reviewer's group queue refreshes off the notification.
          this.queryClient.invalidateQueries({ queryKey: ['request-groups', 'reviews'] });
        } else if (eventType === 'ERASURE_APPROVED') {
          // AF-499: no erasure event is pushed, so the submitter's list of requests refreshes off
          // the notification. The bell row opens that list, and a copy already on screen would
          // otherwise still show the request as pending.
          this.queryClient.invalidateQueries({ queryKey: ['lifecycle', 'erasures'] });
        }
        break;
      }
      case 'anomaly.detected': {
        const anomalyId = (envelope.data as { anomaly_id?: string }).anomaly_id;
        this.queryClient.invalidateQueries({ queryKey: ['anomalies', 'list'] });
        this.queryClient.invalidateQueries({ queryKey: ['anomalies', 'badge'] });
        if (anomalyId) {
          this.queryClient.invalidateQueries({ queryKey: ['anomalies', 'detail', anomalyId] });
        }
        break;
      }
      case 'collab.comment':
        if (queryId) {
          this.queryClient.invalidateQueries({
            queryKey: ['queries', 'detail', queryId, 'comments'],
          });
        }
        break;
      case 'attestation.campaign_opened':
        this.queryClient.invalidateQueries({ queryKey: ['attestation', 'worklist'] });
        this.queryClient.invalidateQueries({ queryKey: ['attestation', 'campaigns'] });
        break;
      case 'request_group.status_changed':
      case 'request_group.item_executed': {
        const groupId = (envelope.data as { request_group_id?: string }).request_group_id;
        if (groupId) {
          this.queryClient.invalidateQueries({
            queryKey: ['request-groups', 'detail', groupId],
          });
        }
        this.queryClient.invalidateQueries({ queryKey: ['request-groups', 'list'] });
        this.queryClient.invalidateQueries({ queryKey: ['request-groups', 'reviews'] });
        break;
      }
      case 'access_request.status_changed':
        this.queryClient.invalidateQueries({ queryKey: ['access-requests'] });
        // An approved request gives the user a datasource, and an ended grant takes it away.
        this.queryClient.invalidateQueries({ queryKey: ['datasources', 'list'] });
        break;
      case 'schema_change_promotion.status_changed': {
        // The promoter's ladder, history and the list's ladder strips all hang off the set (#883).
        const changeSetId = (envelope.data as { change_set_id?: string }).change_set_id;
        if (changeSetId) {
          this.queryClient.invalidateQueries({
            queryKey: ['schema-change', 'sets', 'detail', changeSetId],
          });
        }
        this.queryClient.invalidateQueries({ queryKey: ['schema-change', 'sets', 'list'] });
        break;
      }
      case 'deployment.status_changed': {
        const deploymentId = (envelope.data as { deployment_request_id?: string })
          .deployment_request_id;
        if (deploymentId) {
          // Prefix-invalidates the gate child key ['deployments','detail',id,'gate'] too.
          this.queryClient.invalidateQueries({
            queryKey: ['deployments', 'detail', deploymentId],
          });
        }
        this.queryClient.invalidateQueries({ queryKey: ['deployments', 'list'] });
        this.queryClient.invalidateQueries({ queryKey: ['deployment-reviews', 'list'] });
        break;
      }
    }
  }
}

export const websocketManager = new WebSocketManager();
export type { Handler };

// Exposed for Playwright E2E (e2e/) — lets tests call .disconnect() to suppress
// realtime invalidation without flipping auth state.
if (typeof window !== 'undefined') {
  (window as unknown as { __websocketManager?: typeof websocketManager }).__websocketManager =
    websocketManager;
}
