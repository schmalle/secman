import React, { useState, useEffect } from 'react';
import axios from 'axios';
import { formatServerDateTime } from '../utils/dateUtils';
import { endpointSummary, secretIndicator, webhookUrl, type GithubWebhookStatusReport } from '../utils/githubWebhooks';
import {
    SECRET_MASK,
    buildCreatePayload,
    buildUpdatePayload,
    connectionLabel,
    deriveInstanceHost,
    emptyConnectionForm,
    formFromConnection,
    installationStatus,
    parseOrganizations,
    permissionLabel,
    type ConnectionForm,
    type ConnectionTestResult,
    type GithubConnection,
} from '../utils/githubConnections';

/**
 * Admin → GitHub App: manage GitHub App **connections**. Each connection is one App on one GitHub
 * instance (github.com, a GHE.com tenant or a GitHub Enterprise Server host); any number can be enabled
 * at once and the import reads every installation of every enabled connection. The private key and the
 * webhook secret are encrypted at rest and always masked in responses; the connection list, test and
 * edit forms keep that mask semantic (a masked value is never sent back).
 *
 * ADMIN only. The controller is the security boundary; this check is UX.
 */
const GithubConfigManagement = () => {
    const [configs, setConfigs] = useState<GithubConnection[]>([]);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState<string | null>(null);
    const [success, setSuccess] = useState<string | null>(null);
    const [isAdmin, setIsAdmin] = useState(false);
    const [testingId, setTestingId] = useState<number | null>(null);
    const [webhooks, setWebhooks] = useState<GithubWebhookStatusReport | null>(null);
    const [testResults, setTestResults] = useState<Record<number, ConnectionTestResult>>({});

    // Form state
    const [showCreateForm, setShowCreateForm] = useState(false);
    const [editingConfig, setEditingConfig] = useState<GithubConnection | null>(null);
    const [formData, setFormData] = useState<ConnectionForm>(emptyConnectionForm);

    useEffect(() => {
        let timeoutId: ReturnType<typeof setTimeout> | null = null;
        let eventHandled = false;

        const resolve = () => {
            const user = (window as any).currentUser;
            const hasAdmin = user?.roles?.includes('ADMIN') || false;
            setIsAdmin(hasAdmin);
            if (hasAdmin) {
                void loadConfigs();
            } else {
                setLoading(false);
            }
        };

        // window.currentUser is populated asynchronously by auth-init.ts.
        // If the island hydrates first, wait for the userLoaded event (with timeout).
        if ((window as any).currentUser !== undefined) {
            resolve();
        } else {
            const onLoaded = () => {
                eventHandled = true;
                if (timeoutId) clearTimeout(timeoutId);
                resolve();
            };
            window.addEventListener('userLoaded', onLoaded, { once: true });
            timeoutId = setTimeout(() => {
                if (!eventHandled) {
                    window.removeEventListener('userLoaded', onLoaded);
                    setIsAdmin(false);
                    setLoading(false);
                }
            }, 5000);
        }

        return () => {
            if (timeoutId) clearTimeout(timeoutId);
        };
    }, []);

    const loadConfigs = async () => {
        try {
            setLoading(true);
            setError(null);
            const response = await axios.get('/api/github-config');
            setConfigs(response.data);
            // The webhook card is informational: a failure here must not hide the connections.
            axios.get('/api/github/webhooks/status').then((r) => setWebhooks(r.data)).catch(() => setWebhooks(null));
        } catch (err: any) {
            setError(err.response?.data?.error || 'Failed to load GitHub App connections');
        } finally {
            setLoading(false);
        }
    };

    /** Client-side check of what the backend validates again; returns an error text or null. */
    const validateForm = (): string | null => {
        const orgs = parseOrganizations(formData.allowedOrganizations);
        if (orgs.invalid.length > 0) return `Invalid organization login: ${orgs.invalid.join(', ')}`;
        if (deriveInstanceHost(formData.apiBaseUrl) === null) return 'API Base URL must be an https URL';
        return null;
    };

    const handleCreate = async (e: React.FormEvent) => {
        e.preventDefault();
        const problem = validateForm();
        if (problem) {
            setError(problem);
            return;
        }
        try {
            setError(null);
            setSuccess(null);
            await axios.post('/api/github-config', buildCreatePayload(formData));
            setSuccess('GitHub App connection created successfully');
            setShowCreateForm(false);
            setFormData(emptyConnectionForm);
            await loadConfigs();
        } catch (err: any) {
            setError(err.response?.data?.error || 'Failed to create GitHub App connection');
        }
    };

    const handleUpdate = async (e: React.FormEvent) => {
        e.preventDefault();
        if (!editingConfig) return;
        const problem = validateForm();
        if (problem) {
            setError(problem);
            return;
        }
        try {
            setError(null);
            setSuccess(null);
            await axios.put(`/api/github-config/${editingConfig.id}`, buildUpdatePayload(formData));
            setSuccess('GitHub App connection updated successfully');
            setEditingConfig(null);
            setFormData(emptyConnectionForm);
            await loadConfigs();
        } catch (err: any) {
            setError(err.response?.data?.error || 'Failed to update GitHub App connection');
        }
    };

    const handleDelete = async (config: GithubConnection) => {
        if (!confirm(`Delete the connection "${connectionLabel(config)}"? Its imported repositories stay but lose the link.`)) {
            return;
        }
        try {
            setError(null);
            setSuccess(null);
            await axios.delete(`/api/github-config/${config.id}`);
            setSuccess('GitHub App connection deleted successfully');
            await loadConfigs();
        } catch (err: any) {
            setError(err.response?.data?.error || 'Failed to delete GitHub App connection');
        }
    };

    const handleToggle = async (config: GithubConnection) => {
        try {
            setError(null);
            setSuccess(null);
            await axios.post(`/api/github-config/${config.id}/${config.isActive ? 'disable' : 'enable'}`, {});
            setSuccess(`Connection "${connectionLabel(config)}" ${config.isActive ? 'disabled' : 'enabled'}`);
            await loadConfigs();
        } catch (err: any) {
            setError(err.response?.data?.error || 'Failed to change the connection');
        }
    };

    const handleTest = async (id: number) => {
        try {
            setError(null);
            setSuccess(null);
            setTestingId(id);
            const response = await axios.post<ConnectionTestResult>(`/api/github-config/${id}/test`, {});
            setTestResults((prev) => ({ ...prev, [id]: response.data }));
            if (!response.data.success) {
                setError(`Connection test failed: ${response.data.message}`);
            }
        } catch (err: any) {
            setError(err.response?.data?.error || 'Failed to test GitHub App connection');
        } finally {
            setTestingId(null);
        }
    };

    const startEdit = (config: GithubConnection) => {
        setEditingConfig(config);
        setFormData(formFromConnection(config));
        setShowCreateForm(false);
    };

    const cancelEdit = () => {
        setEditingConfig(null);
        setFormData(emptyConnectionForm);
    };

    const startCreate = () => {
        setShowCreateForm(true);
        setEditingConfig(null);
        setFormData(emptyConnectionForm);
    };

    const set = (patch: Partial<ConnectionForm>) => setFormData({ ...formData, ...patch });

    if (loading) {
        return (
            <div className="container-fluid mt-4">
                <div className="d-flex justify-content-center">
                    <div className="spinner-border" role="status">
                        <span className="visually-hidden">Checking permissions…</span>
                    </div>
                </div>
            </div>
        );
    }

    if (!isAdmin) {
        return (
            <div className="container-fluid mt-4">
                <div className="alert alert-danger">
                    <i className="bi bi-shield-exclamation me-2"></i>
                    Access Denied: You do not have permission to view this page.
                </div>
            </div>
        );
    }

    const instancePreview = deriveInstanceHost(formData.apiBaseUrl);

    return (
        <div className="container-fluid mt-4">
            <div className="d-flex justify-content-between align-items-center mb-4">
                <h2>
                    <i className="bi bi-github me-2"></i>
                    GitHub App Connections
                </h2>
                {!showCreateForm && !editingConfig && (
                    <button className="btn btn-primary" onClick={startCreate}>
                        <i className="bi bi-plus-circle me-2"></i>
                        Add Connection
                    </button>
                )}
            </div>

            {error && (
                <div className="alert alert-danger alert-dismissible fade show" role="alert">
                    <i className="bi bi-exclamation-triangle me-2"></i>
                    {error}
                    <button type="button" className="btn-close" onClick={() => setError(null)}></button>
                </div>
            )}

            {success && (
                <div className="alert alert-success alert-dismissible fade show" role="alert">
                    <i className="bi bi-check-circle me-2"></i>
                    {success}
                    <button type="button" className="btn-close" onClick={() => setSuccess(null)}></button>
                </div>
            )}

            {(showCreateForm || editingConfig) && (
                <div className="card mb-4">
                    <div className="card-header">
                        <h5 className="mb-0">
                            {editingConfig ? 'Edit Connection' : 'Create New Connection'}
                        </h5>
                    </div>
                    <div className="card-body">
                        <form onSubmit={editingConfig ? handleUpdate : handleCreate}>
                            <div className="mb-3">
                                <label htmlFor="displayName" className="form-label">Display name</label>
                                <input
                                    type="text"
                                    className="form-control"
                                    id="displayName"
                                    value={formData.displayName}
                                    onChange={(e) => set({ displayName: e.target.value })}
                                    placeholder="e.g. Corp GitHub Enterprise Server"
                                    maxLength={255}
                                />
                                <small className="form-text text-muted">Label shown in lists and mails.</small>
                            </div>

                            <div className="mb-3">
                                <label htmlFor="appId" className="form-label">
                                    App ID <span className="text-danger">*</span>
                                </label>
                                <input
                                    type="text"
                                    className="form-control"
                                    id="appId"
                                    value={formData.appId}
                                    onChange={(e) => set({ appId: e.target.value })}
                                    placeholder="e.g. 123456"
                                    required
                                />
                                <small className="form-text text-muted">
                                    The numeric App ID from your GitHub App's settings page. One App can be added once per instance.
                                </small>
                            </div>

                            <div className="mb-3">
                                <label htmlFor="privateKeyPem" className="form-label">
                                    Private Key (PEM) <span className="text-danger">*</span>
                                </label>
                                <textarea
                                    className="form-control font-monospace"
                                    id="privateKeyPem"
                                    rows={6}
                                    value={formData.privateKeyPem}
                                    onChange={(e) => set({ privateKeyPem: e.target.value })}
                                    placeholder={editingConfig
                                        ? 'Leave unchanged or paste a new key'
                                        : '-----BEGIN RSA PRIVATE KEY-----\n...\n-----END RSA PRIVATE KEY-----'}
                                    required={!editingConfig}
                                />
                                <small className="form-text text-muted">
                                    {editingConfig
                                        ? 'Current key is hidden. Paste a new PEM key to replace it.'
                                        : "Generate under your GitHub App's settings → scroll to Private keys " +
                                          '(below Client secrets, above Danger Zone) → Generate a private key ' +
                                          '— this downloads the .pem file to paste here. Not the Client ID / ' +
                                          'Client secret shown further up that page; those support a separate ' +
                                          "interactive sign-in flow this integration doesn't use."}
                                </small>
                            </div>

                            <div className="mb-3">
                                <label htmlFor="apiBaseUrl" className="form-label">API Base URL</label>
                                <input
                                    type="text"
                                    className="form-control"
                                    id="apiBaseUrl"
                                    value={formData.apiBaseUrl}
                                    onChange={(e) => set({ apiBaseUrl: e.target.value })}
                                    placeholder="Optional — e.g. https://ghe.corp.example.com/api/v3"
                                />
                                <small className="form-text text-muted">
                                    Leave empty for public github.com. GHE.com tenants: <code>https://api.&lt;tenant&gt;.ghe.com</code>;
                                    GitHub Enterprise Server: <code>https://&lt;host&gt;/api/v3</code>. The host must be allowed by the operator.
                                    {' '}Instance: <strong>{instancePreview ?? 'invalid URL'}</strong>
                                </small>
                            </div>

                            <div className="mb-3">
                                <label htmlFor="allowedOrganizations" className="form-label">Allowed organizations</label>
                                <input
                                    type="text"
                                    className="form-control"
                                    id="allowedOrganizations"
                                    value={formData.allowedOrganizations}
                                    onChange={(e) => set({ allowedOrganizations: e.target.value })}
                                    placeholder="Optional — comma-separated, e.g. acme, platform-tools"
                                />
                                <small className="form-text text-muted">
                                    Optional. Import only installations on these accounts; empty imports every installation of the App.
                                </small>
                            </div>

                            <div className="row">
                                <div className="col-md-6 mb-3">
                                    <label htmlFor="installationId" className="form-label">Installation ID</label>
                                    <input
                                        type="text"
                                        className="form-control"
                                        id="installationId"
                                        value={formData.installationId}
                                        onChange={(e) => set({ installationId: e.target.value })}
                                        placeholder="Optional — pins one installation"
                                    />
                                </div>
                                <div className="col-md-6 mb-3">
                                    <label htmlFor="organization" className="form-label">Organization</label>
                                    <input
                                        type="text"
                                        className="form-control"
                                        id="organization"
                                        value={formData.organization}
                                        onChange={(e) => set({ organization: e.target.value })}
                                        placeholder="Optional — pins the installation of one account"
                                    />
                                </div>
                            </div>

                            <div className="mb-3">
                                <label htmlFor="webhookSecret" className="form-label">Webhook secret</label>
                                <input
                                    type="password"
                                    className="form-control"
                                    id="webhookSecret"
                                    autoComplete="new-password"
                                    value={formData.webhookSecret}
                                    onChange={(e) => set({ webhookSecret: e.target.value })}
                                    placeholder={editingConfig && formData.webhookSecret === SECRET_MASK ? 'Stored — type a new value to replace it' : 'Optional'}
                                />
                                <small className="form-text text-muted">
                                    Stored encrypted and never shown again. GitHub signs every webhook delivery with it; the same value goes into the GitHub App's webhook secret. Without one, deliveries are refused.
                                </small>
                            </div>

                            <div className="form-check mb-3">
                                <input
                                    type="checkbox"
                                    className="form-check-input"
                                    id="ownerDiscoveryEnabled"
                                    checked={formData.ownerDiscoveryEnabled}
                                    onChange={(e) => set({ ownerDiscoveryEnabled: e.target.checked })}
                                />
                                <label htmlFor="ownerDiscoveryEnabled" className="form-check-label">
                                    Owner discovery enabled for this connection
                                </label>
                            </div>

                            <div className="d-flex gap-2">
                                <button type="submit" className="btn btn-primary">
                                    <i className="bi bi-save me-2"></i>
                                    {editingConfig ? 'Update' : 'Create'}
                                </button>
                                <button
                                    type="button"
                                    className="btn btn-secondary"
                                    onClick={() => {
                                        setShowCreateForm(false);
                                        cancelEdit();
                                    }}
                                >
                                    Cancel
                                </button>
                            </div>
                        </form>
                    </div>
                </div>
            )}

            {configs.length === 0 ? (
                <div className="alert alert-info">
                    <i className="bi bi-info-circle me-2"></i>
                    No GitHub App connections found. Create one to get started.
                </div>
            ) : (
                <div className="card">
                    <div className="card-header">
                        <h5 className="mb-0">Connections</h5>
                    </div>
                    <div className="card-body">
                        <div className="table-responsive">
                            <table className="table table-hover align-middle">
                                <thead>
                                    <tr>
                                        <th>Enabled</th>
                                        <th>Name</th>
                                        <th>Instance</th>
                                        <th>App ID</th>
                                        <th>Scope</th>
                                        <th>Updated</th>
                                        <th>Actions</th>
                                    </tr>
                                </thead>
                                <tbody>
                                    {configs.map(config => (
                                        <React.Fragment key={config.id}>
                                            <tr>
                                                <td>
                                                    <div className="form-check form-switch">
                                                        <input
                                                            className="form-check-input"
                                                            type="checkbox"
                                                            role="switch"
                                                            aria-label={`${config.isActive ? 'Disable' : 'Enable'} ${connectionLabel(config)}`}
                                                            checked={config.isActive}
                                                            onChange={() => handleToggle(config)}
                                                        />
                                                    </div>
                                                </td>
                                                <td className="fw-semibold">{connectionLabel(config)}</td>
                                                <td><code>{config.instanceHost}</code></td>
                                                <td><code>{config.appId}</code></td>
                                                <td className="small">
                                                    {config.installationId
                                                        ? <>installation <code>{config.installationId}</code></>
                                                        : config.organization
                                                            ? <>organization <code>{config.organization}</code></>
                                                            : <span className="text-muted">all installations</span>}
                                                    {config.allowedOrganizations && (
                                                        <div className="text-muted">only: {config.allowedOrganizations}</div>
                                                    )}
                                                </td>
                                                <td><small>{formatServerDateTime(config.updatedAt)}</small></td>
                                                <td>
                                                    <div className="btn-group btn-group-sm" role="group">
                                                        <button
                                                            className="btn btn-outline-info"
                                                            onClick={() => handleTest(config.id)}
                                                            disabled={testingId === config.id}
                                                            title="Test connection: installations and permissions"
                                                        >
                                                            {testingId === config.id ? (
                                                                <span className="spinner-border spinner-border-sm"></span>
                                                            ) : (
                                                                <i className="bi bi-plug"></i>
                                                            )}
                                                        </button>
                                                        <button
                                                            className="btn btn-outline-primary"
                                                            onClick={() => startEdit(config)}
                                                            title="Edit connection"
                                                        >
                                                            <i className="bi bi-pencil"></i>
                                                        </button>
                                                        <button
                                                            className="btn btn-outline-danger"
                                                            onClick={() => handleDelete(config)}
                                                            title="Delete connection"
                                                        >
                                                            <i className="bi bi-trash"></i>
                                                        </button>
                                                    </div>
                                                </td>
                                            </tr>
                                            {webhooks?.connections.find((w) => w.connectionId === config.id) && (() => {
                                                const hook = webhooks.connections.find((w) => w.connectionId === config.id)!;
                                                const indicator = secretIndicator(hook);
                                                return (
                                                    <tr>
                                                        <td></td>
                                                        <td colSpan={6} className="small text-muted">
                                                            Webhook URL: <code>{webhookUrl(window.location.origin, hook.endpointPath)}</code>{' '}
                                                            <span className={`badge ${indicator.className}`} title={indicator.hint}>{indicator.label}</span>
                                                            <div>{endpointSummary(webhooks)}</div>
                                                        </td>
                                                    </tr>
                                                );
                                            })()}
                                            {testResults[config.id] && (
                                                <tr>
                                                    <td></td>
                                                    <td colSpan={6} className="bg-light">
                                                        <div className={testResults[config.id].success ? 'text-success' : 'text-danger'}>
                                                            {testResults[config.id].message}
                                                        </div>
                                                        {(testResults[config.id].installations ?? []).length > 0 && (
                                                            <table className="table table-sm table-borderless mb-0 mt-2">
                                                                <thead>
                                                                    <tr className="text-muted small">
                                                                        <th>Account</th>
                                                                        <th>Type</th>
                                                                        <th>Status</th>
                                                                        <th>Granted</th>
                                                                        <th>Missing (required)</th>
                                                                        <th>Missing (optional)</th>
                                                                    </tr>
                                                                </thead>
                                                                <tbody>
                                                                    {(testResults[config.id].installations ?? []).map((i) => {
                                                                        const status = installationStatus(i);
                                                                        return (
                                                                            <tr key={i.installationId}>
                                                                                <td><code>{i.accountLogin}</code></td>
                                                                                <td>{i.accountType}</td>
                                                                                <td><span className={`badge ${status.className}`}>{status.label}</span></td>
                                                                                <td className="small">{i.permissionsGranted.map(permissionLabel).join(', ') || '—'}</td>
                                                                                <td className="small text-danger">{i.permissionsMissing.map(permissionLabel).join(', ') || '—'}</td>
                                                                                <td className="small text-muted">{i.optionalMissing.map(permissionLabel).join(', ') || '—'}</td>
                                                                            </tr>
                                                                        );
                                                                    })}
                                                                </tbody>
                                                            </table>
                                                        )}
                                                    </td>
                                                </tr>
                                            )}
                                        </React.Fragment>
                                    ))}
                                </tbody>
                            </table>
                        </div>
                    </div>
                </div>
            )}

            <div className="card mt-4">
                <div className="card-header">
                    <h5 className="mb-0">
                        <i className="bi bi-info-circle me-2"></i>
                        About the GitHub App Integration
                    </h5>
                </div>
                <div className="card-body">
                    <p>
                        A connection lets secman list the repositories of one GitHub App and count their open
                        Dependabot alerts (Vulnerability Management → GitHub Repos). Add one connection per GitHub
                        instance (github.com, a GHE.com tenant, a GitHub Enterprise Server host); all enabled
                        connections and all their installations are imported together.
                    </p>
                    <h6>Required GitHub App permissions:</h6>
                    <ul>
                        <li><strong>Metadata</strong> — Read-only (list repositories)</li>
                        <li><strong>Dependabot alerts</strong> — Read-only (count open alerts)</li>
                    </ul>
                    <h6>Optional (reported by Test, not needed for counts):</h6>
                    <ul>
                        <li><strong>Contents</strong>, <strong>Administration</strong> — Read-only (owner resolution, alerts-enabled check)</li>
                        <li><strong>Members</strong> (organization) — Read-only (team maintainers)</li>
                    </ul>
                    <div className="alert alert-warning mb-0">
                        <i className="bi bi-shield-exclamation me-2"></i>
                        <strong>Security Note:</strong> The private key and the webhook secret are encrypted at rest
                        in the database and never returned by the API.
                    </div>
                </div>
            </div>
        </div>
    );
};

export default GithubConfigManagement;
