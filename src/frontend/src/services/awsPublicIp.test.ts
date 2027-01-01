import assert from 'node:assert/strict';
import { test } from 'node:test';

import {
  awsIpExportPath,
  awsIpFileProblem,
  awsIpImportError,
  awsIpImportPath,
  awsIpListPath,
  buildAwsIpSearch,
  hasAwsIpFilters,
  parseAwsIpLocation,
  AWS_IP_MAX_FILE_BYTES,
} from './awsPublicIp.ts';

test('only a non-empty .csv file within the size limit is sent', () => {
  assert.equal(awsIpFileProblem({ name: 'ips.CSV', size: 10 }), null);
  assert.equal(awsIpFileProblem({ name: 'ips.xlsx', size: 10 }), 'Choose a .csv file.');
  assert.equal(awsIpFileProblem({ name: 'ips.csv', size: 0 }), 'The file is empty.');
  assert.match(awsIpFileProblem({ name: 'ips.csv', size: AWS_IP_MAX_FILE_BYTES + 1 })!, /too large/);
});

test('import errors have their own text and hide server detail except for a bad file', () => {
  assert.equal(awsIpImportError(400, 'Missing column'), 'Missing column');
  assert.match(awsIpImportError(403, 'x'), /ADMIN/);
  assert.match(awsIpImportError(409), /Preview again/);
  assert.match(awsIpImportError(413), /5 MB/);
  assert.equal(awsIpImportError(500, 'stack'), 'Could not import the file. Please try again.');
});

test('a preview is a dry run unless asked otherwise', () => {
  assert.equal(awsIpImportPath(true, false), '/api/aws-public-ips/import?dryRun=true&allowMassRetire=false');
  assert.equal(awsIpImportPath(false, true), '/api/aws-public-ips/import?dryRun=false&allowMassRetire=true');
});

test('filters round-trip through the query string and defaults are left out', () => {
  const location = parseAwsIpLocation('?page=2&state=RETIRED&accountId=012345678901&scannable=false&search=a%26b');
  assert.deepEqual(location, { page: 2, state: 'RETIRED', accountId: '012345678901', scannable: 'false', search: 'a&b' });
  assert.deepEqual(parseAwsIpLocation(buildAwsIpSearch(location)), location);
  assert.equal(buildAwsIpSearch(parseAwsIpLocation('')), '');
});

test('malformed filters fall back to the defaults', () => {
  const location = parseAwsIpLocation('?page=-1&state=x&accountId=123&scannable=yes');
  assert.deepEqual(location, { page: 0, state: 'ACTIVE', accountId: '', scannable: '', search: '' });
  assert.equal(hasAwsIpFilters(location), false);
});

test('list sends paging, export sends the filters only', () => {
  const location = parseAwsIpLocation('?page=1&state=ALL');
  assert.equal(awsIpListPath(location), '/api/aws-public-ips?state=ALL&page=1&size=50');
  assert.equal(awsIpExportPath(location), '/api/aws-public-ips/export?state=ALL');
  assert.equal(awsIpExportPath(parseAwsIpLocation('')), '/api/aws-public-ips/export');
});
