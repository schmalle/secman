import { test, expect, request as apiRequest, type Page, type TestInfo } from '@playwright/test';
import { randomBytes, randomInt } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { requireIsolatedTarget } from './helpers/isolated-target';
import { loginViaApi } from './helpers/session';

// AWS public IP import tab and register page against the disposable stack (docs/AWS_PUBLIC_IPS.md).
// Made-up accounts and addresses only; nothing is scanned.

const tag = randomBytes(4).toString('hex');
const plain = { username: `awsip-plain-${tag}`, password: `E2eIp!${randomBytes(8).toString('hex')}` };
const account = () => `${randomInt(1, 10)}${String(randomInt(0, 99_999_999_999)).padStart(11, '0')}`;
const accounts = { mixed: account(), unowned: account(), large: account() };
const net = `5.${randomInt(20, 220)}.${randomInt(1, 250)}`;
const web = `${net}.101`;
const nat = `${net}.102`;
const unowned = `${net}.103`;
const large = Array.from({ length: 12 }, (_, index) => `${net}.${110 + index}`);
const owner = `awsip-owner-${tag}@e2e.test`;

/** A file stamped [hoursAgo] back, so that a later file in the run counts as newer. */
function csv(name: string, hoursAgo: number, rows: [string, string, string][]) {
  const at = new Date(Date.now() - hoursAgo * 3_600_000).toISOString().slice(0, 19).replace('T', '-');
  const lines = rows.map(([accountId, addresses, mail]) => `${at};${accountId};${addresses};${mail}`);
  return {
    name, mimeType: 'text/csv',
    buffer: Buffer.from(['Timestamp;Account ID;Elastic IP;Account Owner', ...lines, ''].join('\n')),
  };
}

const first = csv('first.csv', 2, [
  [accounts.mixed, `${web}|${nat} (NAT Gateway)|10.0.0.1`, owner],
  [accounts.unowned, unowned, 'Not found'],
  [accounts.large, large.join('|'), owner],
]);
const shrunk = csv('shrunk.csv', 1, [[accounts.large, large[0], owner]]);

type Counts = { active: number; scannable: number; notScannable: number; retired: number };
let problems: string[] = [];
let forbiddenExpected = false;

test.describe.configure({ mode: 'serial' });

test.beforeAll(async () => {
  requireIsolatedTarget();
  const api = await apiRequest.newContext({ baseURL: process.env.SECMAN_E2E_BACKEND_URL });
  const post = async (path: string, data: unknown) => {
    const response = await api.post(path, { data });
    expect(response.ok(), `fixture ${path}: HTTP ${response.status()}`).toBe(true);
  };
  await post('/api/auth/login', {
    username: process.env.SECMAN_E2E_ADMIN_NAME, password: process.env.SECMAN_E2E_ADMIN_PASS,
  });
  await post('/api/users', { ...plain, email: `${plain.username}@e2e.test`, roles: ['USER'] });
  await api.dispose();
});

test.beforeEach(({ page }) => {
  problems = [];
  forbiddenExpected = false;
  page.on('pageerror', error => problems.push(`pageerror: ${error.message}`));
  page.on('console', message => {
    if (message.type() !== 'error') return;
    // The browser itself logs a refused request; that is the role check working.
    if (forbiddenExpected && message.text().includes('status of 403')) return;
    problems.push(`console: ${message.text()}`);
  });
});

test.afterEach(() => {
  expect(problems).toEqual([]);
});

/** Navigates and waits for the islands to hydrate. */
async function open(page: Page, path: string): Promise<void> {
  await page.goto(path);
  await page.waitForLoadState('networkidle');
}

/** The register as the signed-in user gets it, for checks behind the page. */
async function register(page: Page, query = ''): Promise<{ totalElements: number; counts: Counts }> {
  const response = await page.request.get(`/api/aws-public-ips?size=1${query}`);
  expect(response.status()).toBe(200);
  return response.json();
}

const result = (page: Page) => page.getByRole('region', { name: /^(Preview|Import done)/ });
const previewTile = (page: Page, label: string) =>
  result(page).locator('.col').filter({ has: page.getByText(label, { exact: true }) }).locator('.fs-4');
const pageTile = (page: Page, label: string) =>
  page.locator('.card-body').filter({ has: page.getByText(label, { exact: true }) }).locator('.fs-3');
const rowOf = (page: Page, ip: string) => page.getByRole('row').filter({ hasText: ip });

/** Chooses a file on the import tab and previews it. */
async function preview(page: Page, file: ReturnType<typeof csv>): Promise<void> {
  await page.locator('#aws-ip-file').setInputFiles(file);
  await page.getByRole('button', { name: 'Preview', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Preview, nothing is saved yet' })).toBeVisible();
}

/**
 * Light and dark colour scheme at desktop width, then 390 px without sideways scrolling.
 * The app has no theme of its own today, so the two desktop pictures should look the same.
 */
async function capture(page: Page, testInfo: TestInfo, name: string): Promise<void> {
  const desktop = page.viewportSize()!;
  for (const colorScheme of ['light', 'dark'] as const) {
    await page.emulateMedia({ colorScheme });
    await page.screenshot({ path: testInfo.outputPath(`${name}-${colorScheme}.png`), fullPage: true });
  }
  await page.emulateMedia({ colorScheme: 'light' });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: testInfo.outputPath(`${name}-390.png`), fullPage: true });
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow, `${name}: horizontal overflow at 390 px`).toBeLessThanOrEqual(0);
  await page.setViewportSize(desktop);
}

