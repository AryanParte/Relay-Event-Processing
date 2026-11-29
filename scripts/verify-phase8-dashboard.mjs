/** Live browser/API verification. Requires the local Compose stack; leaves one recovered event.
 * Restores both receiver modes in finally. No database edits or mock delivery states.
 */
import assert from 'node:assert/strict';
import { writeFile, mkdir } from 'node:fs/promises';
import { createRequire } from 'node:module';
const require = createRequire(new URL('../dashboard/package.json', import.meta.url));
const { chromium, expect } = require('@playwright/test');
const base = process.env.RELAY_URL ?? 'http://127.0.0.1:8080';
const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const page = await context.newPage();
const errors = []; page.on('pageerror', e => errors.push(e.message));
const commands = []; page.on('request', r => { if (r.method() === 'POST' && r.url().endsWith('/replays')) commands.push(r.postDataJSON()); });
const api = async (path, options = {}) => { const response = await context.request.fetch(base + '/api/v1' + path, options); assert(response.ok(), `${path}: HTTP ${response.status()} ${await response.text()}`); return response.json(); };
const wait = async (read, condition, label, timeout = 120000) => { const end = Date.now() + timeout; while (Date.now() < end) { const value = await read(); if (condition(value)) return value; await new Promise(r => setTimeout(r, 700)); } throw Error('Timed out: ' + label); };
const evidence = { startedAt: new Date().toISOString(), base };
try {
  const initial = await api('/demo'); assert.equal(initial.enabled, true);
  for (const id of ['inventory', 'notifications']) await api(`/demo/destinations/${id}/mode?value=HEALTHY`, { method: 'PUT' });
  await page.goto(base + '/#controls');
  await expect(page.getByRole('heading', { name: 'Local controls', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Return 503 from inventory' }).click();
  await expect(page.getByText('UNAVAILABLE', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Submit sample order', exact: true }).click();
  await expect(page.getByRole('link', { name: 'Inspect accepted event' })).toBeVisible();
  const href = await page.getByRole('link', { name: 'Inspect accepted event' }).getAttribute('href');
  const eventId = href.split('/')[1]; evidence.eventId = eventId;
  await page.getByRole('link', { name: 'Inspect accepted event' }).click();
  const failed = await wait(() => api(`/events/${eventId}`), e => e.deliveries.some(d => d.status === 'DEAD_LETTER') && e.deliveries.some(d => d.status === 'DELIVERED'), 'isolated inventory dead letter');
  assert.equal(failed.status, 'FAILED');
  const inventory = failed.deliveries.find(d => d.destinationId === 'inventory');
  const notification = failed.deliveries.find(d => d.destinationId === 'notifications');
  const notificationBefore = await api(`/deliveries/${notification.deliveryId}/history`);
  const frozen = await api(`/deliveries/${inventory.deliveryId}`);
  const historyBefore = await api(`/deliveries/${inventory.deliveryId}/history`);
  assert.equal(historyBefore.attempts.length, 5); assert(historyBefore.attempts.every(a => a.http_status === 503));
  await page.locator('tr').filter({ hasText: 'inventory' }).getByRole('link').click();
  await expect(page.getByRole('button', { name: 'Replay delivery', exact: true })).toBeEnabled();
  await expect(page.getByText('HTTP 503', { exact: true })).toHaveCount(5);
  await mkdir('outputs', { recursive: true });
  await page.screenshot({ path: 'outputs/phase8-dead-letter.png', fullPage: true });
  await page.getByRole('link', { name: 'Local controls', exact: true }).click();
  await page.getByRole('button', { name: 'Set inventory healthy' }).click();
  await expect.poll(async () => (await api('/demo')).destinations.find(d => d.destinationId === 'inventory').mode).toBe('HEALTHY');
  await page.getByRole('link', { name: 'Dead letters', exact: true }).click();
  await page.getByRole('link', { name: inventory.deliveryId.slice(0, 8), exact: true }).click();
  await page.getByRole('button', { name: 'Replay delivery', exact: true }).click();
  await expect(page.getByRole('status')).toContainText('Replay accepted for cycle 2');
  await wait(() => api(`/events/${eventId}`), e => e.status === 'DELIVERED', 'replayed order delivered');
  await expect(page.getByRole('button', { name: 'Replay delivery', exact: true })).toBeDisabled();
  await expect(page.getByText('DELIVERED', { exact: true })).toBeVisible();
  const recovered = await api(`/deliveries/${inventory.deliveryId}`);
  for (const field of ['idempotencyKey', 'preparedRequest', 'adapterVersion', 'routeVersion', 'transformVersion']) assert.deepEqual(recovered[field], frozen[field]);
  assert.deepEqual(await api(`/deliveries/${notification.deliveryId}/history`), notificationBefore);
  assert.equal(commands.length, 1);
  const repeat = await context.request.post(base + `/api/v1/deliveries/${inventory.deliveryId}/replays`, { data: commands[0] }); assert.equal(repeat.status(), 200);
  const effectCounts = {};
  for (const [port, delivery] of [[8081, inventory], [8082, notification]]) {
    const detail = await api(`/deliveries/${delivery.deliveryId}`);
    const response = await context.request.get(`http://127.0.0.1:${port}/api/v1/effects`); assert(response.ok());
    effectCounts[delivery.destinationId] = (await response.json()).filter(e => e.idempotencyKey === detail.idempotencyKey).length;
    assert.equal(effectCounts[delivery.destinationId], 1);
  }
  evidence.deliveryId = inventory.deliveryId; evidence.attemptsBefore = historyBefore.attempts.length;
  evidence.after = await api(`/deliveries/${inventory.deliveryId}/history`); evidence.effects = effectCounts; evidence.replay = commands[0]; evidence.siblingUnchanged = true;
  await page.screenshot({ path: 'outputs/phase8-recovered.png', fullPage: true });
  await page.getByRole('link', { name: 'Events', exact: true }).click();
  await page.getByLabel('Search events').fill(failed.id); await page.getByRole('button', { name: 'Search', exact: true }).click();
  await expect(page.getByRole('link', { name: failed.id, exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'Overview', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Platform services are available' })).toBeVisible();
  await expect(page.locator('.metric')).toHaveCount(4);
  await page.screenshot({ path: 'outputs/phase8-overview.png', fullPage: true });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'outputs/phase8-mobile.png', fullPage: true });
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
  assert.deepEqual(errors, []); evidence.browserErrors = errors; evidence.completedAt = new Date().toISOString();
  await mkdir('work', { recursive: true }); await writeFile('work/phase8-dashboard-evidence.json', JSON.stringify(evidence, null, 2));
  console.log(JSON.stringify({ eventId, deliveryId: inventory.deliveryId, effects: effectCounts, attemptsBefore: 5, afterStatus: evidence.after.ownership.status, browserErrors: errors, passed: true }, null, 2));
} finally {
  for (const id of ['inventory', 'notifications']) await api(`/demo/destinations/${id}/mode?value=HEALTHY`, { method: 'PUT' }).catch(e => console.error('Restore receiver:', e.message));
  await browser.close();
}
