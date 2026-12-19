/** Pure helpers of the GitHub owner views: recipient chips, contact review, identity links, discovery. */

/** An effective recipient with the source and confidence that put it there. */
export interface RecipientDetail {
  email: string;
  source: string;
  confidence: string;
}

/** The best candidate nobody has decided on yet. */
export interface GithubSuggestion {
  contactId: number;
  email: string;
  login: string;
  source: string;
  confidence: string;
  evidence?: string | null;
}

/** A candidate owner (GET /api/github/repositories/{id}/contacts). */
export interface GithubRepoContact {
  contactId: number;
  repositoryId: number;
  email: string;
  login: string;
  source: string;
  confidence: string;
  evidenceKey: string;
  evidence?: string | null;
  status: 'SUGGESTED' | 'CONFIRMED' | 'REJECTED';
  decidedBy?: string | null;
  decidedAt?: string | null;
  firstSeenAt: string;
  lastSeenAt: string;
  /** Seen in the latest discovery (or confirmed); only current contacts can become recipients. */
  current: boolean;
}

/** A GitHub login linked to a verified address (GET /api/github/identity-links). */
export interface GithubIdentityLink {
  linkId: number;
  instance: string;
  login: string;
  githubUserId?: number | null;
  email: string;
  userId?: number | null;
  source: 'OAUTH' | 'MANUAL' | 'SCIM' | 'SIGNED_COMMIT';
  createdBy?: string | null;
  updatedAt: string;
}

/** Page envelope of the identity link list. */
export interface PagedIdentityLinks {
  content: GithubIdentityLink[];
  totalElements: number;
  totalPages: number;
  size: number;
  number: number;
}

/** Totals of an owner discovery call (POST /api/github/owner-discovery/jobs). */
export interface OwnerDiscoveryResult {
  status: string;
  dryRun: boolean;
  reposEvaluated: number;
  reposResolved: number;
  reposFailed: number;
  reposUnowned: number;
  contactsWritten: number;
  rateLimited: boolean;
  staleSuggestionsDeleted: number;
  errors: string[];
}

/** Result of an identity link import. */
export interface IdentityImportResult {
  created: number;
  updated: number;
  skipped: number;
  errors: string[];
}

const SOURCE_LABELS: Record<string, string> = {
  MANUAL: 'Manual',
  CUSTOM_PROPERTY: 'Property',
  APP_REGISTER: 'App register',
  CODEOWNERS: 'CODEOWNERS',
  REPO_ADMIN: 'Repo admin',
  COMMIT_ACTIVITY: 'Committer',
  ORG_MAPPING: 'Org mapping',
};

/** Readable name of a contact source; unknown values are shown as they are. */
export function sourceLabel(source: string): string {
  return SOURCE_LABELS[source] ?? source;
}

/** Bootstrap classes for a confidence level; there is no LOW level. */
export function confidenceClass(confidence: string): string {
  switch (confidence) {
    case 'AUTHORITATIVE': return 'bg-success';
    case 'HIGH': return 'bg-primary';
    case 'MEDIUM': return 'bg-info text-dark';
    default: return 'bg-light text-dark border';
  }
}

/** One recipient chip: the address, its source label, colour and a tooltip with the source and confidence. */
export function recipientChip(detail: RecipientDetail): { email: string; label: string; className: string; title: string } {
  return {
    email: detail.email,
    label: sourceLabel(detail.source),
    className: confidenceClass(detail.confidence),
    title: `${sourceLabel(detail.source)}, ${detail.confidence.toLowerCase()}`,
  };
}

/** What the owner column shows for a repository: its recipients, a suggestion to review, or "unowned". */
export type OwnerSummary =
  | { kind: 'recipients'; chips: ReturnType<typeof recipientChip>[] }
  | { kind: 'suggestion'; suggestion: GithubSuggestion }
  | { kind: 'unowned' };

