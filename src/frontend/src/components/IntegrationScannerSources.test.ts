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

test('Dependabot collectors can be registered with a GitHub instance and have no target form', () => {
  assert.match(configSource, /<option value="DEPENDABOT_COLLECTOR">Dependabot collector<\/option>/);
  assert.match(configSource, /githubInstance: source === 'DEPENDABOT_COLLECTOR'/);
  assert.match(configSource, /scanner && source !== 'DEPENDABOT_COLLECTOR'/);
});
