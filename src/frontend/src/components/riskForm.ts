/*
 * Pure state mapping of the risk form: what a risk concerns (asset, application or the ISMS)
 * and who owns it (a SecMan user or an email address). Kept free of JSX for the node:test tier.
 */

export type RiskSubject = 'ASSET' | 'APPLICATION' | 'ISMS';

/** Value of the owner list entry that reveals the email field. */
export const EMAIL_OWNER = 'email';

/** The parts of a stored risk the form and table read. */
export interface StoredRisk {
  name?: string;
  description?: string;
  likelihood?: number;
  impact?: number;
  status?: string;
  severity?: string;
  deadline?: string;
  subjectType?: RiskSubject;
  subjectName?: string;
  asset?: { id: number; name: string } | null;
  applicationId?: number | null;
  owner?: { id: number; username: string } | null;
  ownerEmail?: string | null;
}

export interface RiskFormData {
  name: string;
  description: string;
  likelihood: number;
  impact: number;
  status: string;
  severity: string;
  deadline: string;
  subject: RiskSubject;
  assetId: number;
  applicationId: number;
  /** '' for nobody, a user id, or EMAIL_OWNER. */
  owner: string;
  ownerEmail: string;
}

export const blankRiskForm: RiskFormData = {
  name: '', description: '', likelihood: 1, impact: 1, status: 'OPEN', severity: '', deadline: '',
  subject: 'ASSET', assetId: 0, applicationId: 0, owner: '', ownerEmail: '',
};

export function riskFormFrom(risk: StoredRisk): RiskFormData {
  return {
    name: risk.name ?? '',
    description: risk.description ?? '',
    likelihood: risk.likelihood ?? 1,
    impact: risk.impact ?? 1,
    status: risk.status || 'OPEN',
    severity: risk.severity ?? '',
    deadline: risk.deadline ?? '',
    subject: risk.subjectType ?? 'ASSET',
    assetId: risk.asset?.id ?? 0,
    applicationId: risk.applicationId ?? 0,
    owner: risk.owner ? String(risk.owner.id) : risk.ownerEmail ? EMAIL_OWNER : '',
    ownerEmail: risk.ownerEmail ?? '',
  };
}

/** The request body. `ownerEmail: ''` tells the server to remove the owner. */
export function riskPayload(form: RiskFormData) {
  const userId = form.owner && form.owner !== EMAIL_OWNER ? Number(form.owner) : undefined;
  return {
    name: form.name,
    description: form.description,
    likelihood: Number(form.likelihood),
    impact: Number(form.impact),
    status: form.status,
    severity: form.severity,
    deadline: form.deadline || undefined,
    subject: form.subject,
    assetId: form.subject === 'ASSET' ? form.assetId || undefined : undefined,
    applicationId: form.subject === 'APPLICATION' ? form.applicationId || undefined : undefined,
    ownerId: userId,
    ownerEmail: userId ? undefined : form.owner === EMAIL_OWNER ? form.ownerEmail.trim() : '',
  };
}

export const ownerLabel = (risk: StoredRisk): string => risk.owner?.username ?? risk.ownerEmail ?? '-';
