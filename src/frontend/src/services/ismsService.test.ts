import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ismsApi } from './ismsService';

const party = { id: 1, name: 'Regulator' };

test('registers served as a page envelope reach the pages as arrays', async () => {
  const originalFetch = globalThis.fetch;
  const urls: string[] = [];
  globalThis.fetch = (async (url: string) => {
    urls.push(String(url));
    return new Response(JSON.stringify({ items: [party], total: 1, page: 0, size: 200 }), { status: 200 });
  }) as typeof fetch;
  try {
    for (const load of [ismsApi.listContextIssues, ismsApi.listInterestedParties, ismsApi.listResponsibilities]) {
      assert.deepEqual(await load(), [party]);
    }
    await ismsApi.listContextIssues('EXTERNAL');
  } finally {
    globalThis.fetch = originalFetch;
  }
  // The server pages at 50 by default; the registers render one table, so ask for the maximum.
  assert.ok(urls.every((url) => url.includes('size=200')), urls.join(' '));
  assert.ok(urls.at(-1)?.includes('kind=EXTERNAL'));
});
