import { z } from "zod";
import {
  DEFAULT_GUARDRAIL_SETTINGS,
  MOCK_PR_DETAILS,
  MOCK_PULL_REQUESTS,
  MOCK_REPOSITORIES,
} from "@/lib/mock-data/quillMockData";
import {
  GitHubAvailableRepoSchema,
  GitHubInstallUrlSchema,
  GitHubSelectRepositoriesResultSchema,
  GitHubStatusSchema,
  PagedPullRequestsResponseSchema,
  PagedRepositoriesResponseSchema,
  PullRequestDetailLiveSchema,
  PullRequestSchema,
  RepositorySchema,
} from "@/lib/schemas/quill";
import type {
  ApiMode,
  BackendConnectionState,
  GitHubAvailableRepo,
  GitHubSelectRepositoriesResult,
  GitHubStatus,
  GuardrailSettings,
  PagedResponse,
  PullRequest,
  PullRequestDetail,
  PullRequestDetailLive,
  PullRequestSummary,
  Repository,
  RepositoryListParams,
  RepositorySummary,
} from "@/types/quill";

export type QuillApiErrorCode =
  | "CONFIG_ERROR"
  | "TIMEOUT_ERROR"
  | "NETWORK_ERROR"
  | "HTTP_ERROR"
  | "VALIDATION_ERROR";

export class QuillApiError extends Error {
  readonly code: QuillApiErrorCode;
  readonly status?: number;
  readonly detail?: string;

  constructor(code: QuillApiErrorCode, message: string, status?: number, detail?: string) {
    super(message);
    this.name = "QuillApiError";
    this.code = code;
    this.status = status;
    this.detail = detail;
  }
}

export interface QuillApiClient {
  readonly mode: ApiMode;
  checkBackendHealth(): Promise<BackendConnectionState>;
  listRepositoriesPage(params?: RepositoryListParams): Promise<PagedResponse<RepositorySummary>>;
  listRepositories(): Promise<Repository[]>;
  listPullRequestsPage(params?: { page?: number; size?: number }): Promise<PagedResponse<PullRequestSummary>>;
  listPullRequests(): Promise<PullRequest[]>;
  getPullRequestDetail(id: string): Promise<PullRequestDetail | null>;
  getPullRequestDetailLive(id: string): Promise<PullRequestDetailLive | null>;
  getGitHubStatus(): Promise<GitHubStatus>;
  getGitHubInstallUrl(): Promise<string>;
  listInstallationRepositories(installationId: number): Promise<GitHubAvailableRepo[]>;
  selectInstallationRepositories(
    installationId: number,
    githubRepositoryIds: number[]
  ): Promise<GitHubSelectRepositoriesResult>;
  getGuardrailSettings(): Promise<GuardrailSettings>;
  saveGuardrailSettings(settings: GuardrailSettings): Promise<GuardrailSettings>;
}

const DEFAULT_TIMEOUT_MS = 10_000;
const HEALTH_CACHE_TTL_MS = 15_000;

let cachedHealth: { state: BackendConnectionState; expiresAt: number } | null = null;
let inFlightHealthCheck: Promise<BackendConnectionState> | null = null;

export function resetHealthCheckCache(): void {
  cachedHealth = null;
  inFlightHealthCheck = null;
}

function mockRepoToSummary(repo: Repository): RepositorySummary {
  return {
    id: repo.id,
    fullName: repo.fullName,
    owner: repo.owner,
    name: repo.name,
    defaultBranch: repo.defaultBranch,
    primaryLanguage: repo.primaryLanguage,
    repositoryStatus: "ACTIVE",
    latestVersionId: `${repo.id}-v1`,
    latestCommitSha: repo.lastIndexedCommit,
    latestIndexStatus: repo.indexStatus,
    lastIndexedAt: null,
    fileCount: 0,
    javaFileCount: 0,
    symbolCount: 0,
    referenceCount: 0,
    resolvedReferenceCount: 0,
    unresolvedReferenceCount: 0,
    ambiguousReferenceCount: 0,
    externalReferenceCount: 0,
    unsupportedReferenceCount: 0,
  };
}

export class MockQuillApiClient implements QuillApiClient {
  readonly mode: ApiMode = "demo";
  private settings: GuardrailSettings = { ...DEFAULT_GUARDRAIL_SETTINGS };

  async checkBackendHealth(): Promise<BackendConnectionState> {
    return "demo";
  }

