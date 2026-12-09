/*
 * Starting set of information security roles (ISO/IEC 27001:2022 clause 5.3 and Annex A 5.2).
 * Assignee and deputy stay empty: naming people is the organisation's decision.
 */
import type { ResponsibilityRequest } from '../../services/ismsService';

const role = (roleName: string, responsibilities: string): ResponsibilityRequest =>
  ({ roleName, responsibilities, assignee: '', deputy: '' });

export const EXAMPLE_ROLES: readonly ResponsibilityRequest[] = [
  role('Top management',
    'Approves the information security policy and objectives, provides resources, accepts the highest risks and chairs the management review.'),
  role('Chief Information Security Officer (CISO)',
    'Owns the information security strategy, reports security posture and major risks to top management, and decides on exceptions to security policies.'),
  role('ISMS manager',
    'Runs the ISMS day to day: maintains scope, documents and the Statement of Applicability, plans audits and reviews, and tracks corrective actions.'),
  role('Risk owner',
    'Assesses the risks in their area, chooses and funds the treatment, and formally accepts the residual risk.'),
  role('Asset owner',
    'Keeps their assets in the inventory, classifies the information on them, approves access and makes sure they are protected and disposed of properly.'),
  role('IT operations lead',
    'Implements technical controls: patching, hardening, backup and restore tests, logging, monitoring and access provisioning.'),
  role('Incident manager',
    'Coordinates the response to security incidents, decides on escalation and notification, and records lessons learned.'),
  role('Internal auditor',
    'Audits the ISMS against ISO 27001 and internal rules, independently of the audited area, and reports findings.'),
  role('Data protection officer',
    'Advises on personal data processing, monitors compliance with data protection law and is the contact for supervisory authorities.'),
  role('All employees',
    'Follow the security policies, complete the awareness training and report suspected incidents and weaknesses without delay.'),
];

const key = (name: string) => name.trim().toLowerCase();

/** The example roles whose name is not taken yet, so adding them twice creates nothing. */
export function missingExampleRoles(existing: ReadonlyArray<{ roleName: string }>): ResponsibilityRequest[] {
  const taken = new Set(existing.map((r) => key(r.roleName)));
  return EXAMPLE_ROLES.filter((r) => !taken.has(key(r.roleName)));
}
