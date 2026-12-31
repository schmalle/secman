import { PqcRequestError } from '../services/pqcService';

/** A load failure as shown to the user; forbidden hides the controls. */
export interface PqcLoadError {
  forbidden: boolean;
  message: string;
}

/** Map a failure to generic UI text; 403 gets its own message and nothing is logged. */
export function describeError(reason: unknown): PqcLoadError {
  if (reason instanceof PqcRequestError && reason.status === 403) {
    return { forbidden: true, message: 'You do not have permission to view PQC readiness.' };
  }
  return { forbidden: false, message: 'Could not load PQC readiness. Please try again.' };
}
