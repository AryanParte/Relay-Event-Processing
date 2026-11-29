import { expect, test } from '@playwright/test';
import { deliveryId, detail, eventId, history, now } from './fixtures';

test('searches and paginates events, then follows destination delivery and history', async ({ page }) => {
  const queries: URL[] = [];
  await page.route('**/api/v1/events?*', route => {
    const url = new URL(route.request().url()); queries.push(url);
    return route.fulfill({ json: { items: url.searchParams.get('q') === 'missing' ? [] : [{ eventId, source: 'urn:test', id: 'order-search', type: 'dev.relay.order.created.v1', acceptedAt: now, status: 'FAILED', deliveryCount: 2 }], limit: 20, offset: Number(url.searchParams.get('offset')), hasMore: url.searchParams.get('offset') === '0' } });
  });
  await page.route(`**/api/v1/events/${eventId}`, route => route.fulfill({ json: { eventId, id: 'order-search', source: 'urn:test', type: 'dev.relay.order.created.v1', acceptedAt: now, status: 'FAILED', duplicate: false, deliveries: [{ deliveryId, destinationId: 'inventory', status: 'DEAD_LETTER' }] } }));
  await page.route(`**/api/v1/deliveries/${deliveryId}`, route => route.fulfill({ json: detail }));
  await page.route(`**/api/v1/deliveries/${deliveryId}/history?*`, route => route.fulfill({ json: history }));
  await page.goto('/#events');
  await expect(page.getByRole('link', { name: 'order-search', exact: true })).toBeVisible();
  await page.getByLabel('Search events').fill('missing'); await page.getByRole('button', { name: 'Search', exact: true }).click();
  await expect(page.getByText('No events match these filters.', { exact: false })).toBeVisible();
  await page.getByLabel('Search events').fill('order'); await page.getByRole('button', { name: 'Search', exact: true }).click();
  await page.getByRole('button', { name: 'Next' }).click();
  await expect.poll(() => queries.at(-1)?.searchParams.get('offset')).toBe('20');
  await page.getByRole('link', { name: 'order-search', exact: true }).click();
  await page.getByRole('link', { name: deliveryId.slice(0, 8) }).click();
  await expect(page.getByRole('heading', { name: 'Attempt history' })).toBeVisible();
  await expect(page.getByText('HTTP 503')).toBeVisible();
  await page.getByText('Frozen outbound request', { exact: true }).click();
  await expect(page.locator('pre')).toContainText('test-order');
});

