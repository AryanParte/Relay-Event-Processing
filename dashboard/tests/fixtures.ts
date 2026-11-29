import type { Page } from '@playwright/test';
export const eventId = '11111111-1111-4111-8111-111111111111';
export const deliveryId = '22222222-2222-4222-8222-222222222222';
export const states = { PENDING: 0, IN_FLIGHT: 0, RETRY_WAIT: 0, DELIVERED: 9, DEAD_LETTER: 1 };
export const now = '2026-11-29T12:00:00Z';
export const overview = { observedAt: now, eventCount: 5, deliveryCount: 10, attemptCount: 12, replayCount: 1, activeCount: 0, deadLetterCount: 1, oldestActiveAgeSeconds: null, states, destinations: [] };
export const circuits = { enabled: true, destinations: [{ destinationId: 'inventory', circuitState: 'OPEN', inFlight: 0, capacity: 2, dispatches: 12, timeouts: 1, circuitDeferrals: 4, capacityDeferrals: 0 }] };
export const detail = { deliveryId, eventId, destinationId: 'inventory', status: 'DEAD_LETTER', idempotencyKey: 'relay-stable-key', adapterId: 'http-json', adapterVersion: '1', routeVersion: '1', transformVersion: '1', preparedRequest: { method: 'POST', path: '/api/v1/reservations', contentType: 'application/json', headers: {}, body: { orderId: 'test-order' } }, lastOutcome: 'RETRYABLE', lastHttpStatus: 503 };
export const history = { ownership: { status: 'DEAD_LETTER', cycle: 1, attempts_reserved: 5, max_attempts: 5, lease_until: null, cycle_deadline: now, next_attempt_at: now, trace_id: 'a'.repeat(32) }, attempts: [{ id: 'attempt-1', cycle: 1, ordinal: 5, reserved_at: now, finished_at: now, outcome: 'RETRYABLE', http_status: 503, trace_id: 'a'.repeat(32), span_id: 'b'.repeat(16) }], history: [{ id: 1, cycle: 1, occurred_at: now, kind: 'ATTEMPT_COMPLETED', status: 'DEAD_LETTER' }], replays: [], pagination: { attemptsHasMore: false, historyHasMore: false, replaysHasMore: false } };
export async function overviewRoutes(page: Page) {
  await page.route('**/api/v1/overview', route => route.fulfill({ json: overview }));
  await page.route('**/api/v1/destinations', route => route.fulfill({ json: circuits }));
}