test('admin previews a file, nothing is stored, then imports it', async ({ page }, testInfo) => {
  await loginViaApi(page);
  const before = (await register(page)).counts;
  await open(page, '/import?type=aws-public-ips');
  await preview(page, first);

  for (const [label, value] of [['New', '15'], ['Rejected', '1'], ['Not scanned (NAT)', '1'], ['Retired', '0']]) {
    await expect(previewTile(page, label)).toHaveText(value);
  }
  await expect(rowOf(page, '10.0.0.1').filter({ hasText: 'Error' })).toBeVisible();
  await expect(rowOf(page, 'Not found').filter({ hasText: 'Warning' })).toBeVisible();
  await expect(rowOf(page, nat)).toContainText('NAT gateway, not scanned');
  expect((await register(page, `&accountId=${accounts.mixed}`)).totalElements).toBe(0);
  expect((await register(page)).counts).toEqual(before);
  await capture(page, testInfo, 'import-preview');

  // Another file makes the shown preview meaningless.
  await page.locator('#aws-ip-file').setInputFiles(shrunk);
  await expect(result(page)).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Import', exact: true })).toHaveCount(0);

  await preview(page, first);
  await page.getByRole('button', { name: 'Import', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Import done' })).toBeVisible();
  expect((await register(page)).counts).toEqual({
    active: before.active + 15, scannable: before.scannable + 14,
    notScannable: before.notScannable + 1, retired: before.retired,
  });
  await page.getByRole('link', { name: 'View internet-facing addresses' }).click();
  await page.waitForURL('**/aws-public-ips');
});

test('the register page shows tiles, rows, filters and the export', async ({ page }, testInfo) => {
  await loginViaApi(page);
  const counts = (await register(page)).counts;
  await open(page, '/aws-public-ips');

  await expect(page.locator('#sidebar a[href="/aws-public-ips"]')).toBeVisible();
  await expect(pageTile(page, 'Active')).toHaveText(String(counts.active));
  await expect(pageTile(page, 'Scanned')).toHaveText(String(counts.scannable));
  await expect(pageTile(page, 'NAT gateway, not scanned')).toHaveText(String(counts.notScannable));
  for (const ip of [web, nat, unowned]) await expect(rowOf(page, ip)).toBeVisible();
  await expect(rowOf(page, nat)).toContainText('NAT gateway, not scanned');
  await expect(rowOf(page, unowned)).toContainText('CLI-IMPORT');
  await capture(page, testInfo, 'register');

  await page.getByLabel('Scanning').selectOption('false');
  await expect(page).toHaveURL(/scannable=false/);
  await expect(rowOf(page, nat)).toBeVisible();
  await expect(rowOf(page, web)).toHaveCount(0);
  await page.getByLabel('Scanning').selectOption('');
  await page.getByLabel('AWS account').fill(accounts.unowned);
  await expect(rowOf(page, web)).toHaveCount(0);
  await expect(rowOf(page, unowned)).toBeVisible();

  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByRole('button', { name: 'Export to Excel' }).click(),
  ]);
  expect(download.suggestedFilename()).toMatch(/\.xlsx$/);
  const saved = testInfo.outputPath('export.xlsx');
  await download.saveAs(saved);
  expect(readFileSync(saved).subarray(0, 2).toString()).toBe('PK');
});

test('retiring many addresses needs the confirmation checkbox', async ({ page }, testInfo) => {
  await loginViaApi(page);
  const before = (await register(page)).counts;
  await open(page, '/import?type=aws-public-ips');
  await preview(page, shrunk);

  await expect(result(page).getByText('Import blocked.')).toBeVisible();
  await expect(result(page)).toContainText('11 of 12');
  const importButton = page.getByRole('button', { name: 'Import', exact: true });
  await expect(importButton).toBeDisabled();
  await page.screenshot({ path: testInfo.outputPath('import-blocked.png'), fullPage: true });
  expect((await register(page)).counts).toEqual(before);

  await page.getByLabel('The file is complete. Retire the missing addresses.').check();
  await importButton.click();
  await expect(page.getByRole('heading', { name: 'Import done' })).toBeVisible();
  await expect(previewTile(page, 'Retired')).toHaveText('11');
  expect((await register(page)).counts.retired).toBe(before.retired + 11);

  await open(page, `/aws-public-ips?state=RETIRED&accountId=${accounts.large}`);
  await expect(rowOf(page, large[1])).toContainText('Retired');
  await expect(rowOf(page, large[0])).toHaveCount(0);
});

test('a plain user has no sidebar link and gets an access message', async ({ page }) => {
  forbiddenExpected = true;
  await loginViaApi(page, plain.username, plain.password);
  await open(page, '/aws-public-ips');

  await expect(page.getByRole('alert').filter({ hasText: 'You do not have permission' })).toBeVisible();
  await expect(page.locator('#sidebar a[href="/aws-public-ips"]')).toHaveCount(0);
  await expect(page.getByRole('table')).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Export to Excel' })).toHaveCount(0);
});
