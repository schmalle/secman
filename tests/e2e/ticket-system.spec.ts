import { test, expect, request as apiRequest, type Browser, type Page } from '@playwright/test';
import { randomBytes, randomInt } from 'node:crypto';
import { requireIsolatedTarget } from './helpers/isolated-target';

// The account-ticket pages, end to end: create (single and bulk), preview, list, close,
// reopen and what a user without the account or the role gets to see.
// Run through scripts/test/test-ticket-suite.sh, which supplies the disposable stack.

const tag = randomBytes(4).toString('hex');
const password = `E2eTkt!${randomBytes(8).toString('hex')}`;
const account = `1${String(randomInt(0, 99_999_999_999)).padStart(11, '0')}`;
const title = `UI finding ${tag}`;
const users = {
  defence: { username: `ui-defence-${tag}`, roles: ['USER', 'CYBERDEF'] },
  owner: { username: `ui-owner-${tag}`, roles: ['USER'] },
  outsider: { username: `ui-outsider-${tag}`, roles: ['USER'] },
};
const emailOf = (name: keyof typeof users) => `${users[name].username}@e2e.test`;
let ticketUrl = '';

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
  for (const name of Object.keys(users) as (keyof typeof users)[]) {
    await post('/api/users', { ...users[name], email: emailOf(name), password });
  }
  await post('/api/user-mappings/bulk', { mappings: [{ email: emailOf('owner'), awsAccountId: account }], dryRun: false });
  await api.dispose();
});

/** A signed-in page of its own, which also collects uncaught page errors. */
async function signIn(browser: Browser, name: keyof typeof users): Promise<{ page: Page; errors: string[] }> {
  const page = await (await browser.newContext()).newPage();
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.goto('/login');
  await page.waitForLoadState('networkidle');
  await page.locator('#username').fill(users[name].username);
  await page.locator('#password').fill(password);
  await page.getByRole('button', { name: 'Login', exact: true }).click();
  await page.waitForURL(url => !url.pathname.includes('/login'));
  return { page, errors };
}

test('Cyber Defence previews and creates a ticket', async ({ browser }) => {
  const { page, errors } = await signIn(browser, 'defence');
  await page.goto('/cyberdef/new');
  await page.waitForLoadState('networkidle');
  const create = page.getByRole('button', { name: 'Create ticket' });
  await expect(create).toBeDisabled();
  await page.locator('#ticket-account').fill(account);
  await page.locator('#ticket-title').fill(title);
  await page.locator('label[for="sev-CRITICAL"]').click();
  await page.locator('#ticket-description').fill('Synthetic finding created by the browser test.');
  await expect(page.getByRole('listitem').filter({ hasText: emailOf('owner') })).toBeVisible();
  await create.click();
  await page.waitForURL(/\/security-tickets\/\d+$/);
  ticketUrl = new URL(page.url()).pathname;
  await expect(page.getByRole('heading', { name: /^CD-\d{4}-\d{6}$/ })).toBeVisible();
  await expect(page.getByRole('heading', { name: title })).toBeVisible();
  expect(errors).toEqual([]);
  await page.context().close();
});

test('the account owner finds the ticket and closes it with a note', async ({ browser }) => {
  const { page, errors } = await signIn(browser, 'owner');
  await page.goto('/security-tickets');
  await page.getByRole('row').filter({ hasText: title }).getByRole('link').click();
  await page.waitForURL(`**${ticketUrl}`);
  const close = page.getByRole('button', { name: 'Close ticket' });
  await expect(close).toBeDisabled();
  await page.locator('#ticket-comment').fill('Public access removed.');
  await close.click();
  await expect(page.getByRole('button', { name: 'Reopen ticket' })).toBeVisible();
  await expect(page.getByText('Public access removed.')).toBeVisible();
  expect(errors).toEqual([]);
  await page.context().close();
});

test('Cyber Defence reopens it with a reason', async ({ browser }) => {
  const { page, errors } = await signIn(browser, 'defence');
  await page.goto(ticketUrl);
  await page.waitForLoadState('networkidle');
  const reopen = page.getByRole('button', { name: 'Reopen ticket' });
  await expect(reopen).toBeDisabled();
  await page.locator('#ticket-comment').fill('Still reachable.');
  await reopen.click();
  await expect(page.getByRole('button', { name: 'Close ticket' })).toBeVisible();
  await expect(page.getByText('Still reachable.')).toBeVisible();
  expect(errors).toEqual([]);
  await page.context().close();
});

test('bulk import checks first, then creates the accepted rows', async ({ browser }) => {
  const { page, errors } = await signIn(browser, 'defence');
  await page.goto('/cyberdef/new');
  await page.waitForLoadState('networkidle');
  await page.getByRole('button', { name: 'Bulk import' }).click();
  const row = (n: number, accountId: string) => ({
    externalReference: `ui-bulk-${tag}-${n}`, awsAccountId: accountId, title: `UI bulk ${tag} ${n}`,
    severity: 'LOW', description: 'Synthetic',
  });
  await page.locator('#bulk-input').fill(JSON.stringify([row(1, account), row(2, account), row(3, '000000000000')]));
  await page.getByRole('button', { name: 'Check', exact: true }).click();
  await page.getByRole('button', { name: 'Create 2 tickets' }).click();
  await expect(page.getByText('Submitted')).toBeVisible();
  await page.goto('/security-tickets');
  await expect(page.getByRole('row').filter({ hasText: `UI bulk ${tag}` })).toHaveCount(2);
  expect(errors).toEqual([]);
  await page.context().close();
});

test('an outsider sees no ticket and cannot create one', async ({ browser }) => {
  const { page, errors } = await signIn(browser, 'outsider');
  await page.goto('/security-tickets');
  await expect(page.getByText('No security tickets here.')).toBeVisible();
  await page.goto(ticketUrl);
  await expect(page.getByText('This ticket does not exist or belongs to an account you cannot access.')).toBeVisible();
  await expect(page.getByText(title)).toHaveCount(0);
  await page.goto('/cyberdef/new');
  await expect(page.getByText('Only Cyber Defence (CYBERDEF) and administrators can create security tickets.')).toBeVisible();
  expect(errors).toEqual([]);
  await page.context().close();
});