  async listRepositoriesPage(
    params: RepositoryListParams = {}
  ): Promise<PagedResponse<RepositorySummary>> {
    const page = params.page ?? 0;
    const size = params.size ?? 20;
    const q = params.q?.trim().toLowerCase() ?? "";
    const all = MOCK_REPOSITORIES.map((repo) => RepositorySchema.parse(repo))
      .map(mockRepoToSummary)
      .filter((r) => !q || r.fullName.toLowerCase().includes(q));
    const start = page * size;
    const items = all.slice(start, start + size);
    const totalPages = all.length === 0 ? 0 : Math.ceil(all.length / size);
    return { items, page, size, totalItems: all.length, totalPages };
  }

  async listRepositories(): Promise<Repository[]> {
    return MOCK_REPOSITORIES.map((repo) => RepositorySchema.parse(repo));
  }

  async listPullRequestsPage(
    params: { page?: number; size?: number } = {}
  ): Promise<PagedResponse<PullRequestSummary>> {
    const page = params.page ?? 0;
    const size = params.size ?? 20;
    const all: PullRequestSummary[] = MOCK_PULL_REQUESTS.map((pr) => ({
      id: pr.id,
      repositoryId: pr.repositoryId,
      repositoryFullName: pr.repositoryFullName,
      githubPrNumber: pr.githubPrNumber,
      title: pr.title,
      author: pr.author,
      baseBranch: pr.baseBranch,
      headBranch: pr.headBranch,
      state: "OPEN",
      latestAnalysisStatus: pr.reviewStatus,
      findingsCount: pr.findingsCount,
      updatedAt: pr.updatedAt,
    }));
    const start = page * size;
    return {
      items: all.slice(start, start + size),
      page,
      size,
      totalItems: all.length,
      totalPages: all.length === 0 ? 0 : Math.ceil(all.length / size),
    };
  }

  async listPullRequests(): Promise<PullRequest[]> {
    return MOCK_PULL_REQUESTS.map((pr) => PullRequestSchema.parse(pr));
  }

  async getPullRequestDetail(id: string): Promise<PullRequestDetail | null> {
    return MOCK_PR_DETAILS[id] ?? null;
  }

  async getPullRequestDetailLive(): Promise<PullRequestDetailLive | null> {
    return null;
  }

  async getGitHubStatus(): Promise<GitHubStatus> {
    return {
      configured: false,
      appSlug: null,
      missingConfiguration: [
        "GITHUB_APP_ID",
        "GITHUB_APP_SLUG",
        "GITHUB_APP_PRIVATE_KEY_PATH",
        "GITHUB_CLIENT_ID",
        "GITHUB_CLIENT_SECRET",
      ],
      installations: [],
    };
  }

  async getGitHubInstallUrl(): Promise<string> {
    throw new QuillApiError("CONFIG_ERROR", "GitHub App installation is unavailable in Demo Preview.");
  }

  async listInstallationRepositories(): Promise<GitHubAvailableRepo[]> {
    return [];
  }

  async selectInstallationRepositories(): Promise<GitHubSelectRepositoriesResult> {
    throw new QuillApiError("CONFIG_ERROR", "Repository selection is unavailable in Demo Preview.");
  }

  async getGuardrailSettings(): Promise<GuardrailSettings> {
    return { ...this.settings };
  }

  async saveGuardrailSettings(settings: GuardrailSettings): Promise<GuardrailSettings> {
    this.settings = { ...settings };
    return { ...this.settings };
  }
}

export class HttpQuillApiClient implements QuillApiClient {
  readonly mode: ApiMode;
  private readonly baseUrl: string;
  private readonly fetchImpl: typeof fetch;
  private readonly timeoutMs: number;
  private settings: GuardrailSettings = { ...DEFAULT_GUARDRAIL_SETTINGS };

  constructor(
    baseUrl: string | undefined,
    fetchImpl?: typeof fetch,
    timeoutMs: number = DEFAULT_TIMEOUT_MS
  ) {
    const trimmed = baseUrl?.trim() ?? "";
    this.baseUrl = trimmed.replace(/\/+$/, "");
    this.mode = this.baseUrl.length > 0 ? "live" : "misconfigured";
    this.fetchImpl = fetchImpl ?? ((input, init) => globalThis.fetch(input, init));
    this.timeoutMs = timeoutMs;
  }

