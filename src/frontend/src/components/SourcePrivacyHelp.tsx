import React from 'react';

// Static online help for the personal-data inventory mail sent on behalf of source-code scanners.
// The server-side rules live in IntegrationPrivacyNotificationService; keep this text in step with
// docs/INTEGRATION_RESULTS.md §Personal-data inventory mail.
export default function SourcePrivacyHelp() {
  return <details className="mt-3 border rounded p-2" data-testid="source-privacy-help">
    <summary className="fw-semibold">Help: personal-data notifications from source scans</summary>
    <div className="small mt-2">
      <p>
        <code>secman_source --engine personal-data</code> looks for signs that a repository may process
        personal data, for example SQL or ORM table names such as <code>customers</code> or <code>patients</code>,
        personal-data columns, identifiers, logging and calls to third parties. With
        {' '}<code>--privacy-contact EMAIL</code> the checker asks SecMan to mail the inventory to the privacy
        contact named on its command line. SecMan sends the mail with its own mail settings; the checker holds none.
      </p>
      <ul>
        <li>The mail is sent only when the scan found potential processing. A clean scan sends nothing, and an incomplete scan sends nothing and makes the checker exit with code 2.</li>
        <li>The request needs this scanner's ID, a registered target and the scanner's service user with access to that asset, the same as a result submission.</li>
        <li>Recipients (1–5) need no SecMan account, but each address must be on a domain listed in <code>SECMAN_PRIVACY_NOTIFICATION_ALLOWED_DOMAINS</code> (exact domains, comma-separated, subdomains not included). Without that setting the feature is off and requests are refused.</li>
        <li>At most 10 notifications per scanner per hour.</li>
        <li>The mail carries counts, table names, rules, categories and file:line locations only. File paths and table names appear as written in the repository. SecMan stores nothing and logs recipient domains, not addresses.</li>
      </ul>
      <p className="mb-0">Example: <code>secman --engine personal-data --secman-scanner-id ID --secman-subject-id ID --privacy-contact privacy@example.com ./src</code></p>
    </div>
  </details>;
}
