import { test, expect } from '@playwright/test';
import { requireIsolatedTarget } from './helpers/isolated-target';

test('search from a later outdated-assets page requests only page zero', async ({ page }) => {
  requireIsolatedTarget();
  const login = await page.request.post('/api/auth/login', {
    data: { username: process.env.SECMAN_ADMIN_NAME!, password: process.env.SECMAN_ADMIN_PASS! },
  });
  expect(login.ok()).toBeTruthy();
  await page.addInitScript(user => sessionStorage.setItem('user', JSON.stringify(user)), await login.json());

  const requests: number[] = [];
  await page.route('**/api/outdated-assets?*', async route => {
    const url = new URL(route.request().url());
    const pageNumber = Number(url.searchParams.get('page'));
    if (url.searchParams.has('searchTerm')) requests.push(pageNumber);
    const searching = url.searchParams.has('searchTerm');
    await route.fulfill({
      json: {
        content: searching ? [] : [{ id: pageNumber + 1, assetId: pageNumber + 1, assetName: `Asset ${pageNumber + 1}` }],
        totalElements: searching ? 0 : 21,
        totalPages: searching ? 0 : 2,
        size: 20,
        number: pageNumber,
      },
    });
  });

  await page.goto('/outdated-assets');
  await page.getByRole('button', { name: 'Next' }).click();
  await expect(page.getByText('2 of 2')).toBeVisible();
  await page.getByLabel('Search Asset Name').fill('missing-asset');
  await page.getByRole('button', { name: 'Search', exact: true }).click();
  await expect(page.getByText('No assets currently have overdue vulnerabilities.')).toBeVisible();
  expect(requests).toEqual([0]);
});
