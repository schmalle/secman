import assert from 'node:assert/strict';
import test from 'node:test';
import {
  arnAccount, buildRequest, bulkDelivery, prepareBulk, dueText, emptyDraft, errorsByField, foreignArns, newReference, parseBulk, parseCsv,
  parseResourceLines, readyForPreview, slaLabel, splitList, type TicketMeta,
} from './securityTicketLogic.ts';

test('lists split on commas, semicolons and whitespace and drop repeats', () => {
  assert.deepEqual(splitList(' CVE-1, CVE-2;CVE-1\nCVE-3 '), ['CVE-1', 'CVE-2', 'CVE-3']);
  assert.deepEqual(splitList(''), []);
});

test('resource lines: ARNs pass through, TYPE=id@region is parsed, bare ids stay bare', () => {
  assert.deepEqual(parseResourceLines('arn:aws:ec2:eu-central-1:123456789012:instance/i-1\n\nHOSTNAME=web01@eu-west-1\ni-2\nS3_BUCKET=a@b.example'), [
    { identifier: 'arn:aws:ec2:eu-central-1:123456789012:instance/i-1' },
    { type: 'HOSTNAME', identifier: 'web01', region: 'eu-west-1' },
    { identifier: 'i-2' },
    { type: 'S3_BUCKET', identifier: 'a@b.example' },
  ]);
});

test('ARN accounts are read and foreign ones flagged', () => {
  assert.equal(arnAccount('arn:aws:iam::123456789012:role/x'), '123456789012');
  assert.equal(arnAccount('arn:aws:s3:::bucket'), '');
  assert.equal(arnAccount('i-0abc'), null);
  const text = 'arn:aws:ec2:eu-central-1:123456789012:instance/i-1\narn:aws:rds:eu-central-1:210987654321:snapshot:s\narn:aws:s3:::b';
  assert.deepEqual(foreignArns(text, '123456789012'), ['arn:aws:rds:eu-central-1:210987654321:snapshot:s']);
  assert.deepEqual(foreignArns(text, 'not-an-id'), []);
});

test('the request separates the finding from delivery and carries the idempotency key', () => {
  const draft = { ...emptyDraft(), awsAccountId: ' 123456789012 ', title: 't', description: 'd', cvesText: 'CVE-2026-1, CVE-2026-1',
    deliverTo: 'specific' as const, recipientsText: 'a@x.example b@x.example', allowUnrouted: true };
  const { ticket, delivery } = buildRequest(draft, 'ui-1', true);
  assert.equal(ticket.externalReference, 'ui-1');
  assert.equal(ticket.awsAccountId, '123456789012');
  assert.deepEqual(ticket.cves, ['CVE-2026-1']);
  assert.equal(ticket.dueAt, undefined);
  assert.deepEqual(delivery, { dryRun: true, recipients: ['a@x.example', 'b@x.example'] });

  const owners = buildRequest({ ...draft, deliverTo: 'owners' }, 'ui-1', false).delivery;
  assert.deepEqual(owners, { dryRun: false, allowUnrouted: true });
});

test('preview starts only once account, title and description are filled', () => {
  assert.equal(readyForPreview(emptyDraft()), false);
  assert.equal(readyForPreview({ ...emptyDraft(), awsAccountId: '123456789012', title: 't', description: 'd' }), true);
  assert.equal(readyForPreview({ ...emptyDraft(), awsAccountId: '1234', title: 't', description: 'd' }), false);
});

test('server field errors land on the matching form field', () => {
  const byField = errorsByField([
    { field: 'title', code: 'REQUIRED', message: 'title is required' },
    { field: 'resources[1].identifier', code: 'ACCOUNT_MISMATCH', message: 'other account' },
    { field: 'delivery.recipients[0]', code: 'NOT_ALLOWED', message: 'not allowed' },
  ]);
  assert.deepEqual(byField.title, ['title is required']);
  assert.deepEqual(byField.resources, ['resources[1].identifier: other account']);
  assert.deepEqual(byField.recipients, ['delivery.recipients[0]: not allowed']);
});

