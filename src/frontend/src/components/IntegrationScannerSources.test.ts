import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const configSource = readFileSync(new URL('./IntegrationScannerConfig.tsx', import.meta.url), 'utf8');
const findingsSource = readFileSync(new URL('./IntegrationFindingList.tsx', import.meta.url), 'utf8');

test('web security scanners can be registered and filtered', () => {
  assert.match(configSource, /<option value="WEB_SECURITY">Web security scanner<\/option>/);
  assert.match(findingsSource, /<option value="WEB_SECURITY">Web security scanner<\/option>/);
});

test('source code scanners show the personal-data notification help', () => {
  const helpSource = readFileSync(new URL('./SourcePrivacyHelp.tsx', import.meta.url), 'utf8');
  assert.match(configSource, /source === 'SOURCE_CODE' && <SourcePrivacyHelp \/>/);
  assert.match(helpSource, /SECMAN_PRIVACY_NOTIFICATION_ALLOWED_DOMAINS/);
  assert.match(helpSource, /--privacy-contact/);
});

test('the retired GitHub AI source is only offered for existing data', () => {
  assert.match(configSource, /scanner\?\.source === 'GITHUB_AI' && <option value="GITHUB_AI">GitHub AI \(retired\)<\/option>/);
  assert.equal(configSource.match(/<option value="GITHUB_AI">/g)?.length, 1);
  assert.match(findingsSource, /<option value="GITHUB_AI">GitHub AI \(retired\)<\/option><\/select>/);
});
