import { z } from "zod";

export const IndexStatusSchema = z.enum(["READY", "INDEXING", "PARTIAL", "FAILED", "PENDING"]);

export const RepositorySummarySchema = z.object({
  id: z.string(),
  fullName: z.string(),
  owner: z.string(),
  name: z.string(),
  defaultBranch: z.string(),
  primaryLanguage: z.string().nullable(),
  repositoryStatus: z.string(),
  latestVersionId: z.string().nullable(),
  latestCommitSha: z.string().nullable(),
  latestIndexStatus: IndexStatusSchema.nullable(),
  lastIndexedAt: z.string().nullable(),
  fileCount: z.number().int().nonnegative(),
  javaFileCount: z.number().int().nonnegative(),
  symbolCount: z.number().int().nonnegative(),
  referenceCount: z.number().int().nonnegative(),
  resolvedReferenceCount: z.number().int().nonnegative(),
  unresolvedReferenceCount: z.number().int().nonnegative(),
  ambiguousReferenceCount: z.number().int().nonnegative(),
  externalReferenceCount: z.number().int().nonnegative(),
  unsupportedReferenceCount: z.number().int().nonnegative(),
});

export const PagedRepositoriesResponseSchema = z.object({
  items: z.array(RepositorySummarySchema),
  page: z.number().int().nonnegative(),
  size: z.number().int().positive(),
  totalItems: z.number().int().nonnegative(),
  totalPages: z.number().int().nonnegative(),
});

export const GitHubStatusSchema = z.object({
  configured: z.boolean(),
  appSlug: z.string().nullable(),
  missingConfiguration: z.array(z.string()),
  installations: z.array(
    z.object({
      id: z.string(),
      githubInstallationId: z.number().int(),
      accountLogin: z.string(),
      accountType: z.string(),
      status: z.string(),
    })
  ),
});

export const GitHubInstallUrlSchema = z.object({
  installUrl: z.string().url(),
});

export const GitHubAvailableRepoSchema = z.object({
  githubRepoId: z.number().int(),
  owner: z.string(),
  name: z.string(),
  fullName: z.string(),
  defaultBranch: z.string(),
  primaryLanguage: z.string().nullable(),
  isPrivate: z.boolean(),
  connected: z.boolean(),
});

export const GitHubSelectRepositoriesResultSchema = z.object({
  repositoriesConnected: z.number().int().nonnegative(),
  indexingJobsCreated: z.number().int().nonnegative(),
  repositoryIds: z.array(z.string()),
});

export const PullRequestSummarySchema = z.object({
  id: z.string(),
  repositoryId: z.string(),
  repositoryFullName: z.string(),
  githubPrNumber: z.number().int().positive(),
  title: z.string(),
  author: z.string(),
  baseBranch: z.string(),
  headBranch: z.string(),
  state: z.string(),
  latestAnalysisStatus: z.string().nullable(),
  findingsCount: z.number().int().nonnegative(),
  updatedAt: z.string(),
});

export const PagedPullRequestsResponseSchema = z.object({
  items: z.array(PullRequestSummarySchema),
  page: z.number().int().nonnegative(),
  size: z.number().int().positive(),
  totalItems: z.number().int().nonnegative(),
  totalPages: z.number().int().nonnegative(),
});

export const PullRequestDetailLiveSchema = z.object({
  pullRequest: PullRequestSummarySchema,
  revision: z
    .object({
      id: z.string(),
      revisionNumber: z.number().int(),
      baseSha: z.string(),
      headSha: z.string(),
      createdAt: z.string(),
    })
    .nullable(),
  analysisJob: z
    .object({
      id: z.string(),
      jobType: z.string(),
      status: z.string(),
      attemptCount: z.number().int(),
      maxAttempts: z.number().int(),
      errorMessage: z.string().nullable(),
      startedAt: z.string().nullable(),
      completedAt: z.string().nullable(),
      createdAt: z.string(),
    })
    .nullable(),
  repositorySnapshot: z
    .object({
      repositoryVersionId: z.string(),
      commitSha: z.string(),
      indexStatus: z.string(),
      fileCount: z.number().int().nonnegative(),
      symbolCount: z.number().int().nonnegative(),
      referenceCount: z.number().int().nonnegative(),
      resolvedReferenceCount: z.number().int().nonnegative(),
      unresolvedReferenceCount: z.number().int().nonnegative(),
      ambiguousReferenceCount: z.number().int().nonnegative(),
    })
    .nullable(),
  findings: z.array(
    z.object({
      id: z.string(),
      severity: z.string(),
      source: z.string(),
      category: z.string(),
      filePath: z.string(),
      startLine: z.number().int(),
      endLine: z.number().int(),
      title: z.string(),
      explanation: z.string(),
      suggestedFix: z.string().nullable(),
      confidence: z.number().nullable(),
    })
  ),
});