/** Chooses what to show for [repo]: chips for the recipients, else the best suggestion, else "unowned". */
export function ownerSummary(repo: { recipients?: RecipientDetail[] | null; bestSuggestion?: GithubSuggestion | null }): OwnerSummary {
  const recipients = repo.recipients ?? [];
  if (recipients.length > 0) return { kind: 'recipients', chips: recipients.map(recipientChip) };
  if (repo.bestSuggestion) return { kind: 'suggestion', suggestion: repo.bestSuggestion };
  return { kind: 'unowned' };
}

/** Badge for a contact's review state. */
export function contactStatusBadge(status: string): { label: string; className: string } {
  switch (status) {
    case 'CONFIRMED': return { label: 'Confirmed', className: 'bg-success' };
    case 'REJECTED': return { label: 'Rejected', className: 'bg-secondary' };
    default: return { label: 'Suggested', className: 'bg-light text-dark border' };
  }
}

/** The decisions still open on a contact: a confirmed one can be rejected and the other way round. */
export function availableDecisions(contact: Pick<GithubRepoContact, 'status'>): ('confirm' | 'reject')[] {
  switch (contact.status) {
    case 'CONFIRMED': return ['reject'];
    case 'REJECTED': return ['confirm'];
    default: return ['confirm', 'reject'];
  }
}

/** "address @login" for display; either part may be empty. */
export function contactIdentity(contact: Pick<GithubRepoContact, 'email' | 'login'>): string {
  return [contact.email, contact.login ? `@${contact.login}` : ''].filter(Boolean).join(' ');
}

/** Roles that may review contacts (mirrors the controller: ADMIN, VULN, SECCHAMPION). */
export function canReviewContacts(roles: string[]): boolean {
  return roles.some((r) => r === 'ADMIN' || r === 'VULN' || r === 'SECCHAMPION');
}

/** Roles that may start an owner discovery (ADMIN, VULN). */
export function canRunDiscovery(roles: string[]): boolean {
  return roles.some((r) => r === 'ADMIN' || r === 'VULN');
}

/** Identity links are administered by ADMIN only. */
export function canManageIdentities(roles: string[]): boolean {
  return roles.includes('ADMIN');
}

const HOST = /^[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:[0-9]{1,5})?$/;
const LOGIN = /^[A-Za-z0-9][A-Za-z0-9_-]*$/;
const EMAIL = /^[^\s@,;:<>"\\]+@[^\s@,;:<>"\\]+\.[^\s@,;:<>"\\]+$/;

/** Client-side check of the add form; the server validates again. Returns an error text or null. */
export function validateIdentityForm(form: { instance: string; login: string; email: string }): string | null {
  if (!HOST.test(form.instance.trim().toLowerCase())) return 'Instance must be a GitHub web host such as github.com.';
  if (!LOGIN.test(form.login.trim())) return 'Login is not a valid GitHub login.';
  if (!EMAIL.test(form.email.trim())) return 'Enter a single valid e-mail address.';
  return null;
}

/** One line for the notice after a discovery call. */
export function discoverySummary(result: OwnerDiscoveryResult): string {
  const head = result.dryRun ? 'Dry run (nothing written)' : `Owner discovery ${result.status.toLowerCase()}`;
  const parts = [
    `${result.reposEvaluated} evaluated`,
    `${result.reposResolved} resolved`,
    `${result.reposUnowned} unowned`,
  ];
  if (result.reposFailed > 0) parts.push(`${result.reposFailed} failed`);
  const tail = result.rateLimited ? ' Stopped early at the GitHub API budget; run again later.' : '';
  return `${head}: ${parts.join(', ')}.${tail}`;
}

/** Query string of the identity link list; blank search is left out. */
export function identityLinksQuery(page: number, size: number, search: string): string {
  const params = new URLSearchParams({ page: String(page), size: String(size) });
  if (search.trim()) params.set('search', search.trim());
  return params.toString();
}

/** Text after a CSV upload or import. */
export function importSummaryText(result: IdentityImportResult): string {
  const base = `${result.created} created, ${result.updated} updated, ${result.skipped} rejected`;
  return result.errors.length > 0 ? `${base}. First problem: ${result.errors[0]}` : base;
}
