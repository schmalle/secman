import { test, expect, type Page } from '@playwright/test';
import { loginViaApi, requireEnv } from './helpers/session';

/**
 * No ISMS page may throw, empty or filled. The empty pass catches fields the serializer omits;
 * the filled pass catches shape mismatches that only show once rows are rendered.
 */

requireEnv('SECMAN_ADMIN_NAME', 'SECMAN_ADMIN_PASS');

const PAGES = [
  '', '/context', '/responsibilities', '/documents', '/soa', '/risk-treatment', '/objectives',
  '/awareness', '/audits', '/management-reviews', '/corrective-actions', '/auditor-export', '/ai',
].map((suffix) => `/isms${suffix}`);

function collectErrors(page: Page): string[] {
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(`${page.url()}: ${error.message}`));
  page.on('console', (message) => {
    if (message.type() === 'error') errors.push(`${page.url()}: ${message.text()}`);
  });
  return errors;
}

async function visit(page: Page, path: string) {
  await page.goto(path);
  await page.waitForLoadState('load');
  // The exception badge keeps an SSE stream open, so 'networkidle' never happens.
  await expect(page.getByRole('heading', { level: 2 }).first()).toBeVisible();
  await expect(page.getByText('Loading...', { exact: true })).toHaveCount(0);
}

async function create(page: Page, path: string, data: object) {
  const response = await page.request.post(`/api/isms${path}`, { data });
  expect(response.ok(), `POST ${path}: ${response.status()} ${await response.text()}`).toBeTruthy();
  return response.json();
}

test('every ISMS page renders without JavaScript errors, empty and filled', async ({ page }) => {
  test.setTimeout(240_000);
  await loginViaApi(page);
  const errors = collectErrors(page);

  for (const path of PAGES) await visit(page, path);
  expect(errors, 'empty workspace').toEqual([]);

  const tabs = page.getByText(/^(Vulnerabilities|Compliance|ISMS)$/);
  await expect(tabs.first()).toHaveText('Vulnerabilities');

  await create(page, '/context-issues', { kind: 'EXTERNAL', title: 'Issue one', impact: 'HIGH' });
  await create(page, '/interested-parties', { name: 'Regulator one', category: 'REGULATOR' });
  await create(page, '/responsibilities', { roleName: 'Role one' });
  await create(page, '/documents', { docCode: 'POL-1', title: 'Document one', docType: 'POLICY', classification: 'INTERNAL', reviewIntervalMonths: 12 });
  await create(page, '/objectives', { title: 'Objective one', metric: 'm', targetValue: 90, direction: 'AT_LEAST', kpiSource: 'MANUAL' });
  await create(page, '/awareness', { title: 'Training one', kind: 'TRAINING' });
  await create(page, '/audits', { title: 'Audit one', plannedStart: '2027-01-10' });
  await create(page, '/management-reviews', { title: 'Review one', reviewDate: '2027-02-01' });
  await create(page, '/corrective-actions', { kind: 'IMPROVEMENT', source: 'OTHER', title: 'Action one' });

  const rows: Record<string, string> = {
    '/isms/context': 'Regulator one', '/isms/responsibilities': 'Role one', '/isms/documents': 'Document one',
    '/isms/objectives': 'Objective one', '/isms/awareness': 'Training one', '/isms/audits': 'Audit one',
    '/isms/management-reviews': 'Review one', '/isms/corrective-actions': 'Action one',
  };
  for (const path of PAGES) {
    await visit(page, path);
    if (rows[path]) await expect(page.getByText(rows[path]).first()).toBeVisible();
  }

  const details = { '/isms/documents': 'Document one', '/isms/audits': 'Audit one', '/isms/management-reviews': 'Review one', '/isms/corrective-actions': 'Action one' };
  for (const [path, title] of Object.entries(details)) {
    await visit(page, path);
    await page.getByRole('button', { name: title, exact: true }).click();
    await expect(page.getByRole('dialog')).toBeVisible();
    await expect(page.getByRole('dialog').getByText('Loading...', { exact: true })).toHaveCount(0);
  }

  await visit(page, '/isms/soa');
  await page.getByRole('button', { name: 'Edit 5.1', exact: true }).click();
  await expect(page.getByRole('dialog')).toBeVisible();
  const admin = process.env.SECMAN_ADMIN_NAME!;
  await page.getByRole('dialog').getByRole('combobox', { name: 'Owner' }).selectOption(admin);
  await page.getByRole('dialog').getByRole('button', { name: 'Save' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(page.getByRole('cell', { name: admin, exact: true })).toBeVisible();

  await visit(page, '/isms/responsibilities');
  page.once('dialog', (dialog) => dialog.accept());
  await page.getByRole('button', { name: 'Add example roles' }).click();
  await expect(page.getByRole('cell', { name: 'ISMS manager', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Add example roles' })).toBeDisabled();

  await visit(page, '/isms/context');
  await expect(page.getByTitle(/^What the ISMS covers/)).toBeVisible();
  await page.getByRole('button', { name: 'AI suggest' }).click();
  await expect(page.getByRole('dialog').getByText('AI assistance is not available')).toBeVisible();

  await visit(page, '/isms');
  await expect(page.getByTitle('Open actions whose due date has passed.')).toBeVisible();
  expect(errors, 'filled workspace').toEqual([]);
});
