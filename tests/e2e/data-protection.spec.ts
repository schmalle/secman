import { test, expect } from '@playwright/test';
import { loginViaApi, requireEnv } from './helpers/session';

/** The Data Protection tab opens the register; an entry can be created, activated and traced without JS errors. */

requireEnv('SECMAN_ADMIN_NAME', 'SECMAN_ADMIN_PASS');

test('records of processing: tab, create, activate, history, settings and export', async ({ page }) => {
  await loginViaApi(page);
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => { if (message.type() === 'error') errors.push(message.text()); });

  await page.goto('/');
  await page.getByRole('navigation', { name: 'Workspaces' }).getByRole('link', { name: 'Data Protection' }).click();
  await expect(page).toHaveURL(/\/data-protection$/);
  await expect(page.getByRole('heading', { level: 2, name: 'Records of Processing Activities' })).toBeVisible();

  const name = `Payroll ${Date.now()}`;
  const dialog = page.getByRole('dialog');
  await page.getByRole('button', { name: 'Add processing activity' }).click();
  await dialog.getByLabel('Name', { exact: true }).fill(name);
  await dialog.getByRole('button', { name: 'Save' }).click();
  await expect(dialog).toHaveCount(0);

  const row = page.getByRole('row').filter({ hasText: name });
  await expect(row).toContainText('Draft');
  await row.getByRole('button', { name: 'Edit' }).click();
  const values = { Purpose: 'Pay salaries', 'Data subjects': 'Employees', 'Data categories': 'Bank details', Recipients: 'Tax office' };
  for (const [label, value] of Object.entries(values)) await dialog.getByLabel(label, { exact: true }).fill(value);
  await dialog.getByTitle('Status', { exact: true }).selectOption('ACTIVE');
  await dialog.getByRole('button', { name: 'Save' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(row).toContainText('Active');
  await expect(row.getByRole('button', { name: 'Delete' })).toHaveCount(0);

  await row.getByRole('button', { name: 'History' }).click();
  await expect(dialog.getByRole('cell', { name: 'Pay salaries' })).toBeVisible();
  await dialog.getByRole('button', { name: 'Close' }).click();

  await page.getByRole('button', { name: 'Controller details' }).click();
  await dialog.getByLabel('Controller', { exact: true }).fill('Example Ltd');
  await dialog.getByRole('button', { name: 'Save' }).click();
  await expect(dialog).toHaveCount(0);

  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Export' }).click();
  expect((await download).suggestedFilename()).toMatch(/^processing_activities_.*\.xlsx$/);
  expect(errors).toEqual([]);
});

test('API rules: activation, one-way draft, deletion, application link and role gate', async ({ page, playwright, baseURL }) => {
  await loginViaApi(page);
  const base = '/api/processing-activities';
  const tag = Date.now();
  const status = async (response: Promise<{ status(): number }>) => (await response).status();
  const complete = { name: `Rules ${tag}`, purpose: 'p', dataSubjects: 's', dataCategories: 'c', recipients: 'r', status: 'ACTIVE' };

  expect(await status(page.request.post(base, { data: { name: 'Thin', status: 'ACTIVE' } }))).toBe(400);

  const application = await (await page.request.post('/api/applications', {
    data: { name: `App ${tag}`, businessOwner: 'Owner', applicationManager: 'Manager' },
  })).json();
  const created = await page.request.post(base, { data: { ...complete, applicationIds: [application.id] } });
  expect(created.status(), await created.text()).toBe(201);
  const entry = `${base}/${(await created.json()).id}`;

  expect(await status(page.request.put(entry, { data: { ...complete, status: 'DRAFT' } }))).toBe(400);
  expect(await status(page.request.delete(entry))).toBe(400);
  expect(await status(page.request.delete(`/api/applications/${application.id}`))).toBe(409);
  expect(await status(page.request.put(entry, { data: complete }))).toBe(200);
  const history = await (await page.request.get(`${entry}/history`)).json();
  expect(history.items[0]).toMatchObject({ field: 'Applications', newValue: null });
  expect(await status(page.request.delete(`/api/applications/${application.id}`))).toBe(204);

  const draft = await (await page.request.post(base, { data: { name: `Draft ${tag}` } })).json();
  expect(await status(page.request.delete(`${base}/${draft.id}`))).toBe(204);

  const password = `E2e-${crypto.randomUUID()}`;
  for (const [role, expected] of [['DPMANAGER', 200], ['SECCHAMPION', 403], ['ISMS_MANAGER', 403], ['USER', 403]] as const) {
    const username = `ropa-${role.toLowerCase()}-${tag}`;
    const user = await page.request.post('/api/users', { data: { username, email: `${username}@example.test`, password, roles: [...new Set(['USER', role])] } });
    expect(user.ok(), `create ${role}: ${user.status()} ${await user.text()}`).toBeTruthy();
    const session = await playwright.request.newContext({ baseURL, ignoreHTTPSErrors: true });
    expect((await session.post('/api/auth/login', { data: { username, password } })).ok()).toBeTruthy();
    for (const path of ['', '/settings', '/export', `/${entry.split('/').pop()}/history`]) {
      expect(await status(session.get(`${base}${path}`)), `${role} GET ${path}`).toBe(expected);
    }
    await session.dispose();
  }
});
