import { authenticatedGet, authenticatedPost } from '../utils/auth';
import { downloadResponse } from '../utils/download';
import {
  awsIpExportPath,
  awsIpImportError,
  awsIpImportPath,
  awsIpListPath,
  type AwsIpImportResult,
  type AwsIpLocation,
  type AwsPublicIpPage,
} from './awsPublicIp';

/** A failed call; the message is safe to show. */
export class AwsIpRequestError extends Error {
  readonly status: number;

  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

export async function getAwsPublicIps(location: AwsIpLocation): Promise<AwsPublicIpPage> {
  const response = await authenticatedGet(awsIpListPath(location));
  if (!response.ok) {
    throw new AwsIpRequestError(response.status === 403
      ? 'You do not have permission to view internet-facing addresses.'
      : 'Could not load the addresses. Please try again.', response.status);
  }
  return response.json();
}

export async function exportAwsPublicIps(location: AwsIpLocation): Promise<void> {
  const response = await authenticatedGet(awsIpExportPath(location));
  if (!response.ok) throw new AwsIpRequestError('Export failed. Please try again.', response.status);
  await downloadResponse(response, 'internet-facing-addresses.xlsx');
}

export async function importAwsPublicIps(file: File, dryRun: boolean, allowMassRetire = false): Promise<AwsIpImportResult> {
  const form = new FormData();
  form.append('csvFile', file);
  const response = await authenticatedPost(awsIpImportPath(dryRun, allowMassRetire), form);
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new AwsIpRequestError(awsIpImportError(response.status, body?.error), response.status);
  }
  return response.json();
}
