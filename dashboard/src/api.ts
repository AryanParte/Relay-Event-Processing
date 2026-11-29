import { validResponse } from './responseContract';
export type Status = 'PENDING' | 'IN_FLIGHT' | 'RETRY_WAIT' | 'DELIVERED' | 'DEAD_LETTER';
export type Page<T> = { items: T[]; limit: number; offset: number; hasMore: boolean };
export type EventItem = { eventId: string; source: string; id: string; type: string; acceptedAt: string; status: string; deliveryCount: number };
export type Receipt = EventItem & { duplicate: boolean; deliveries: { deliveryId: string; destinationId: string; status: Status }[] };
export type Delivery = { deliveryId: string; eventId: string; destinationId: string; status: Status; cycle: number; attemptsReserved: number; maxAttempts: number; nextAttemptAt: string; cycleDeadline: string; lastOutcome: string | null; lastHttpStatus: number | null; producerId: string; source: string };
export type Detail = { deliveryId: string; eventId: string; destinationId: string; status: Status; idempotencyKey: string; adapterId: string; adapterVersion: string; routeVersion: string; transformVersion: string; preparedRequest: { method: string; path: string; contentType: string; headers: unknown; body: unknown }; lastOutcome: string | null; lastHttpStatus: number | null };
export type Attempt = { id: string; cycle: number; ordinal: number; reserved_at: string; finished_at: string | null; outcome: string | null; http_status: number | null; trace_id: string | null; span_id: string | null };
export type Replay = { request_id: string; expected_cycle: number; resulting_cycle: number; accepted_at: string; max_attempts: number; cycle_deadline: string };
export type History = { ownership: { status: Status; cycle: number; attempts_reserved: number; max_attempts: number; lease_until: string | null; cycle_deadline: string; next_attempt_at: string; trace_id: string | null }; attempts: Attempt[]; history: { id: number; cycle: number; occurred_at: string; kind: string; status: Status }[]; replays: Replay[]; pagination: { attemptsHasMore: boolean; historyHasMore: boolean; replaysHasMore: boolean } };
export type Overview = { observedAt: string; eventCount: number; deliveryCount: number; attemptCount: number; replayCount: number; activeCount: number; deadLetterCount: number; oldestActiveAgeSeconds: number | null; states: Record<Status, number>; destinations: { destinationId: string; states: Record<Status, number>; activeCount: number; oldestActiveAgeSeconds: number | null }[] };
export type Circuits = { enabled: boolean; destinations: { destinationId: string; circuitState: string; inFlight: number; capacity: number; dispatches: number; timeouts: number; circuitDeferrals: number; capacityDeferrals: number }[] };
export type Mode = 'HEALTHY' | 'UNAVAILABLE' | 'TIMEOUT_BEFORE_COMMIT' | 'COMMIT_THEN_TIMEOUT';
export type Demo = { enabled: boolean; destinations: { destinationId: string; reachable: boolean; mode?: Mode; receivedRequests?: number; rejectedRequests?: number; effectCount?: number; message?: string }[] };
export type ReplayCommand = { deliveryId: string; requestId: string; expectedCycle: number };
export type ReplayReceipt = { requestId: string; resultingCycle: number; deliveryId: string };
export class ApiError extends Error { constructor(public status: number, public code: string, message: string) { super(message); } }
export async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const signal = options.signal ? AbortSignal.any([options.signal, AbortSignal.timeout(10_000)]) : AbortSignal.timeout(10_000);
  let response: Response;
  try { response = await fetch(`/api/v1${path}`, { ...options, signal, cache: 'no-store' }); }
  catch (cause) { if (options.signal?.aborted) throw cause; throw new ApiError(0, 'CONNECTION', 'Relay did not respond. Refresh to reconnect. A submitted operation may already have been accepted.'); }
  let body: unknown;
  try { body = await response.json(); } catch { throw new ApiError(response.status, 'INVALID_RESPONSE', 'Relay returned an unreadable response. Refresh to check current state.'); }
  if (!response.ok) {
    const error = (body && typeof body === 'object' ? body : {}) as { code?: string; message?: string };
    throw new ApiError(response.status, error.code ?? 'HTTP_ERROR', error.message ?? `Relay returned HTTP ${response.status}.`);
  }
  if (!validResponse(path, body)) throw new ApiError(response.status, 'INVALID_RESPONSE', 'Relay returned an unexpected response.');
  return body as T;
}
export function query(values: Record<string, string | number | undefined>) {
  return '?' + new URLSearchParams(Object.entries(values).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => [k, String(v)])).toString();
}
export function message(error: unknown) { return error instanceof Error ? error.message : 'The operation could not be completed.'; }
const storagePrefix = 'relay.operations.v1.';
export function readSaved<T>(key: string): T | null {
  try { const value = localStorage.getItem(storagePrefix + key); return value ? JSON.parse(value) as T : null; }
  catch { return null; }
}
// Write before submitting: fail closed if the browser cannot preserve retry identity.
export function save(key: string, value: unknown) { localStorage.setItem(storagePrefix + key, JSON.stringify(value)); }
export function forget(key: string) { localStorage.removeItem(storagePrefix + key); }
