import assert from 'node:assert/strict';
import test from 'node:test';
import { securityTicketService } from './securityTicketService.ts';

test('ticket pages restore an omitted empty content list', async (t) => {
  const page = { totalElements: 0, totalPages: 0, page: 0, size: 25 };
  t.mock.method(globalThis, 'fetch', async () => Response.json(page));

  assert.deepEqual(await securityTicketService.list({}), { ok: true, status: 200, data: { ...page, content: [] } });
});

test('ticket pages reject malformed rows', async (t) => {
  const page = { totalElements: 1, totalPages: 1, page: 0, size: 25, content: [null] };
  t.mock.method(globalThis, 'fetch', async () => Response.json(page));

  const result = await securityTicketService.list({});
  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.error, 'INVALID_RESPONSE');
});

test('ticket details restore omitted empty collections', async (t) => {
  const detail = { ticket: { id: 7 }, description: 'd', recommendedAction: null, recipientCount: 2, closedAt: null,
    canComment: true, canManageDelivery: false };
  t.mock.method(globalThis, 'fetch', async () => Response.json(detail));

  const result = await securityTicketService.get(7);
  assert.equal(result.ok, true);
  if (result.ok) {
    for (const key of ['cves', 'resources', 'references', 'events', 'allowedTransitions', 'commentRequiredFor'] as const) {
      assert.deepEqual(result.data[key], []);
    }
  }
});