export const RepositorySchema = z.object({
  id: z.string(),
  fullName: z.string(),
  owner: z.string(),
  name: z.string(),
  primaryLanguage: z.string(),
  defaultBranch: z.string(),
  indexStatus: z.enum(["READY", "INDEXING", "PARTIAL", "FAILED", "PENDING"]),
  lastIndexedCommit: z.string(),
  lastReviewAt: z.string(),
  openPrCount: z.number().int().nonnegative(),
  recentActivity: z.string(),
});

export const PullRequestSchema = z.object({
  id: z.string(),
  repositoryId: z.string(),
  repositoryFullName: z.string(),
  githubPrNumber: z.number().int().positive(),
  title: z.string(),
  author: z.string(),
  baseBranch: z.string(),
  headBranch: z.string(),
  riskLevel: z.enum(["CRITICAL", "HIGH", "MEDIUM", "LOW"]),
  reviewStatus: z.enum(["COMPLETED", "RUNNING", "PENDING", "FAILED"]),
  updatedAt: z.string(),
  findingsCount: z.number().int().nonnegative(),
});

export function pagedResponseSchema<T extends z.ZodType>(itemSchema: T) {
  return z.object({
    items: z.array(itemSchema),
    page: z.number().int().nonnegative(),
    size: z.number().int().positive(),
    totalItems: z.number().int().nonnegative(),
    totalPages: z.number().int().nonnegative(),
  });
}

export const ReferenceResolutionStatusSchema = z.enum([
  "RESOLVED",
  "UNRESOLVED",
  "AMBIGUOUS",
  "EXTERNAL",
  "UNSUPPORTED",
]);

export const SourceSpanSchema = z.object({
  startLine: z.number().int().positive(),
  endLine: z.number().int().positive(),
  startByte: z.number().int().nonnegative().nullable(),
  endByte: z.number().int().nonnegative().nullable(),
  startColumn: z.number().int().nonnegative().nullable(),
  endColumn: z.number().int().nonnegative().nullable(),
});

export const RepositoryDetailSchema = z.object({
  id: z.string(),
  owner: z.string(),
  name: z.string(),
  fullName: z.string(),
  isPrivate: z.boolean(),
  defaultBranch: z.string().nullable(),
  primaryLanguage: z.string().nullable(),
  repositoryStatus: z.string(),
  latestIndexStatus: IndexStatusSchema.nullable(),
  latestVersionId: z.string().nullable(),
  latestCommitSha: z.string().nullable(),
  lastIndexedAt: z.string().nullable(),
  fileCount: z.number().int().nonnegative(),
  javaFileCount: z.number().int().nonnegative(),
  symbolCount: z.number().int().nonnegative(),
  referenceCount: z.number().int().nonnegative(),
  resolvedReferenceCount: z.number().int().nonnegative(),
  unresolvedReferenceCount: z.number().int().nonnegative(),
  ambiguousReferenceCount: z.number().int().nonnegative(),
  externalReferenceCount: z.number().int().nonnegative(),
  unsupportedReferenceCount: z.number().int().nonnegative(),
  edgeCount: z.number().int().nonnegative(),
});

export const VersionAnalysisJobInfoSchema = z.object({
  id: z.string(),
  jobType: z.string(),
  status: z.string(),
  attemptCount: z.number().int().nonnegative(),
  maxAttempts: z.number().int().positive(),
  errorMessage: z.string().nullable(),
  startedAt: z.string().nullable(),
  completedAt: z.string().nullable(),
  createdAt: z.string(),
});

export const RepositoryVersionSummarySchema = z.object({
  id: z.string(),
  repositoryId: z.string(),
  commitSha: z.string(),
  indexStatus: IndexStatusSchema,
  createdAt: z.string(),
  indexedAt: z.string().nullable(),
  fileCount: z.number().int().nonnegative(),
  javaFileCount: z.number().int().nonnegative(),
  symbolCount: z.number().int().nonnegative(),
  referenceCount: z.number().int().nonnegative(),
  edgeCount: z.number().int().nonnegative(),
  latestJob: VersionAnalysisJobInfoSchema.nullable(),
});

export const PagedRepositoryVersionsResponseSchema = pagedResponseSchema(
  RepositoryVersionSummarySchema
);

export const RepositoryFileSchema = z.object({
  id: z.string(),
  repositoryVersionId: z.string(),
  filePath: z.string(),
  previousPath: z.string().nullable(),
  language: z.string(),
  contentHash: z.string(),
  lineCount: z.number().int().nonnegative(),
  isTest: z.boolean(),
  createdAt: z.string(),
  symbolCount: z.number().int().nonnegative(),
  referenceCount: z.number().int().nonnegative(),
});

export const PagedRepositoryFilesResponseSchema = pagedResponseSchema(RepositoryFileSchema);

export const SymbolSummarySchema = z.object({
  id: z.string(),
  repositoryVersionId: z.string(),
  fileId: z.string(),
  filePath: z.string(),
  parentSymbolId: z.string().nullable(),
  parentQualifiedName: z.string().nullable(),
  symbolKey: z.string(),
  qualifiedName: z.string(),
  simpleName: z.string(),
  canonicalSignature: z.string().nullable(),
  kind: z.string(),
  visibility: z.string().nullable(),
  modifiers: z.array(z.string()),
  span: SourceSpanSchema,
  isTest: z.boolean(),
  extractionStatus: z.string(),
});