test('reuses an uncertain replay ID after reload even after delivery succeeds', async ({ page }) => {
  const commands: Record<string, unknown>[] = []; let delivered = false;
  await page.route(`**/api/v1/deliveries/${deliveryId}`, route => route.fulfill({ json: { ...detail, status: delivered ? 'DELIVERED' : 'DEAD_LETTER' } }));
  await page.route(`**/api/v1/deliveries/${deliveryId}/history?*`, route => route.fulfill({ json: { ...history, ownership: { ...history.ownership, status: delivered ? 'DELIVERED' : 'DEAD_LETTER', cycle: delivered ? 2 : 1 } } }));
  await page.route(`**/api/v1/deliveries/${deliveryId}/replays`, route => {
    const command = route.request().postDataJSON(); commands.push(command); delivered = true;
    return commands.length === 1 ? route.abort('connectionfailed') : route.fulfill({ json: { ...command, deliveryId, resultingCycle: 2 } });
  });
  await page.goto(`/#delivery/${deliveryId}`);
  await page.getByRole('button', { name: 'Replay delivery', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Retry saved replay' })).toBeEnabled();
  await page.reload();
  await expect(page.getByText('DELIVERED', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Retry saved replay' }).click();
  await expect(page.getByRole('status')).toContainText('Replay accepted for cycle 2');
  expect(commands).toHaveLength(2); expect(commands[0]).toEqual(commands[1]);
  expect(commands[0].expectedCycle).toBe(1);
  await expect(page.getByRole('button', { name: 'Replay delivery', exact: true })).toBeDisabled();
});

test('a failed history refresh disables replay and exposes stale data', async ({ page }) => {
  let failed = false;
  await page.route(`**/api/v1/deliveries/${deliveryId}`, route => route.fulfill({ json: detail }));
  await page.route(`**/api/v1/deliveries/${deliveryId}/history?*`, route => failed ? route.fulfill({ status: 503, json: { message: 'Storage unavailable' } }) : route.fulfill({ json: history }));
  await page.goto(`/#delivery/${deliveryId}`);
  await expect(page.getByRole('button', { name: 'Replay delivery', exact: true })).toBeEnabled(); failed = true;
  await expect(page.getByRole('alert')).toContainText('last successful snapshot');
  await expect(page.getByRole('button', { name: 'Replay delivery', exact: true })).toBeDisabled();
  failed = false; await page.getByRole('button', { name: 'Try again' }).click();
  await expect(page.getByRole('button', { name: 'Replay delivery', exact: true })).toBeEnabled();
});

test('local controls submit a persisted order identity after uncertain acceptance and change a real API mode', async ({ page }) => {
  const events: unknown[] = []; let mode = 'HEALTHY';
  await page.route('**/api/v1/demo', route => route.fulfill({ json: { enabled: true, destinations: [{ destinationId: 'inventory', reachable: true, mode, receivedRequests: 2, rejectedRequests: 1, effectCount: 1 }] } }));
  await page.route('**/api/v1/demo/destinations/inventory/mode?*', route => { expect(route.request().method()).toBe('PUT'); mode = new URL(route.request().url()).searchParams.get('value')!; return route.fulfill({ json: { mode } }); });
  await page.route('**/api/v1/events', route => { const event = route.request().postDataJSON(); events.push(event); return events.length === 1 ? route.abort() : route.fulfill({ status: 200, json: { ...event, eventId, acceptedAt: now, status: 'PROCESSING', duplicate: true, deliveries: [] } }); });
  await page.goto('/#controls'); await page.getByRole('button', { name: 'Return 503 from inventory' }).click();
  await expect(page.getByText('UNAVAILABLE', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Submit sample order' }).click();
  await expect(page.getByRole('button', { name: 'Retry saved order' })).toBeEnabled();
  await page.reload(); await page.getByRole('button', { name: 'Retry saved order' }).click();
  await expect(page.getByRole('link', { name: 'Inspect accepted event' })).toBeVisible(); expect(events[0]).toEqual(events[1]);
  await page.getByRole('button', { name: 'Set inventory healthy' }).click(); await expect(page.getByText('HEALTHY', { exact: true })).toBeVisible();
});

test('delivery details remain keyboard accessible without mobile page overflow', async ({ page }) => {
  await page.route(`**/api/v1/deliveries/${deliveryId}`, route => route.fulfill({ json: detail }));
  await page.route(`**/api/v1/deliveries/${deliveryId}/history?*`, route => route.fulfill({ json: history }));
  await page.setViewportSize({ width: 320, height: 700 }); await page.goto(`/#delivery/${deliveryId}`);
  await expect(page.getByRole('heading', { name: 'Attempt history' })).toBeVisible();
  await page.keyboard.press('Tab'); await expect(page.getByRole('link', { name: 'Skip to main content' })).toBeFocused();
  await page.keyboard.press('Enter'); await expect(page.getByRole('main')).toBeFocused();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.getByText('Frozen outbound request', { exact: true }).focus(); await page.keyboard.press('Enter');
  await expect(page.locator('pre')).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

test('malformed responses show an error instead of inventing counters or crashing', async ({ page }) => {
  const errors: string[] = []; page.on('pageerror', error => errors.push(error.message));
  await page.route('**/api/v1/events?*', route => route.fulfill({ json: { items: [null] } }));
  await page.goto('/#events'); await expect(page.getByRole('alert')).toContainText('unexpected response');
  expect(errors).toEqual([]);
});

test('shows loading until a response arrives and explains disabled local controls', async ({ page }) => {
  let release!: () => void;
  const pending = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/api/v1/demo', async route => { await pending; await route.fulfill({ json: { enabled: false, destinations: [] } }); });
  await page.goto('/#controls');
  await expect(page.getByRole('status')).toContainText('Loading from Relay');
  release();
  await expect(page.getByText('Local failure controls are disabled.', { exact: false })).toBeVisible();
  await expect(page.getByRole('button', { name: /Return 503/ })).toHaveCount(0);
});

for (const [label, value] of [['Timeout before commit on inventory', 'TIMEOUT_BEFORE_COMMIT'], ['Commit then timeout on inventory', 'COMMIT_THEN_TIMEOUT']]) {
  test(`applies ${value} through the receiver API and renders the observed mode`, async ({ page }) => {
    let mode = 'HEALTHY';
    await page.route('**/api/v1/demo', route => route.fulfill({ json: { enabled: true, destinations: [{ destinationId: 'inventory', reachable: true, mode, receivedRequests: 3, rejectedRequests: 0, effectCount: 1 }] } }));
    await page.route('**/api/v1/demo/destinations/inventory/mode?*', route => {
      expect(route.request().method()).toBe('PUT');
      mode = new URL(route.request().url()).searchParams.get('value')!;
      return route.fulfill({ json: { mode } });
    });
    await page.setViewportSize({ width: 320, height: 800 });
    await page.goto('/#controls');
    await page.getByRole('button', { name: label, exact: true }).click();
    expect(mode).toBe(value);
    await expect(page.getByText(value.replaceAll('_', ' '), { exact: true })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await page.getByRole('button', { name: 'Set inventory healthy' }).click();
    await expect(page.getByText('HEALTHY', { exact: true })).toBeVisible();
  });
}
