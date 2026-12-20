export type IndexStatus = "READY" | "INDEXING" | "PARTIAL" | "FAILED" | "PENDING";
export type RiskLevel = "CRITICAL" | "HIGH" | "MEDIUM" | "LOW";
export type ReviewStatus = "COMPLETED" | "RUNNING" | "PENDING" | "FAILED";
export type FindingSeverity = "CRITICAL" | "HIGH" | "MEDIUM" | "LOW" | "INFO";
export type FindingSource = "DETERMINISTIC" | "AI_REASONING";
export type DependencyEdgeType = "CALLS" | "EXTENDS" | "IMPLEMENTS" | "TESTS";
export type GraphNodeRole = "CHANGED" | "IMPACTED" | "BREAKING" | "TEST";
export type PipelineStageStatus = "COMPLETED" | "RUNNING" | "PENDING" | "FAILED";

export type ApiMode = "demo" | "live" | "misconfigured";
export type BackendConnectionState =
  | "demo"
  | "checking"
  | "connected"
  | "unavailable"
  | "misconfigured";

export interface GitHubInstallationSummary {
  id: string;
  githubInstallationId: number;
  accountLogin: string;
  accountType: string;
  status: string;
}

export interface GitHubStatus {
  configured: boolean;
  appSlug: string | null;
  missingConfiguration: string[];
  installations: GitHubInstallationSummary[];
}

export interface GitHubAvailableRepo {
  githubRepoId: number;
  owner: string;
  name: string;
  fullName: string;
  defaultBranch: string;
  primaryLanguage: string | null;
  isPrivate: boolean;
  connected: boolean;
}

export interface GitHubSelectRepositoriesResult {
  repositoriesConnected: number;
  indexingJobsCreated: number;
  repositoryIds: string[];
}

export interface PullRequestSummary {
  id: string;
  repositoryId: string;
  repositoryFullName: string;
  githubPrNumber: number;
  title: string;
  author: string;
  baseBranch: string;
  headBranch: string;
  state: string;
  latestAnalysisStatus: string | null;
  findingsCount: number;
  updatedAt: string;
}

export interface PullRequestDetailLive {
  pullRequest: PullRequestSummary;
  revision: {
    id: string;
    revisionNumber: number;
    baseSha: string;
    headSha: string;
    createdAt: string;
  } | null;
  analysisJob: {
    id: string;
    jobType: string;
    status: string;
    attemptCount: number;
    maxAttempts: number;
    errorMessage: string | null;
    startedAt: string | null;
    completedAt: string | null;
    createdAt: string;
  } | null;
  repositorySnapshot: {
    repositoryVersionId: string;
    commitSha: string;
    indexStatus: string;
    fileCount: number;
    symbolCount: number;
    referenceCount: number;
    resolvedReferenceCount: number;
    unresolvedReferenceCount: number;
    ambiguousReferenceCount: number;
  } | null;
  findings: Array<{
    id: string;
    severity: string;
    source: string;
    category: string;
    filePath: string;
    startLine: number;
    endLine: number;
    title: string;
    explanation: string;
    suggestedFix: string | null;
    confidence: number | null;
  }>;
}

export interface RepositorySummary {
  id: string;
  fullName: string;
  owner: string;
  name: string;
  defaultBranch: string;
  primaryLanguage: string | null;
  repositoryStatus: string;
  latestVersionId: string | null;
  latestCommitSha: string | null;
  latestIndexStatus: IndexStatus | null;
  lastIndexedAt: string | null;
  fileCount: number;
  javaFileCount: number;
  symbolCount: number;
  referenceCount: number;
  resolvedReferenceCount: number;
  unresolvedReferenceCount: number;
  ambiguousReferenceCount: number;
  externalReferenceCount: number;
  unsupportedReferenceCount: number;
}

export interface PagedResponse<T> {
  items: T[];
  page: number;
  size: number;
  totalItems: number;
  totalPages: number;
}

export interface RepositoryListParams {
  page?: number;
  size?: number;
  q?: string;
}

export interface Repository {
  id: string;
  fullName: string;
  owner: string;
  name: string;
  primaryLanguage: string;
  defaultBranch: string;
  indexStatus: IndexStatus;
  lastIndexedCommit: string;
  lastReviewAt: string;
  openPrCount: number;
  recentActivity: string;
}

export interface RepositoryVersion {
  id: string;
  repositoryId: string;
  commitSha: string;
  indexStatus: IndexStatus;
  indexedAt: string;
  filesIndexed: number;
  symbolsExtracted: number;
}

export interface PullRequest {
  id: string;
  repositoryId: string;
  repositoryFullName: string;
  githubPrNumber: number;
  title: string;
  author: string;
  baseBranch: string;
  headBranch: string;
  riskLevel: RiskLevel;
  reviewStatus: ReviewStatus;
  updatedAt: string;
  findingsCount: number;
}

export interface PullRequestRevision {
  id: string;
  pullRequestId: string;
  revisionNumber: number;
  baseSha: string;
  headSha: string;
  createdAt: string;
}

export interface PipelineStage {
  id: string;
  label: string;
  status: PipelineStageStatus;
  durationMs: number | null;
  detail: string;
}

export interface AnalysisJob {
  id: string;
  pullRequestId: string;
  revisionId: string;
  status: ReviewStatus;
  stages: PipelineStage[];
  startedAt: string;
  completedAt: string | null;
}

export interface FindingEvidence {
  id: string;
  filePath: string;
  startLine: number;
  endLine: number;
  evidenceType: "DIFF_HUNK" | "CALLER" | "CALLEE" | "CONTRACT" | "TEST_GAP";
  excerpt: string;
}

export interface ReviewFinding {
  id: string;
  severity: FindingSeverity;
  source: FindingSource;
  category: string;
  filePath: string;
  startLine: number;
  endLine: number;
  title: string;
  explanation: string;
  suggestedFix: string;
  confidence: number;
  evidence: FindingEvidence[];
}

export interface DependencyNode {
  id: string;
  symbolName: string;
  qualifiedName: string;
  filePath: string;
  lineRange: string;
  role: GraphNodeRole;
  hopDistance: number;
  summary: string;
}

export interface DependencyEdge {
  id: string;
  source: string;
  target: string;
  edgeType: DependencyEdgeType;
  provenance: "SCIP" | "DERIVED_CALL_GRAPH" | "TREE_SITTER";
  breaking: boolean;
}

export interface Telemetry {
  analysisDurationMs: number;
  filesAnalyzed: number;
  symbolsTraced: number;
  tokensUsed: number;
  estimatedCostUsd: number;
  isMockDemo: boolean;
}

export interface PullRequestDetail {
  pullRequest: PullRequest;
  revision: PullRequestRevision;
  analysisJob: AnalysisJob;
  nodes: DependencyNode[];
  edges: DependencyEdge[];
  findings: ReviewFinding[];
  simulatedSummaryStream: string;
  telemetry: Telemetry;
}

export interface GuardrailSettings {
  minimumSeverity: FindingSeverity;
  requireTestCoverageForPublicMethods: boolean;
  aiReviewEnabled: boolean;
  deterministicChecksEnabled: boolean;
  includeSuggestedFixes: boolean;
  publishGitHubComments: boolean;
}