export const PagedSymbolsResponseSchema = pagedResponseSchema(SymbolSummarySchema);

export const RepositoryFileDetailSchema = z.object({
  file: RepositoryFileSchema,
  referenceStatusCounts: z.record(z.string(), z.number().int().nonnegative()),
  symbols: z.array(SymbolSummarySchema),
});

export const SymbolDetailSchema = z.object({
  id: z.string(),
  repositoryVersionId: z.string(),
  fileId: z.string(),
  filePath: z.string(),
  parentSymbolId: z.string().nullable(),
  parentSymbolKey: z.string().nullable(),
  parentQualifiedName: z.string().nullable(),
  symbolKey: z.string(),
  identityVersion: z.string(),
  scipSymbol: z.string().nullable(),
  qualifiedName: z.string(),
  simpleName: z.string(),
  canonicalSignature: z.string().nullable(),
  signature: z.string().nullable(),
  kind: z.string(),
  visibility: z.string().nullable(),
  resolutionSource: z.string(),
  returnType: z.string().nullable(),
  modifiers: z.array(z.string()),
  annotations: z.array(z.string()),
  typeParameters: z.array(z.string()),
  extendsTypes: z.array(z.string()),
  implementsTypes: z.array(z.string()),
  throwsTypes: z.array(z.string()),
  span: SourceSpanSchema,
  isTest: z.boolean(),
  extractionStatus: z.string(),
  createdAt: z.string(),
});

export const SymbolRefEndpointSchema = z.object({
  id: z.string(),
  symbolKey: z.string(),
  qualifiedName: z.string(),
  simpleName: z.string(),
  canonicalSignature: z.string().nullable(),
  kind: z.string(),
  fileId: z.string(),
  filePath: z.string(),
  startLine: z.number().int().positive(),
  endLine: z.number().int().positive(),
});

export const DirectionReferenceCountsSchema = z.object({
  total: z.number().int().nonnegative(),
  byResolutionStatus: z.record(z.string(), z.number().int().nonnegative()),
  byReferenceKind: z.record(z.string(), z.number().int().nonnegative()),
  byResolutionMethod: z.record(z.string(), z.number().int().nonnegative()),
});

export const SymbolReferenceSummarySchema = z.object({
  repositoryVersionId: z.string(),
  symbolId: z.string(),
  outgoing: DirectionReferenceCountsSchema,
  incoming: DirectionReferenceCountsSchema,
});

export const SymbolReferenceSchema = z.object({
  id: z.string(),
  repositoryVersionId: z.string(),
  direction: z.enum(["OUTGOING", "INCOMING"]),
  referenceKey: z.string(),
  referenceKind: z.string(),
  resolutionStatus: ReferenceResolutionStatusSchema,
  resolutionMethod: z.string(),
  attributionStatus: z.string(),
  provenance: z.string(),
  sourceFileId: z.string(),
  sourceFilePath: z.string(),
  sourceSymbol: SymbolRefEndpointSchema.nullable(),
  targetSymbol: SymbolRefEndpointSchema.nullable(),
  qualifier: z.string().nullable(),
  candidateTargetName: z.string(),
  arity: z.number().int().nonnegative().nullable(),
  candidateTargetSymbolKeys: z.array(z.string()),
  externalFqn: z.string().nullable(),
  diagnosticCode: z.string().nullable(),
  span: SourceSpanSchema,
  createdAt: z.string(),
});

export const PagedSymbolReferencesResponseSchema = pagedResponseSchema(SymbolReferenceSchema);

export const EdgeEvidenceSpanSchema = z.object({
  referenceId: z.string(),
  referenceKind: z.string(),
  resolutionMethod: z.string(),
  sourceFilePath: z.string(),
  startLine: z.number().int().positive(),
  endLine: z.number().int().positive(),
  startColumn: z.number().int().nonnegative(),
  endColumn: z.number().int().nonnegative(),
  candidateTargetName: z.string(),
});

export const SymbolDependencyEdgeSchema = z.object({
  id: z.string(),
  edgeType: z.string(),
  provenance: z.string(),
  confidence: z.number(),
  weight: z.number(),
  sourceSymbol: SymbolRefEndpointSchema,
  targetSymbol: SymbolRefEndpointSchema,
  evidenceSpans: z.array(EdgeEvidenceSpanSchema),
});

export const SymbolDependenciesSchema = z.object({
  repositoryVersionId: z.string(),
  symbolId: z.string(),
  focusSymbol: SymbolRefEndpointSchema,
  limitPerDirection: z.number().int().positive(),
  outgoingTruncated: z.boolean(),
  incomingTruncated: z.boolean(),
  outgoing: z.array(SymbolDependencyEdgeSchema),
  incoming: z.array(SymbolDependencyEdgeSchema),
});