test('SLA and due labels', () => {
  const meta = { severities: [{ name: 'HIGH', slaDays: 7 }, { name: 'INFO', slaDays: null }] } as unknown as TicketMeta;
  assert.equal(slaLabel(meta, 'HIGH'), 'due in 7 days (HIGH SLA)');
  assert.equal(slaLabel(meta, 'INFO'), 'no deadline');
  assert.equal(slaLabel(null, 'HIGH'), '');
  const now = new Date('2026-11-26T12:00:00Z');
  assert.equal(dueText('2026-11-23T12:00:00Z', 'OPEN', now), '3 days overdue');
  assert.equal(dueText('2026-11-28T13:00:00Z', 'OPEN', now), 'due in 2 days');
  assert.equal(dueText('2026-11-26T20:00:00Z', 'OPEN', now), 'due today');
  assert.equal(dueText('2026-11-23T12:00:00Z', 'CLOSED', now), '');
});

test('references are prefixed and unique per call', () => {
  assert.equal(newReference(() => 'abc'), 'ui-abc');
});

test('CSV handles quotes, embedded commas and newlines', () => {
  assert.deepEqual(parseCsv('a,b\n"x, y","line1\nline2"\r\n"he said ""hi""",\n'), [
    ['a', 'b'], ['x, y', 'line1\nline2'], ['he said "hi"', ''],
  ]);
});

test('bulk input accepts JSON and CSV and reports unknown columns', () => {
  assert.equal(parseBulk('[{"awsAccountId":"1"}]').tickets.length, 1);
  assert.equal(parseBulk('{"tickets":[{},{}]}').tickets.length, 2);
  assert.match(parseBulk('{"x":1}').error ?? '', /array/);
  assert.match(parseBulk('[oops').error ?? '', /JSON/);
  const csv = parseBulk('externalReference,awsAccountId,title,severity,description,cves,resources\n' +
    'R1,123456789012,T,HIGH,D,CVE-2026-1;CVE-2026-2,arn:aws:s3:::b;HOSTNAME=web01\n');
  assert.deepEqual(csv.tickets[0], { awsAccountId: '123456789012', title: 'T', severity: 'HIGH', description: 'D',
    externalReference: 'R1', cves: ['CVE-2026-1', 'CVE-2026-2'],
    resources: [{ identifier: 'arn:aws:s3:::b' }, { type: 'HOSTNAME', identifier: 'web01' }] });
  assert.match(parseBulk('awsAccountId,colour\n1,red').error ?? '', /colour/);
  assert.match(parseBulk('  ').error ?? '', /Nothing/);
});

test('bulk runs are size-checked and get one delivery for all tickets', () => {
  assert.match(prepareBulk(JSON.stringify(Array(3).fill({})), 2).error ?? '', /At most 2/);
  assert.equal(prepareBulk('[{}]', 2).tickets.length, 1);
  assert.deepEqual(bulkDelivery('a@x.example, b@x.example', true), { dryRun: true, recipients: ['a@x.example', 'b@x.example'] });
  assert.deepEqual(bulkDelivery('  ', false), { dryRun: false });
});

test('singular day labels in SLA and due text', () => {
  const meta = { severities: [{ name: 'LOW', slaDays: 1 }] } as unknown as TicketMeta;
  assert.equal(slaLabel(meta, 'LOW'), 'due in 1 day (LOW SLA)');
  assert.equal(slaLabel(meta, 'CRITICAL'), '');
  const now = new Date('2026-11-26T12:00:00Z');
  assert.equal(dueText('2026-11-27T18:00:00Z', 'OPEN', now), 'due in 1 day');
  assert.equal(dueText('2026-11-25T12:00:00Z', 'OPEN', now), '1 day overdue');
  assert.equal(dueText(null, 'OPEN', now), '');
  assert.equal(dueText(undefined, 'OPEN', now), '');
});

test('ARN accounts: AWS-managed and malformed ARNs, surrounding whitespace', () => {
  assert.equal(arnAccount('arn:aws:iam::aws:policy/ReadOnlyAccess'), '');
  assert.equal(arnAccount('arn:aws:s3'), null);
  assert.equal(arnAccount('  arn:aws:iam::123456789012:role/x  '), '123456789012');
  assert.equal(arnAccount('ARN:aws:iam::123456789012:role/x'), null);
});

test('foreign ARNs are found behind a TYPE= prefix and ignore S3 and AWS-managed ARNs', () => {
  const text = 'RDS_DB=arn:aws:rds:eu-west-1:210987654321:db:x\narn:aws:s3:::bucket\narn:aws:iam::aws:policy/ReadOnlyAccess\n' +
    'arn:aws:iam::123456789012:role/own\narn:aws:iam::123456789013:role/off-by-one';
  assert.deepEqual(foreignArns(text, '123456789012'), ['arn:aws:rds:eu-west-1:210987654321:db:x', 'arn:aws:iam::123456789013:role/off-by-one']);
});

