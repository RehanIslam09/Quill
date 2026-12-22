"use client";

import Link from "next/link";
import { ArrowLeft, GitBranch, GitCommitHorizontal, Globe, Lock } from "lucide-react";
import { IndexStatusBadge, formatTimestamp } from "@/components/explorer/ExplorerStatusBadge";
import type { RepositoryDetail, RepositoryVersionSummary } from "@/types/quill";

export function RepositoryOverviewHeader({
  repository,
  versions,
  selectedVersionId,
  onSelectVersion,
  versionsLoading,
}: {
  repository: RepositoryDetail;
  versions: RepositoryVersionSummary[];
  selectedVersionId: string | null;
  onSelectVersion: (versionId: string) => void;
  versionsLoading: boolean;
}) {
  const selectedVersion = versions.find((v) => v.id === selectedVersionId) ?? null;

  const activeStatus = selectedVersion?.indexStatus ?? repository.latestIndexStatus;
  const activeCommit = selectedVersion?.commitSha ?? repository.latestCommitSha;
  const activeIndexedAt = selectedVersion ? selectedVersion.indexedAt : repository.lastIndexedAt;
  const activeFiles = selectedVersion ? selectedVersion.fileCount : repository.fileCount;
  const activeJavaFiles = selectedVersion ? selectedVersion.javaFileCount : repository.javaFileCount;
  const activeSymbols = selectedVersion ? selectedVersion.symbolCount : repository.symbolCount;
  const activeRefs = selectedVersion ? selectedVersion.referenceCount : repository.referenceCount;
  const activeEdges = selectedVersion ? selectedVersion.edgeCount : repository.edgeCount;

  return (
    <section aria-labelledby="repo-explorer-heading" className="mb-6 space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Link
          href="/app/repositories"
          className="inline-flex items-center gap-1.5 text-xs text-[#A1A1A6] transition-colors hover:text-[#F5F5F7] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          Repositories
        </Link>

        <div className="flex flex-wrap items-center gap-2">
          <label htmlFor="repo-version-select" className="text-xs text-[#A1A1A6]">
            Snapshot
          </label>
          <select
            id="repo-version-select"
            aria-label="Repository version"
            disabled={versionsLoading || versions.length === 0}
            value={selectedVersionId ?? ""}
            onChange={(e) => onSelectVersion(e.target.value)}
            className="rounded-lg border border-white/[0.12] bg-[#0A0A0C] px-3 py-1.5 font-mono text-xs text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none disabled:cursor-not-allowed disabled:opacity-50"
          >
            {versions.length === 0 ? (
              <option value="">No indexed versions</option>
            ) : (
              versions.map((ver, idx) => (
                <option key={ver.id} value={ver.id}>
                  {ver.commitSha.slice(0, 7)} · {ver.indexStatus}
                  {idx === 0 ? " (Latest)" : ""} · {formatTimestamp(ver.indexedAt ?? ver.createdAt)}
                </option>
              ))
            )}
          </select>
        </div>
      </div>

      <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
        <div className="flex flex-col gap-4 border-b border-white/[0.08] px-5 py-4 sm:flex-row sm:items-center sm:justify-between">
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2.5">
              <h2
                id="repo-explorer-heading"
                className="quill-display truncate text-lg text-[#F5F5F7] sm:text-xl"
              >
                {repository.fullName}
              </h2>
              <span className="inline-flex items-center gap-1 rounded-full border border-white/[0.1] bg-white/[0.04] px-2.5 py-0.5 font-mono text-[11px] text-[#A1A1A6]">
                {repository.isPrivate ? (
                  <>
                    <Lock className="h-3 w-3" aria-hidden="true" />
                    Private
                  </>
                ) : (
                  <>
                    <Globe className="h-3 w-3" aria-hidden="true" />
                    Public
                  </>
                )}
              </span>
              <IndexStatusBadge status={activeStatus} />
            </div>

            <div className="mt-1.5 flex flex-wrap items-center gap-x-4 gap-y-1 font-mono text-[11px] text-[#6E6E73]">
              <span>Owner {repository.owner}</span>
              <span className="inline-flex items-center gap-1">
                <GitBranch className="h-3 w-3" aria-hidden="true" />
                {repository.defaultBranch ?? "—"}
              </span>
              {repository.primaryLanguage ? <span>{repository.primaryLanguage}</span> : null}
              <span className="inline-flex items-center gap-1 text-[#A1A1A6]">
                <GitCommitHorizontal className="h-3 w-3" aria-hidden="true" />
                {activeCommit ?? "No commit indexed"}
              </span>
            </div>
          </div>

          <div className="shrink-0 text-left sm:text-right">
            <p className="text-[11px] text-[#6E6E73]">Last Indexed</p>
            <p className="mt-0.5 font-mono text-xs text-[#F5F5F7]">
              {formatTimestamp(activeIndexedAt)}
            </p>
            {selectedVersion?.latestJob ? (
              <p className="mt-0.5 font-mono text-[11px] text-[#6E6E73]">
                Job {selectedVersion.latestJob.jobType} · {selectedVersion.latestJob.status}
              </p>
            ) : null}
          </div>
        </div>

        <div className="grid grid-cols-2 divide-y divide-white/[0.08] sm:grid-cols-5 sm:divide-x sm:divide-y-0">
          <div className="px-5 py-3.5">
            <p className="text-[11px] text-[#6E6E73]">Files</p>
            <p className="mt-1 font-mono text-lg font-medium tabular-nums text-[#F5F5F7]">
              {activeFiles}
              {activeJavaFiles > 0 ? (
                <span className="ml-1.5 text-xs font-normal text-[#A1A1A6]">
                  ({activeJavaFiles} Java)
                </span>
              ) : null}
            </p>
          </div>
          <div className="px-5 py-3.5">
            <p className="text-[11px] text-[#6E6E73]">Symbols</p>
            <p className="mt-1 font-mono text-lg font-medium tabular-nums text-[#F5F5F7]">
              {activeSymbols}
            </p>
          </div>
          <div className="px-5 py-3.5">
            <p className="text-[11px] text-[#6E6E73]">References</p>
            <p className="mt-1 font-mono text-lg font-medium tabular-nums text-[#F5F5F7]">
              {activeRefs}
            </p>
          </div>
          <div className="px-5 py-3.5">
            <p className="text-[11px] text-[#6E6E73]">Dependency Edges</p>
            <p className="mt-1 font-mono text-lg font-medium tabular-nums text-[#F5F5F7]">
              {activeEdges}
            </p>
          </div>
          <div className="px-5 py-3.5">
            <p className="text-[11px] text-[#6E6E73]">Snapshot Status</p>
            <p className="mt-1 font-mono text-sm font-medium text-[#F5F5F7]">
              {selectedVersion
                ? `${versions.length} ${versions.length === 1 ? "version" : "versions"}`
                : "No snapshots"}
            </p>
          </div>
        </div>

        {selectedVersion?.latestJob?.errorMessage ? (
          <div
            role="status"
            className="border-t border-[#FF453A]/20 bg-[#FF453A]/10 px-5 py-3 text-xs text-[#FF453A]"
          >
            Indexing diagnostic: {selectedVersion.latestJob.errorMessage}
          </div>
        ) : null}
      </div>
    </section>
  );
}
