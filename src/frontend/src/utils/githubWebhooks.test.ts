import assert from 'node:assert/strict';
import test from 'node:test';
import {
  deliveryStatusBadge,
  endpointSummary,
  eventLabel,
  lastDeliverySummary,
  secretIndicator,
  visibleDetail,
  webhookUrl,
} from './githubWebhooks.ts';

test('the webhook URL joins the origin and the server path with exactly one slash', () => {
  assert.equal(webhookUrl('https://secman.example.com', '/api/public/github/webhooks/3'), 'https://secman.example.com/api/public/github/webhooks/3');
  assert.equal(webhookUrl('https://secman.example.com/', '/api/public/github/webhooks/3'), 'https://secman.example.com/api/public/github/webhooks/3');
  assert.equal(webhookUrl('https://secman.example.com', 'api/public/github/webhooks/3'), 'https://secman.example.com/api/public/github/webhooks/3');
});

test('delivery status badges cover every status and fall back for unknown ones', () => {
  assert.equal(deliveryStatusBadge('QUEUED').label, 'Queued');
  assert.equal(deliveryStatusBadge('PROCESSING').label, 'Processing');
  assert.equal(deliveryStatusBadge('DONE').className, 'bg-success');
  assert.equal(deliveryStatusBadge('IGNORED').label, 'Ignored');
  assert.equal(deliveryStatusBadge('FAILED').className, 'bg-danger');
  assert.equal(deliveryStatusBadge('???').label, 'Unknown');
  assert.equal(deliveryStatusBadge(null).label, 'Unknown');
});

test('the event label shows the action when there is one', () => {
  assert.equal(eventLabel({ event: 'dependabot_alert', action: 'created' }), 'dependabot_alert / created');
  assert.equal(eventLabel({ event: 'ping', action: null }), 'ping');
});

test('the secret indicator only ever says whether a secret is set', () => {
  assert.equal(secretIndicator({ secretConfigured: true }).label, 'Secret configured');
  const missing = secretIndicator({ secretConfigured: false });
  assert.equal(missing.label, 'No secret');
  assert.match(missing.hint, /refused/);
});

test('the endpoint summary distinguishes off, idle and busy', () => {
  assert.match(endpointSummary({ webhooksEnabled: false, queued: 0 }), /switched off/);
  assert.match(endpointSummary({ webhooksEnabled: true, queued: 0 }), /nothing is waiting/);
  assert.match(endpointSummary({ webhooksEnabled: true, queued: 4 }), /4 deliveries/);
});

test('the last delivery reads never or time and status', () => {
  assert.equal(lastDeliverySummary({ lastDeliveryAt: null, lastDeliveryStatus: null }), 'never');
  assert.equal(lastDeliverySummary({ lastDeliveryAt: '2026-12-19T10:00:00Z', lastDeliveryStatus: 'DONE' }), '2026-12-19T10:00:00Z (done)');
});

test('details are flattened and bounded', () => {
  assert.equal(visibleDetail('a\r\nb\tc'), 'a b c');
  assert.equal(visibleDetail(null), '');
  assert.equal(visibleDetail('x'.repeat(200), 10), 'xxxxxxxxxx...');
});
