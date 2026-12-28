import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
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

type FetchCall = { url: string; init: RequestInit };

/** Replaces fetch with a stub answering [response] and recording every call. */
function stubFetch(t: TestContext, response: () => Response): FetchCall[] {
  const calls: FetchCall[] = [];
  t.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    calls.push({ url, init });
    return response();
  });
  return calls;
}

test('a rejected create answers 4xx with a result and counts as data', async (t) => {
  const rejected = { index: 0, outcome: 'REJECTED', errorCode: 'UNROUTABLE_ACCOUNT', dryRun: false, recipients: [], recipientsOverridden: false,
    errors: [{ field: 'awsAccountId', code: 'UNROUTABLE_ACCOUNT', message: 'nobody is allocated' }] };
  stubFetch(t, () => Response.json(rejected, { status: 422 }));

  const result = await securityTicketService.create({ awsAccountId: '123456789012', title: 't', severity: 'LOW', description: 'd' }, {});

  assert.deepEqual(result, { ok: true, status: 422, data: rejected });
});

test('an error body with a code passes through unchanged', async (t) => {
  const body = { error: 'VERSION_CONFLICT', message: 'The ticket changed', errors: [] };
  stubFetch(t, () => Response.json(body, { status: 409 }));

  assert.deepEqual(await securityTicketService.transition(7, 'CLOSED', 'done', 3), { ok: false, status: 409, error: body });
});

test('an error that is not JSON becomes HTTP_<status> with the status text', async (t) => {
  stubFetch(t, () => new Response('<html>boom</html>', { status: 502, statusText: 'Bad Gateway' }));

  assert.deepEqual(await securityTicketService.get(7), { ok: false, status: 502, error: { error: 'HTTP_502', message: 'Bad Gateway' } });
});

test('an error without status text or a code still names the status', async (t) => {
  stubFetch(t, () => new Response(JSON.stringify({ unexpected: true }), { status: 500 }));

  const result = await securityTicketService.summary();
  assert.deepEqual(result, { ok: false, status: 500, error: { error: 'HTTP_500', message: 'Request failed' } });
});

test('a failed detail read keeps the error and adds no defaults', async (t) => {
  stubFetch(t, () => Response.json({ error: 'NOT_FOUND', message: 'Ticket not found', errors: [] }, { status: 404 }));

  const result = await securityTicketService.get(99);
  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.error, 'NOT_FOUND');
});

test('the list sends its filters, defaults and an encoded search', async (t) => {
  const calls = stubFetch(t, () => Response.json({ content: [], totalElements: 0, totalPages: 0, page: 0, size: 25 }));

  await securityTicketService.list({ status: 'OPEN', q: 'a b&c=d/é', page: 2, size: 50 });
  await securityTicketService.list({});
  await securityTicketService.list({ q: '' });

  const params = (call: FetchCall) => new URL(call.url, 'https://secman.example.test').searchParams;
  assert.equal(calls[0].url, '/api/security-tickets?status=OPEN&q=a+b%26c%3Dd%2F%C3%A9&page=2&size=50');
  assert.equal(params(calls[0]).get('q'), 'a b&c=d/é');
  assert.equal(calls[1].url, '/api/security-tickets?page=0&size=25');
  assert.equal(params(calls[2]).has('q'), false);
  assert.equal(calls[0].init.method, 'GET');
  assert.equal(calls[0].init.credentials, 'include');
});

test('the account picker URL-encodes the query and asks for ten', async (t) => {
  const calls = stubFetch(t, () => Response.json([]));

  await securityTicketService.accounts('pay & co/é#?');

  assert.equal(calls[0].url, '/api/security-tickets/accounts?q=pay%20%26%20co%2F%C3%A9%23%3F&limit=10');
});

test('a transition sends the version and leaves out an empty comment', async (t) => {
  const calls = stubFetch(t, () => Response.json({ ticket: { id: 7 } }));

  await securityTicketService.transition(7, 'CLOSED', '', 3);
  await securityTicketService.transition(7, 'OPEN', 'still public', 4);

  assert.equal(calls[0].url, '/api/security-tickets/7/transitions');
  assert.equal(calls[0].init.method, 'POST');
  assert.deepEqual(JSON.parse(calls[0].init.body as string), { toStatus: 'CLOSED', expectedVersion: 3 });
  assert.deepEqual(JSON.parse(calls[1].init.body as string), { toStatus: 'OPEN', comment: 'still public', expectedVersion: 4 });
  assert.equal((calls[0].init.headers as Record<string, string>)['Content-Type'], 'application/json');
});

test('create, batch and comment post the documented bodies to the documented paths', async (t) => {
  const calls = stubFetch(t, () => Response.json({ ticket: { id: 7 } }));
  const ticket = { awsAccountId: '123456789012', title: 't', severity: 'LOW', description: 'd' };

  await securityTicketService.create(ticket, { dryRun: true });
  await securityTicketService.createBatch([ticket, ticket], { recipients: ['a@x.example'] });
  await securityTicketService.comment(7, 'hello');

  assert.deepEqual(calls.map(c => c.url), ['/api/security-tickets', '/api/security-tickets/batch', '/api/security-tickets/7/comments']);
  assert.deepEqual(JSON.parse(calls[0].init.body as string), { ticket, delivery: { dryRun: true } });
  assert.deepEqual(JSON.parse(calls[1].init.body as string), { tickets: [ticket, ticket], delivery: { recipients: ['a@x.example'] } });
  assert.deepEqual(JSON.parse(calls[2].init.body as string), { comment: 'hello' });
});

test('a failed network call rejects instead of returning a result', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => { throw new TypeError('network down'); });

  await assert.rejects(securityTicketService.summary(), /network down/);
});
