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
