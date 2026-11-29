import { expect, test } from '@playwright/test';
import type { SystemSnapshot } from '../src/system';
import { overviewRoutes } from './fixtures';
test.beforeEach(async ({page}) => overviewRoutes(page));

const healthy: SystemSnapshot = {
  application: 'Relay',
  version: '0.1.0-SNAPSHOT',
  stage: 'intake',
  database: { status: 'UP', migration: '2' },
  services: [
    { id: 'inventory', name: 'Inventory', status: 'UP' },
    { id: 'notifications', name: 'Notifications', status: 'UP' },
  ],
};

test('renders API health and refreshes a changed receiver status', async ({ page }) => {
  let snapshot = healthy;
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));
  await page.route('**/api/v1/system', (route) => route.fulfill({ json: snapshot }));
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'Platform services are available' })).toBeVisible();
  await expect(page.getByRole('cell', { name: 'Available', exact: true })).toHaveCount(3);
  await expect(page.getByText('0.1.0-SNAPSHOT')).toBeVisible();
  await expect(page.getByRole('link', {name: 'Accepted events 5 View events'})).toBeVisible();
  await page.screenshot({ path: '../work/dashboard-qa/desktop-healthy.png', fullPage: true });

  snapshot = { ...healthy, services: [{ ...healthy.services[0], status: 'DOWN' }, healthy.services[1]] };
  await page.getByRole('button', { name: 'Refresh status' }).click();
  await expect(page.getByRole('heading', { name: 'A dependency needs attention' })).toBeVisible();
  await expect(page.locator('tr').filter({ hasText: 'Inventory receiver' })).toContainText('Unavailable');
  await expect(page.locator('tr').filter({ hasText: 'Notification receiver' })).toContainText('Available');
  expect(errors).toEqual([]);
});

test('an unreachable backend does not appear healthy and can recover on refresh', async ({ page }) => {
  let available = false;
  await page.route('**/api/v1/system', (route) => available
    ? route.fulfill({ json: healthy })
    : route.fulfill({ status: 503, json: { error: 'unavailable' } }));
  await page.goto('/');
  await expect(page.getByRole('alert')).toContainText('HTTP 503');
  await expect(page.getByRole('heading', { name: 'System check unavailable' })).toBeVisible();
  await expect(page.getByRole('cell', { name: 'Unknown', exact: true })).toHaveCount(3);
  await expect(page.getByText('Not yet checked')).toBeVisible();
  available = true;
  await page.getByRole('button', { name: 'Refresh status' }).click();
  await expect(page.getByRole('alert')).toHaveCount(0);
  await expect(page.getByRole('heading', { name: 'Platform services are available' })).toBeVisible();
});

test('a failed refresh marks previous health as unknown', async ({ page }) => {
  let valid = true;
  await page.route('**/api/v1/system', (route) => route.fulfill({ json: valid ? healthy : { status: 'UP' } }));
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'Platform services are available' })).toBeVisible();
  valid = false;
  await page.getByRole('button', { name: 'Refresh status' }).click();
  await expect(page.getByRole('alert')).toContainText('unexpected system response');
  await expect(page.getByText('Last successful check')).toBeVisible();
  await expect(page.getByRole('cell', { name: 'Unknown', exact: true })).toHaveCount(3);
  await expect(page.getByRole('cell', { name: 'Available', exact: true })).toHaveCount(0);
});

test('mobile layout retains readable health and keyboard navigation without page overflow', async ({ page }) => {
  await page.route('**/api/v1/system', (route) => route.fulfill({ json: healthy }));
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'Platform services are available' })).toBeVisible();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Skip to main content' })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page.getByRole('main')).toBeFocused();
  await expect(page.locator('tr').filter({ hasText: 'Inventory receiver' })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.screenshot({ path: '../work/dashboard-qa/mobile-healthy.png', fullPage: true });
  await page.setViewportSize({ width: 320, height: 640 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
});
