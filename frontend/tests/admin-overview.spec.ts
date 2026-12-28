import { expect, test, type Page } from '@playwright/test';

const createdAt = '2026-12-28T04:20:00Z';
const orders = Array.from({ length: 27 }, (_, index) => ({
  id: String(index), orderReference: 'SO-' + (9850426007 - index),
  customerName: 'Example Customer', customerEmail: 'shopper@example.invalid', customerReference: 'Test',
  amountCents: [733715, 216505, 258305, 197400, 284905][index % 5], currency: 'AUD',
  status: [1, 3].includes(index) ? 'PENDING_PAYMENT' : 'PAID',
  createdAt: new Date(Date.parse(createdAt) - index * 1920000).toISOString(),
}));
const stats = {
  totalOrders: 27, featuredSystemsSoldOut: 1, ordersToday: 8, revenueTodayCents: 1479430, pendingPaymentOrders: 2,
  paymentIssues: 1, deliveryIssues: 0, invoiceEmailIssues: 0, missingInvoices: 0,
  customReviewsNeeded: 2, oldestCustomReviewHours: 4, preparingOrders: 3,
  customRequestsToday: 2, rewardsAllocatedTodayCents: 38485,
  inventoryAlerts: [{ itemType: 'SYSTEM', name: 'Strike Ti 5060 Ti', sku: 'JON-STK-TI', availableQuantity: 0 }],
  recentActivity: [{ type: 'PAYMENT', title: 'Payment received', detail: orders[0].orderReference, amountCents: 733715, occurredAt: createdAt }],
};

async function mockAdmin(page: Page, mode: 'busy' | 'empty' | 'failed' | 'customer' = 'busy') {
  const requests: string[] = [];
  await page.addInitScript(() => localStorage.setItem('jonpc.auth.token', 'fixture'));
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const request = route.request();
    const url = new URL(request.url());
    const headers = { 'access-control-allow-origin': '*', 'access-control-allow-headers': 'authorization,content-type' };
    if (request.method() === 'OPTIONS') return route.fulfill({ status: 204, headers });
    if (request.method() !== 'GET') return route.abort();
    const reply = (json: unknown) => route.fulfill({ json, headers });
    if (url.pathname === '/api/auth/me') return reply({ id: 'admin', role: mode === 'customer' ? 'CUSTOMER' : 'ADMIN',
      displayName: 'Alex Chen', email: 'admin@example.invalid', emailVerified: true });
    requests.push(url.pathname + url.search);
    switch (url.pathname) {
      case '/api/admin/overview':
        return reply(mode === 'empty' ? { ...stats, ordersToday: 0, revenueTodayCents: 0, pendingPaymentOrders: 0, preparingOrders: 0,
          paymentIssues: 0, featuredSystemsSoldOut: 0, customReviewsNeeded: 0, inventoryAlerts: [], recentActivity: [] } : stats);
      case '/api/admin/orders': {
        const size = Number(url.searchParams.get('size'));
        const current = Number(url.searchParams.get('page'));
        const rows = mode === 'empty' ? [] : url.searchParams.get('queue') === 'PAYMENT' ? [orders[26]] : orders;
        return reply({ items: rows.slice(current * size, (current + 1) * size), total: rows.length, page: current, size });
      }
      case '/api/admin/orders/0':
        return reply({ ...orders[0], configuration: { answers: { systemSku: 'TEST' } }, systems: [], payments: [] });
      case '/api/admin/custom-build-review':
        return reply([{ id: '1', name: 'Sample', requestReference: 'BUILD-101', createdAt, email: 'build@example.invalid' }]);
      case '/api/admin/bank-transfers':
        if (mode === 'failed') return route.fulfill({ status: 503, json: { detail: 'Bank queue unavailable' }, headers });
        return reply(mode === 'empty' ? [] : [{ ...orders[0], orderId: '0', paymentId: 'p1', paymentReference: 'ANZ-TEST', customerReportedAt: createdAt }]);
      default: return route.fulfill({ status: 404, headers, json: {} });
    }
  });
  await page.goto('/#/admin');
  return requests;
}

for (const width of [1440, 390, 320]) {
  test('admin prioritises actionable work and exact amounts at ' + width, async ({ page }) => {
    await page.setViewportSize({ width, height: width > 620 ? 960 : 844 });
    await mockAdmin(page);
    const work = page.getByRole('region', { name: 'Needs attention' });
    if (width < 620) await expect(page.getByRole('combobox', { name: 'More sections' })).toBeVisible();
    await expect(work).toContainText('8 tasks');
    await expect(work.getByRole('button').first()).toContainText('Check payments');
    await expect(page.getByRole('button', { name: /Verify bank transfers/ })).toBeInViewport();
    await expect(page.getByRole('button', { name: /Orders today/ })).toContainText('8');
    await expect(page.getByText('$14,794.30')).toBeVisible();
    await expect(page.getByRole('region', { name: 'Latest orders' }).getByRole('button', { name: /SO-9850426007/ })).toContainText('$7,337.15');
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    if (process.env.JONPC_ADMIN_PREVIEW_DIR) {
      await page.screenshot({ path: process.env.JONPC_ADMIN_PREVIEW_DIR + '/dashboard-' + width + '.png', fullPage: true });
    }
    await work.getByRole('button', { name: /Verify bank transfers/ }).click();
    await expect(page.locator('.admin-bank-row')).toContainText('$7,337.15');
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
  });
}

test('admin shortcuts and pagination reach an older order', async ({ page }) => {
  const requests = await mockAdmin(page);
  await page.getByRole('button', { name: /Check payments/ }).click();
  await expect(page.locator('.ops-order-link')).toHaveText(orders[26].orderReference);
  expect(requests.some(r => r.includes('queue=PAYMENT'))).toBeTruthy();
  await page.getByRole('button', { name: 'View all orders' }).click();
  await page.getByRole('button', { name: 'Next' }).click();
  await expect(page.locator('.ops-order-link')).toHaveCount(2);
  await page.getByRole('button', { name: 'Overview' }).click();
  await page.getByRole('button', { name: /SO-9850426007/ }).click();
  await expect(page.getByRole('complementary', { name: /Order SO-/ })).toContainText('$7,337.15');
  await page.getByRole('button', { name: 'Close order' }).click();
  await page.getByRole('button', { name: /Review custom builds/ }).click();
  await expect(page.getByText('BUILD-101')).toBeVisible();
  expect(requests.some(r => r.includes('custom-build-review?pending=true'))).toBeTruthy();
  await page.getByRole('button', { name: 'Overview' }).click();
  await page.getByRole('button', { name: /Orders today/ }).click();
  await expect(page.locator('.ops-order-link')).toHaveCount(25);
  expect(requests.some(r => r.includes('queue=TODAY'))).toBeTruthy();
});

test('admin distinguishes empty queues from incomplete data', async ({ page }) => {
  await mockAdmin(page, 'empty');
  await expect(page.getByText('No tasks waiting.')).toBeVisible();
  await expect(page.getByText('No orders yet.')).toBeVisible();
  await page.unrouteAll();
  await mockAdmin(page, 'failed');
  await page.reload();
  await expect(page.getByRole('alert')).toContainText('Bank queue unavailable');
  await expect(page.getByText('No tasks waiting.')).toHaveCount(0);
});

test('customer cannot load admin queues', async ({ page }) => {
  const requests = await mockAdmin(page, 'customer');
  await expect(page.getByText('Access restricted.')).toBeVisible();
  expect(requests).toEqual([]);
});