test('CSV: CRLF line endings, blank lines and short rows', () => {
  assert.deepEqual(parseCsv('a,b\r\n1,2\r\n\r\n   ,  \r\n3,4\r\n'), [['a', 'b'], ['1', '2'], ['3', '4']]);
  assert.deepEqual(parseCsv('a,b\n1,'), [['a', 'b'], ['1', '']]);
  assert.deepEqual(parseCsv(''), []);
});

test('bulk CSV with a byte order mark, CRLF and a short row still maps its columns', () => {
  const parsed = parseBulk('\ufeffawsAccountId,title,severity,description\r\n123456789012,T\r\n');
  assert.equal(parsed.error, undefined);
  assert.deepEqual(parsed.tickets, [{ awsAccountId: '123456789012', title: 'T', severity: '', description: '' }]);
});

test('bulk CSV columns may come in any order and optional columns may be blank', () => {
  const parsed = parseBulk('description,severity,title,awsAccountId,externalReference,cves\nD,LOW,T,123456789012,,\n');
  assert.deepEqual(parsed.tickets, [{ awsAccountId: '123456789012', title: 'T', severity: 'LOW', description: 'D' }]);
});

test('bulk runs allow exactly 100 tickets by default and refuse 101', () => {
  assert.equal(prepareBulk(JSON.stringify(Array(100).fill({}))).tickets.length, 100);
  const over = prepareBulk(JSON.stringify(Array(101).fill({})));
  assert.deepEqual(over.tickets, []);
  assert.match(over.error ?? '', /At most 100 tickets per submission \(found 101\)/);
});

test('a JSON error and a CSV error never return tickets', () => {
  assert.deepEqual(parseBulk('[oops').tickets, []);
  assert.deepEqual(parseBulk('awsAccountId,colour\n1,red').tickets, []);
});

test('the request leaves out blank optional fields and trims the rest', () => {
  const draft = { ...emptyDraft(), awsAccountId: '123456789012', title: ' t ', description: 'd', recommendedAction: '   ',
    sourceSystem: ' SOC ', dueAt: '  ' };
  const { ticket, delivery } = buildRequest(draft, 'ui-2', false);
  assert.equal(ticket.recommendedAction, undefined);
  assert.equal(ticket.sourceSystem, 'SOC');
  assert.equal(ticket.dueAt, undefined);
  assert.equal(ticket.title, ' t ');
  assert.deepEqual(delivery, { dryRun: false });
  assert.deepEqual(buildRequest({ ...draft, deliverTo: 'specific', recipientsText: '' }, 'ui-2', false).delivery, { dryRun: false, recipients: [] });
});

test('field errors collect per key and index-less recipient errors carry no prefix', () => {
  const byField = errorsByField([
    { field: 'cves[2]', code: 'INVALID', message: 'bad cve' },
    { field: 'cves', code: 'TOO_MANY', message: 'too many' },
    { field: 'references[0]', code: 'INVALID', message: 'bad url' },
    { field: 'delivery.recipients', code: 'TOO_MANY', message: 'at most 20' },
    { field: 'ticket', code: 'RATE_LIMITED', message: 'slow down' },
    { field: 'dueAt', code: 'NOT_FUTURE', message: 'must be in the future' },
  ]);
  assert.deepEqual(byField.cves, ['cves[2]: bad cve', 'too many']);
  assert.deepEqual(byField.references, ['references[0]: bad url']);
  assert.deepEqual(byField.recipients, ['at most 20']);
  assert.deepEqual(byField.ticket, ['slow down']);
  assert.deepEqual(byField.dueAt, ['must be in the future']);
  assert.deepEqual(errorsByField([]), {});
});

test('the default idempotency key is ui- plus a fresh UUID', () => {
  const first = newReference();
  assert.match(first, /^ui-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
  assert.notEqual(first, newReference());
});

test('lists split on tabs, CRLF and non-breaking spaces too', () => {
  assert.deepEqual(splitList('a\tb\r\nc\u00a0d,,;e'), ['a', 'b', 'c', 'd', 'e']);
});
