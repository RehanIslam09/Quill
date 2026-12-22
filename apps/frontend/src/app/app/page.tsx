"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { ArrowUpRight, GitCommitHorizontal, GitPullRequest, RefreshCw } from "lucide-react";
import { AppShell } from "@/components/layout/AppShell";
import { QuillApiError, quillApi } from "@/lib/api/quillClient";
import { cn } from "@/lib/utils/cn";
import type { IndexStatus, PullRequestSummary, RepositorySummary } from "@/types/quill";

const STATUS_STYLE: Record<IndexStatus, string> = {
  READY: "bg-[#30D158]/15 text-[#30D158]",
  INDEXING: "bg-[#0A84FF]/15 text-[#0A84FF]",
  PARTIAL: "bg-[#FFD60A]/15 text-[#FFD60A]",
  FAILED: "bg-[#FF453A]/15 text-[#FF453A]",
  PENDING: "bg-white/[0.06] text-[#A1A1A6]",
};

function shortSha(sha: string | null): string {
  return sha ? sha.slice(0, 7) : "—";
}

export default function DashboardPage() {
  const [repositories, setRepositories] = useState<RepositorySummary[]>([]);
  const [pullRequests, setPullRequests] = useState<PullRequestSummary[]>([]);
  const [totalRepositories, setTotalRepositories] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  useEffect(() => {
    let active = true;
    Promise.all([
      quillApi.listRepositoriesPage({ page: 0, size: 12 }),
      quillApi.listPullRequestsPage({ page: 0, size: 6 }),
    ])
      .then(([repoPage, prPage]) => {
        if (!active) {
          return;
        }
        setRepositories(repoPage.items);
        setTotalRepositories(repoPage.totalItems);
        setPullRequests(prPage.items);
        setError(null);
      })
      .catch((err: unknown) => {
        if (!active) {
          return;
        }
        if (err instanceof QuillApiError) {
          setError(err.detail ? `${err.message} (${err.detail})` : err.message);
        } else {
          setError("Unable to load workspace overview.");
        }
        setRepositories([]);
        setPullRequests([]);
        setTotalRepositories(null);
      })
      .finally(() => {
        if (active) {
          setLoading(false);
        }
      });
    return () => {
      active = false;
    };
  }, [reloadNonce]);

  const handleRetry = () => {
    setLoading(true);
    setError(null);
    setReloadNonce((n) => n + 1);
  };

  const indexedCount = repositories.filter((r) => r.latestIndexStatus === "READY").length;
  const indexingCount = repositories.filter(
    (r) => r.latestIndexStatus === "INDEXING" || r.latestIndexStatus === "PENDING"
  ).length;
  const attentionCount = repositories.filter(
    (r) => r.latestIndexStatus === "FAILED" || r.latestIndexStatus === "PARTIAL"
  ).length;

  return (
    <AppShell
      title="Workspace Overview"
      subtitle="Connected repositories, latest snapshot intelligence, and pull request analyses."
    >
      {error ? (
        <div
          role="alert"
          className="mb-6 flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-5 py-4 text-sm text-[#F5F5F7]"
        >
          <div>
            <p className="font-medium text-[#FF453A]">Workspace data unavailable</p>
            <p className="mt-0.5 text-xs text-[#A1A1A6]">{error}</p>
          </div>
          <button
            type="button"
            onClick={handleRetry}
            className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.12] bg-white/[0.06] px-3.5 py-1.5 text-xs font-medium text-[#F5F5F7] transition-colors hover:bg-white/[0.1]"
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            Retry
          </button>
        </div>
      ) : null}

      {!error ? (
        <section
          aria-label="Repository summary"
          className="mb-8 grid grid-cols-2 divide-y divide-white/[0.08] rounded-2xl border border-white/[0.08] bg-[#0A0A0C] sm:grid-cols-4 sm:divide-x sm:divide-y-0"
        >
          {[
            { label: "Connected", value: loading || totalRepositories === null ? "—" : totalRepositories },
            { label: "Indexed", value: loading ? "—" : indexedCount },
            { label: "Indexing", value: loading ? "—" : indexingCount },
            { label: "Needs attention", value: loading ? "—" : attentionCount },
          ].map((stat) => (
            <div key={stat.label} className="px-5 py-4">
              <p className="text-xs text-[#6E6E73]">{stat.label}</p>
              <p className="mt-1 font-mono text-2xl font-medium tabular-nums text-[#F5F5F7]">
                {stat.value}
              </p>
            </div>
          ))}
        </section>
      ) : null}

      <section aria-labelledby="repos-heading" className="mb-10">
        <div className="mb-3 flex items-center justify-between">
          <h2 id="repos-heading" className="text-sm font-medium text-[#A1A1A6]">
            Repositories
          </h2>
          <Link
            href="/app/repositories"
            className="text-xs font-medium text-[#0A84FF] hover:underline"
          >
            View all repositories
          </Link>
        </div>

        {loading ? (
          <div className="divide-y divide-white/[0.08] rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
            {[1, 2, 3].map((i) => (
              <div key={i} className="flex items-center justify-between px-5 py-4">
                <div className="space-y-2">
                  <div className="h-4 w-44 animate-pulse rounded bg-white/[0.06]" />
                  <div className="h-3 w-28 animate-pulse rounded bg-white/[0.04]" />
                </div>
                <div className="h-5 w-20 animate-pulse rounded-full bg-white/[0.05]" />
              </div>
            ))}
          </div>
        ) : !error && repositories.length === 0 ? (
          <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
            <p className="text-sm font-medium text-[#F5F5F7]">No repositories connected yet</p>
            <p className="mt-1 text-xs text-[#A1A1A6]">
              Connect a GitHub App installation to index files, symbols, and references.
            </p>
            <Link
              href="/connect"
              className="mt-5 inline-flex items-center rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white transition-opacity hover:opacity-90"
            >
              Connect GitHub
            </Link>
          </div>
        ) : !error ? (
          <div className="divide-y divide-white/[0.08] rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
            {repositories.map((repo) => {
              const status = repo.latestIndexStatus;
              return (
                <div
                  key={repo.id}
                  className="flex flex-col gap-3 px-5 py-4 transition-colors hover:bg-white/[0.02] sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="min-w-0">
                    <div className="flex items-center gap-2.5">
                      <span className="truncate text-sm font-medium text-[#F5F5F7]">
                        {repo.fullName}
                      </span>
                      {repo.primaryLanguage ? (
                        <span className="font-mono text-[11px] text-[#6E6E73]">
                          {repo.primaryLanguage}
                        </span>
                      ) : null}
                    </div>
                    <div className="mt-1 flex flex-wrap items-center gap-x-4 gap-y-1 font-mono text-[11px] text-[#6E6E73]">
                      <span>Branch {repo.defaultBranch}</span>
                      <span className="inline-flex items-center gap-1">
                        <GitCommitHorizontal className="h-3 w-3" aria-hidden="true" />
                        {shortSha(repo.latestCommitSha)}
                      </span>
                      {repo.latestVersionId ? (
                        <span className="tabular-nums text-[#A1A1A6]">
                          {repo.fileCount} files · {repo.symbolCount} symbols · {repo.referenceCount} refs
                        </span>
                      ) : (
                        <span>Not yet indexed</span>
                      )}
                    </div>
                  </div>

                  <div className="flex items-center gap-3 self-start sm:self-center">
                    <span
                      className={cn(
                        "rounded-full px-2.5 py-0.5 font-mono text-[11px]",
                        status ? STATUS_STYLE[status] : "bg-white/[0.06] text-[#6E6E73]"
                      )}
                    >
                      {status ?? "UNINDEXED"}
                    </span>
                    <Link
                      href={`/app/repositories/${repo.id}`}
                      aria-label={`Open ${repo.fullName} explorer`}
                      className="text-[#6E6E73] transition-colors hover:text-[#F5F5F7]"
                    >
                      <ArrowUpRight className="h-4 w-4" aria-hidden="true" />
                    </Link>
                  </div>
                </div>
              );
            })}
          </div>
        ) : null}
      </section>

      {!error ? (
        <section aria-labelledby="prs-heading">
          <div className="mb-3 flex items-center justify-between">
            <h2 id="prs-heading" className="text-sm font-medium text-[#A1A1A6]">
              Recent Pull Requests
            </h2>
            <Link href="/app/pr" className="text-xs font-medium text-[#0A84FF] hover:underline">
              View all pull requests
            </Link>
          </div>
          {loading ? (
            <div className="h-24 animate-pulse rounded-2xl border border-white/[0.08] bg-[#0A0A0C]" />
          ) : pullRequests.length === 0 ? (
            <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] px-5 py-6 text-xs text-[#6E6E73]">
              No pull request webhooks received yet. Once a connected repository opens or updates a PR,
              its analysis status will appear here.
            </div>
          ) : (
            <div className="divide-y divide-white/[0.08] rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
              {pullRequests.map((pr) => (
                <Link
                  key={pr.id}
                  href={`/app/pr/${pr.id}`}
                  className="flex items-center justify-between gap-4 px-5 py-3.5 transition-colors hover:bg-white/[0.02]"
                >
                  <div className="min-w-0">
                    <div className="flex items-center gap-2">
                      <GitPullRequest className="h-3.5 w-3.5 text-[#0A84FF]" aria-hidden="true" />
                      <span className="font-mono text-xs text-[#6E6E73]">#{pr.githubPrNumber}</span>
                      <span className="truncate text-sm font-medium text-[#F5F5F7]">{pr.title}</span>
                    </div>
                    <p className="mt-0.5 font-mono text-[11px] text-[#6E6E73]">
                      {pr.repositoryFullName} · {pr.baseBranch} ← {pr.headBranch}
                    </p>
                  </div>
                  <span className="shrink-0 rounded-full bg-white/[0.06] px-2.5 py-0.5 font-mono text-[11px] text-[#F5F5F7]">
                    {pr.latestAnalysisStatus ?? pr.state}
                  </span>
                </Link>
              ))}
            </div>
          )}
        </section>
      ) : null}
    </AppShell>
  );
}