  async checkBackendHealth(): Promise<BackendConnectionState> {
    if (this.mode === "misconfigured") {
      return "misconfigured";
    }
    const now = Date.now();
    if (cachedHealth && now < cachedHealth.expiresAt) {
      return cachedHealth.state;
    }
    if (inFlightHealthCheck) {
      return inFlightHealthCheck;
    }

    inFlightHealthCheck = (async () => {
      try {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), Math.min(4_000, this.timeoutMs));
        try {
          const doFetch = this.fetchImpl;
          const res = await doFetch(`${this.baseUrl}/actuator/health`, {
            method: "GET",
            headers: { Accept: "application/json" },
            signal: controller.signal,
          });
          if (!res.ok) {
            cachedHealth = { state: "unavailable", expiresAt: Date.now() + HEALTH_CACHE_TTL_MS };
            return "unavailable";
          }
          const body = (await res.json()) as { status?: string };
          const state: BackendConnectionState =
            body?.status === "UP" ? "connected" : "unavailable";
          cachedHealth = { state, expiresAt: Date.now() + HEALTH_CACHE_TTL_MS };
          return state;
        } finally {
          clearTimeout(timer);
        }
      } catch {
        cachedHealth = { state: "unavailable", expiresAt: Date.now() + HEALTH_CACHE_TTL_MS };
        return "unavailable";
      } finally {
        inFlightHealthCheck = null;
      }
    })();

    return inFlightHealthCheck;
  }

  async listRepositoriesPage(
    params: RepositoryListParams = {}
  ): Promise<PagedResponse<RepositorySummary>> {
    const search = new URLSearchParams();
    search.set("page", String(params.page ?? 0));
    search.set("size", String(params.size ?? 20));
    if (params.q && params.q.trim().length > 0) {
      search.set("q", params.q.trim());
    }
    return this.requestJson(
      `/api/v1/repositories?${search.toString()}`,
      { method: "GET" },
      PagedRepositoriesResponseSchema
    );
  }

  async listRepositories(): Promise<Repository[]> {
    const page = await this.listRepositoriesPage({ page: 0, size: 20 });
    return page.items.map((item) => ({
      id: item.id,
      fullName: item.fullName,
      owner: item.owner,
      name: item.name,
      primaryLanguage: item.primaryLanguage ?? "Unknown",
      defaultBranch: item.defaultBranch,
      indexStatus: item.latestIndexStatus ?? "PENDING",
      lastIndexedCommit: item.latestCommitSha ?? "—",
      lastReviewAt: item.lastIndexedAt ?? "—",
      openPrCount: 0,
      recentActivity: `${item.fileCount} files · ${item.symbolCount} symbols`,
    }));
  }

  async listPullRequestsPage(
    params: { page?: number; size?: number } = {}
  ): Promise<PagedResponse<PullRequestSummary>> {
    const search = new URLSearchParams();
    search.set("page", String(params.page ?? 0));
    search.set("size", String(params.size ?? 20));
    return this.requestJson(
      `/api/v1/pull-requests?${search.toString()}`,
      { method: "GET" },
      PagedPullRequestsResponseSchema
    );
  }

  async listPullRequests(): Promise<PullRequest[]> {
    const page = await this.listPullRequestsPage({ page: 0, size: 20 });
    return page.items.map((item) => ({
      id: item.id,
      repositoryId: item.repositoryId,
      repositoryFullName: item.repositoryFullName,
      githubPrNumber: item.githubPrNumber,
      title: item.title,
      author: item.author,
      baseBranch: item.baseBranch,
      headBranch: item.headBranch,
      riskLevel: "LOW",
      reviewStatus:
        item.latestAnalysisStatus === "COMPLETED" ||
        item.latestAnalysisStatus === "RUNNING" ||
        item.latestAnalysisStatus === "FAILED"
          ? item.latestAnalysisStatus
          : "PENDING",
      updatedAt: item.updatedAt,
      findingsCount: item.findingsCount,
    }));
  }

  async getPullRequestDetail(): Promise<PullRequestDetail | null> {
    return null;
  }

  async getPullRequestDetailLive(id: string): Promise<PullRequestDetailLive | null> {
    if (this.mode === "misconfigured") {
      throw new QuillApiError(
        "CONFIG_ERROR",
        "NEXT_PUBLIC_API_BASE_URL is not configured for live backend mode."
      );
    }
    try {
      return await this.requestJson(
        `/api/v1/pull-requests/${encodeURIComponent(id)}`,
        { method: "GET" },
        PullRequestDetailLiveSchema
      );
    } catch (err) {
      if (err instanceof QuillApiError && err.code === "HTTP_ERROR" && err.status === 404) {
        return null;
      }
      throw err;
    }
  }

  async getGitHubStatus(): Promise<GitHubStatus> {
    return this.requestJson("/api/v1/github/status", { method: "GET" }, GitHubStatusSchema);
  }

  async getGitHubInstallUrl(): Promise<string> {
    const res = await this.requestJson(
      "/api/v1/github/install-url",
      { method: "GET" },
      GitHubInstallUrlSchema
    );
    return res.installUrl;
  }

  async listInstallationRepositories(installationId: number): Promise<GitHubAvailableRepo[]> {
    return this.requestJson(
      `/api/v1/github/installations/${installationId}/repositories`,
      { method: "GET" },
      z.array(GitHubAvailableRepoSchema)
    );
  }

  async selectInstallationRepositories(
    installationId: number,
    githubRepositoryIds: number[]
  ): Promise<GitHubSelectRepositoriesResult> {
    return this.requestJson(
      `/api/v1/github/installations/${installationId}/repositories/select`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ githubRepositoryIds }),
      },
      GitHubSelectRepositoriesResultSchema
    );
  }

  async getGuardrailSettings(): Promise<GuardrailSettings> {
    return { ...this.settings };
  }

  async saveGuardrailSettings(settings: GuardrailSettings): Promise<GuardrailSettings> {
    this.settings = { ...settings };
    return { ...this.settings };
  }

  private async requestJson<T>(
    path: string,
    init: RequestInit,
    schema: z.ZodType<T>
  ): Promise<T> {
    if (this.mode === "misconfigured") {
      throw new QuillApiError(
        "CONFIG_ERROR",
        "NEXT_PUBLIC_API_BASE_URL is not configured for live backend mode."
      );
    }

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    let response: Response;
    try {
      const doFetch = this.fetchImpl;
      response = await doFetch(`${this.baseUrl}${path}`, {
        ...init,
        headers: {
          Accept: "application/json",
          ...(init.headers ?? {}),
        },
        signal: controller.signal,
      });
    } catch (err) {
      clearTimeout(timer);
      if (err instanceof DOMException && err.name === "AbortError") {
        throw new QuillApiError(
          "TIMEOUT_ERROR",
          "Backend request timed out.",
          undefined,
          `Timed out after ${this.timeoutMs}ms`
        );
      }
      if (err instanceof Error && err.name === "AbortError") {
        throw new QuillApiError(
          "TIMEOUT_ERROR",
          "Backend request timed out.",
          undefined,
          `Timed out after ${this.timeoutMs}ms`
        );
      }
      const detail = err instanceof Error ? err.message : "Network request failed";
      throw new QuillApiError(
        "NETWORK_ERROR",
        "Unable to reach the Quill backend API.",
        undefined,
        detail
      );
    }
    clearTimeout(timer);

    if (!response.ok) {
      let detail = response.statusText;
      try {
        const body = (await response.json()) as { detail?: string; title?: string };
        detail = body.detail || body.title || detail;
      } catch {
        // Ignore non-JSON error body
      }
      throw new QuillApiError(
        "HTTP_ERROR",
        `Backend returned HTTP ${response.status}`,
        response.status,
        detail
      );
    }

    let json: unknown;
    try {
      json = await response.json();
    } catch {
      throw new QuillApiError("VALIDATION_ERROR", "Backend returned invalid JSON.");
    }

    const parsed = schema.safeParse(json);
    if (!parsed.success) {
      throw new QuillApiError(
        "VALIDATION_ERROR",
        "Backend response failed schema validation.",
        response.status,
        parsed.error.issues[0]?.message
      );
    }
    return parsed.data;
  }
}

export function createQuillApiClient(options?: {
  demoMode?: boolean;
  apiBaseUrl?: string;
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
}): QuillApiClient {
  const demo = options?.demoMode ?? process.env.NEXT_PUBLIC_QUILL_DEMO_MODE === "true";
  if (demo) {
    return new MockQuillApiClient();
  }
  const baseUrl = options?.apiBaseUrl ?? process.env.NEXT_PUBLIC_API_BASE_URL;
  return new HttpQuillApiClient(baseUrl, options?.fetchImpl, options?.timeoutMs);
}

export const quillApi: QuillApiClient = createQuillApiClient();
