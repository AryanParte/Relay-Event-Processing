// Guard the fields the UI dereferences; malformed responses remain an unavailable view.
type Obj = Record<string, unknown>;
const object = (v: unknown): v is Obj => v !== null && typeof v === 'object' && !Array.isArray(v);
const str = (v: unknown) => typeof v === 'string';
const num = (v: unknown) => typeof v === 'number' && Number.isFinite(v) && v >= 0;
const array = (v: unknown, check: (entry: Obj) => boolean) => Array.isArray(v) && v.every(e => object(e) && check(e));
const strings = (v: Obj, ...keys: string[]) => keys.every(k => str(v[k]));
const numbers = (v: Obj, ...keys: string[]) => keys.every(k => num(v[k]));
const statuses = ['PENDING', 'IN_FLIGHT', 'RETRY_WAIT', 'DELIVERED', 'DEAD_LETTER'];
const states = (v: unknown) => object(v) && statuses.every(k => num(v[k]));
const event = (v: Obj) => strings(v, 'eventId', 'source', 'id', 'type', 'acceptedAt', 'status');
const delivery = (v: Obj) => strings(v, 'deliveryId', 'destinationId', 'status');
export function validResponse(path: string, value: unknown): boolean {
  if (!object(value)) return false;
  const route = path.split('?')[0];
  if (route === '/overview') return strings(value, 'observedAt') && numbers(value, 'eventCount', 'deliveryCount', 'attemptCount', 'replayCount', 'activeCount', 'deadLetterCount') && states(value.states) && array(value.destinations, d => strings(d, 'destinationId') && num(d.activeCount) && states(d.states));
  if (route === '/destinations') return typeof value.enabled === 'boolean' && array(value.destinations, d => strings(d, 'destinationId', 'circuitState') && numbers(d, 'inFlight', 'capacity', 'dispatches', 'timeouts', 'circuitDeferrals', 'capacityDeferrals'));
  if (route === '/demo') return typeof value.enabled === 'boolean' && array(value.destinations, d => str(d.destinationId) && typeof d.reachable === 'boolean' && (!d.reachable || (['HEALTHY', 'UNAVAILABLE', 'TIMEOUT_BEFORE_COMMIT', 'COMMIT_THEN_TIMEOUT'].includes(String(d.mode)) && numbers(d, 'receivedRequests', 'rejectedRequests', 'effectCount'))));
  if (route.endsWith('/history')) return object(value.ownership) && strings(value.ownership, 'status', 'cycle_deadline') && numbers(value.ownership, 'cycle', 'attempts_reserved', 'max_attempts') && array(value.attempts, a => strings(a, 'id', 'reserved_at') && numbers(a, 'cycle', 'ordinal')) && array(value.history, h => strings(h, 'kind', 'status', 'occurred_at') && numbers(h, 'id', 'cycle')) && array(value.replays, r => strings(r, 'request_id', 'accepted_at') && numbers(r, 'expected_cycle', 'resulting_cycle')) && object(value.pagination) && ['attemptsHasMore', 'historyHasMore', 'replaysHasMore'].every(k => typeof (value.pagination as Obj)[k] === 'boolean');
  if (route === '/events' && 'items' in value) return array(value.items, e => event(e) && num(e.deliveryCount)) && numbers(value, 'limit', 'offset') && typeof value.hasMore === 'boolean';
  if (route === '/events' || route.startsWith('/events/')) return event(value) && typeof value.duplicate === 'boolean' && array(value.deliveries, delivery);
  if (route === '/deliveries') return array(value.items, d => delivery(d) && strings(d, 'eventId', 'producerId', 'source') && numbers(d, 'cycle', 'attemptsReserved', 'maxAttempts')) && numbers(value, 'limit', 'offset') && typeof value.hasMore === 'boolean';
  if (route.endsWith('/replays')) return strings(value, 'requestId', 'deliveryId') && num(value.resultingCycle);
  if (route.startsWith('/deliveries/')) return delivery(value) && strings(value, 'eventId', 'idempotencyKey', 'adapterId', 'adapterVersion', 'routeVersion', 'transformVersion') && object(value.preparedRequest) && strings(value.preparedRequest, 'method', 'path', 'contentType');
  return true;
}
