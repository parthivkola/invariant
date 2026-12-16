export type Issue = { path: string; code: string };

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string,
              readonly details: Issue[], readonly correlationId?: string) {
    super(message);
  }
}

export class Api {
  constructor(private readonly csrf?: string, private readonly expired?: () => void,
              private readonly workspaceId?: string) {}

  async request<T>(path: string, options: {
    method?: string;
    json?: unknown;
    rawJson?: string;
    etag?: string;
    key?: string;
    signal?: AbortSignal;
  } = {}) {
    const headers = new Headers();
    const body = options.rawJson ?? (options.json === undefined ? undefined : JSON.stringify(options.json));
    if (body !== undefined) headers.set('Content-Type', 'application/json');
    if (this.csrf && options.method && options.method !== 'GET') headers.set('X-CSRF-Token', this.csrf);
    if (options.etag) headers.set('If-Match', options.etag);
    if (options.key) headers.set('Idempotency-Key', options.key);
    const response = await this.fetchWorkspace(path, {
      method: options.method ?? 'GET', body, headers, signal: options.signal, credentials: 'same-origin',
    });
    if (!response.ok) {
      if (response.status === 401) this.expired?.();
      const problem = await response.json().catch(() => ({}));
      throw new ApiError(response.status, problem.code ?? '', problem.message ?? 'The request failed.',
        problem.details ?? [], problem.correlationId);
    }
    return {
      data: (response.status === 204 ? undefined : await response.json()) as T,
      etag: response.headers.get('ETag') ?? undefined,
      providerLogoutUrl: response.headers.get('X-Invariant-Logout-Url') ?? undefined,
    };
  }

  async download(path: string, name: string) {
    const response = await this.fetchWorkspace(path, { credentials: 'same-origin' });
    if (!response.ok) {
      if (response.status === 401) this.expired?.();
      const problem = await response.json().catch(() => ({}));
      throw new ApiError(response.status, problem.code ?? '', problem.message ?? 'Report download failed.',
        problem.details ?? [], problem.correlationId);
    }
    const url = URL.createObjectURL(await response.blob());
    const link = document.createElement('a');
    link.href = url;
    link.download = name;
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  private async fetchWorkspace(path: string, init: RequestInit) {
    const headers = new Headers(init.headers);
    if (this.workspaceId) headers.set('X-Invariant-Workspace', this.workspaceId);
    try {
      return await fetch('/api/v1' + path, { ...init, headers });
    } catch (failure) {
      if (init.signal?.aborted) throw failure;
      if (!navigator.onLine) {
        throw new ApiError(0, 'OFFLINE', "You're offline. Reconnect to the workspace and retry.", []);
      }
      throw new ApiError(0, 'NETWORK_UNAVAILABLE', 'The workspace could not reach the API. Retry the request.', []);
    }
  }

  async list<T>(path: string): Promise<T[]> {
    const items: T[] = [];
    let cursor: string | null = null;
    do {
      const query = new URLSearchParams({ limit: '100' });
      if (cursor) query.set('cursor', cursor);
      const separator = path.includes('?') ? '&' : '?';
      const page = await this.request<{ items: T[]; nextCursor: string | null }>(path + separator + query);
      items.push(...page.data.items);
      cursor = page.data.nextCursor;
    } while (cursor);
    return items;
  }
}

export type ProjectSettings = {
  timeoutMs: number;
  concurrency: number;
  responseCapBytes: number;
  retentionDays: number;
  mutationsEnabled: boolean;
  latencyGateEnabled?: boolean;
  diagnosisEnabled?: boolean;
};

export type ProjectLlmSettings = {
  projectId: string;
  providerName: string;
  endpointUrl: string;
  model: string;
  apiKeyConfigured: boolean;
  encryptionAvailable: boolean;
  allowedHosts: string[];
  version: number;
};

export type Project = {
  id: string;
  name: string;
  description: string;
  fixtureCount: number;
  latestVerdict: string | null;
  currentApprovedBaselineId: string | null;
  managedFields: string[];
  settings: ProjectSettings;
};

export type EnvironmentInput = {
  alias: string;
  role: 'KNOWN_GOOD' | 'CANDIDATE';
  baseUrl: string | null;
  allowedHosts: string[];
  secretRefs: string[];
  timeoutMs: number | null;
  concurrency: number | null;
};

export type Environment = EnvironmentInput & { id: string; version: number; retiredAt: string | null };

export type FixtureInput = {
  name: string;
  request: { method?: string; path: string; query?: unknown; headers?: unknown; body?: unknown };
  mandatory?: boolean;
  schema?: unknown;
  policy?: unknown;
};

export type Revision = FixtureInput & { id: string; version: number; createdAt: string };

export type Fixture = {
  id: string;
  status: 'ACTIVE' | 'RETIRED';
  validation: 'VALID' | 'INVALID';
  currentRevision: Revision;
  approvedBaselineIds?: string[];
};
