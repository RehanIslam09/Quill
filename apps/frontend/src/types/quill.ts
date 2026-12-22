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

export type SymbolKind =
  | "MODULE"
  | "CLASS"
  | "INTERFACE"
  | "ENUM"
  | "RECORD"
  | "ANNOTATION"
  | "METHOD"
  | "CONSTRUCTOR"
  | "FIELD";

export type ReferenceResolutionStatus =
  | "RESOLVED"
  | "UNRESOLVED"
  | "AMBIGUOUS"
  | "EXTERNAL"
  | "UNSUPPORTED";

export type ReferenceDirection = "ALL" | "OUTGOING" | "INCOMING";

export interface SourceSpan {
  startLine: number;
  endLine: number;
  startByte: number | null;
  endByte: number | null;
  startColumn: number | null;
  endColumn: number | null;
}

export interface RepositoryDetail {
  id: string;
  owner: string;
  name: string;
  fullName: string;
  isPrivate: boolean;
  defaultBranch: string | null;
  primaryLanguage: string | null;
  repositoryStatus: string;
  latestIndexStatus: IndexStatus | null;
  latestVersionId: string | null;
  latestCommitSha: string | null;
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
  edgeCount: number;
}

export interface VersionAnalysisJobInfo {
  id: string;
  jobType: string;
  status: string;
  attemptCount: number;
  maxAttempts: number;
  errorMessage: string | null;
  startedAt: string | null;
  completedAt: string | null;
  createdAt: string;
}

export interface RepositoryVersionSummary {
  id: string;
  repositoryId: string;
  commitSha: string;
  indexStatus: IndexStatus;
  createdAt: string;
  indexedAt: string | null;
  fileCount: number;
  javaFileCount: number;
  symbolCount: number;
  referenceCount: number;
  edgeCount: number;
  latestJob: VersionAnalysisJobInfo | null;
}

export interface RepositoryFile {
  id: string;
  repositoryVersionId: string;
  filePath: string;
  previousPath: string | null;
  language: string;
  contentHash: string;
  lineCount: number;
  isTest: boolean;
  createdAt: string;
  symbolCount: number;
  referenceCount: number;
}

export interface SymbolSummary {
  id: string;
  repositoryVersionId: string;
  fileId: string;
  filePath: string;
  parentSymbolId: string | null;
  parentQualifiedName: string | null;
  symbolKey: string;
  qualifiedName: string;
  simpleName: string;
  canonicalSignature: string | null;
  kind: string;
  visibility: string | null;
  modifiers: string[];
  span: SourceSpan;
  isTest: boolean;
  extractionStatus: string;
}

export interface RepositoryFileDetail {
  file: RepositoryFile;
  referenceStatusCounts: Record<string, number>;
  symbols: SymbolSummary[];
}

export interface SymbolDetail {
  id: string;
  repositoryVersionId: string;
  fileId: string;
  filePath: string;
  parentSymbolId: string | null;
  parentSymbolKey: string | null;
  parentQualifiedName: string | null;
  symbolKey: string;
  identityVersion: string;
  scipSymbol: string | null;
  qualifiedName: string;
  simpleName: string;
  canonicalSignature: string | null;
  signature: string | null;
  kind: string;
  visibility: string | null;
  resolutionSource: string;
  returnType: string | null;
  modifiers: string[];
  annotations: string[];
  typeParameters: string[];
  extendsTypes: string[];
  implementsTypes: string[];
  throwsTypes: string[];
  span: SourceSpan;
  isTest: boolean;
  extractionStatus: string;
  createdAt: string;
}

export interface SymbolRefEndpoint {
  id: string;
  symbolKey: string;
  qualifiedName: string;
  simpleName: string;
  canonicalSignature: string | null;
  kind: string;
  fileId: string;
  filePath: string;
  startLine: number;
  endLine: number;
}

export interface DirectionReferenceCounts {
  total: number;
  byResolutionStatus: Record<string, number>;
  byReferenceKind: Record<string, number>;
  byResolutionMethod: Record<string, number>;
}

export interface SymbolReferenceSummary {
  repositoryVersionId: string;
  symbolId: string;
  outgoing: DirectionReferenceCounts;
  incoming: DirectionReferenceCounts;
}

export interface SymbolReference {
  id: string;
  repositoryVersionId: string;
  direction: "OUTGOING" | "INCOMING";
  referenceKey: string;
  referenceKind: string;
  resolutionStatus: ReferenceResolutionStatus;
  resolutionMethod: string;
  attributionStatus: string;
  provenance: string;
  sourceFileId: string;
  sourceFilePath: string;
  sourceSymbol: SymbolRefEndpoint | null;
  targetSymbol: SymbolRefEndpoint | null;
  qualifier: string | null;
  candidateTargetName: string;
  arity: number | null;
  candidateTargetSymbolKeys: string[];
  externalFqn: string | null;
  diagnosticCode: string | null;
  span: SourceSpan;
  createdAt: string;
}

export interface EdgeEvidenceSpan {
  referenceId: string;
  referenceKind: string;
  resolutionMethod: string;
  sourceFilePath: string;
  startLine: number;
  endLine: number;
  startColumn: number;
  endColumn: number;
  candidateTargetName: string;
}

export interface SymbolDependencyEdge {
  id: string;
  edgeType: string;
  provenance: string;
  confidence: number;
  weight: number;
  sourceSymbol: SymbolRefEndpoint;
  targetSymbol: SymbolRefEndpoint;
  evidenceSpans: EdgeEvidenceSpan[];
}

export interface SymbolDependencies {
  repositoryVersionId: string;
  symbolId: string;
  focusSymbol: SymbolRefEndpoint;
  limitPerDirection: number;
  outgoingTruncated: boolean;
  incomingTruncated: boolean;
  outgoing: SymbolDependencyEdge[];
  incoming: SymbolDependencyEdge[];
}

export interface RepositoryFilesParams {
  page?: number;
  size?: number;
  language?: string;
  category?: "SOURCE" | "TEST";
  isTest?: boolean;
  pathPrefix?: string;
}

export interface VersionSymbolsParams {
  page?: number;
  size?: number;
  fileId?: string;
  kind?: string;
  q?: string;
}

export interface SymbolReferencesParams {
  page?: number;
  size?: number;
  direction?: ReferenceDirection;
  status?: ReferenceResolutionStatus;
  kind?: string;
}

export interface SymbolDependenciesParams {
  direction?: ReferenceDirection;
  edgeType?: string;
  limit?: number;
}
