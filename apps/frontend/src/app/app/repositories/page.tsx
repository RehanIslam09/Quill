"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { ChevronLeft, ChevronRight, RefreshCw, Search } from "lucide-react";
import { AppShell } from "@/components/layout/AppShell";
import { QuillApiError, quillApi } from "@/lib/api/quillClient";
import { cn } from "@/lib/utils/cn";
import type { IndexStatus, RepositorySummary } from "@/types/quill";

const PAGE_SIZE = 10;

const STATUS_STYLE: Record<IndexStatus, string> = {
  READY: "bg-[#30D158]/15 text-[#30D158]",
  INDEXING: "bg-[#0A84FF]/15 text-[#0A84FF]",
  PARTIAL: "bg-[#FFD60A]/15 text-[#FFD60A]",
  FAILED: "bg-[#FF453A]/15 text-[#FF453A]",
  PENDING: "bg-white/[0.06] text-[#A1A1A6]",
};

function formatDate(iso: string | null): string {
  if (!iso) {
    return "—";
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return "—";
  }
  return date.toLocaleString(undefined, {
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
  });
}

function ResolutionBar({ repo }: { repo: RepositorySummary }) {
  const total = repo.referenceCount;
  if (!repo.latestVersionId || total === 0) {
    return <span className="font-mono text-[11px] text-[#6E6E73]">—</span>;
  }

  const resolvedPct = (repo.resolvedReferenceCount / total) * 100;
  const externalPct = (repo.externalReferenceCount / total) * 100;
  const ambiguousPct = (repo.ambiguousReferenceCount / total) * 100;
  const unresolvedPct =
    ((repo.unresolvedReferenceCount + repo.unsupportedReferenceCount) / total) * 100;

  return (
    <div className="min-w-[140px] space-y-1">
      <div className="flex items-baseline justify-between gap-2 font-mono text-xs tabular-nums text-[#F5F5F7]">
        <span>{total}</span>
        <span className="text-[11px] text-[#A1A1A6]">
          {repo.resolvedReferenceCount} resolved
          {repo.ambiguousReferenceCount > 0 ? ` · ${repo.ambiguousReferenceCount} ambig` : ""}
        </span>
      </div>
      <div
        className="flex h-1.5 w-full overflow-hidden rounded-full bg-white/[0.06]"
        aria-label={`References: ${repo.resolvedReferenceCount} resolved, ${repo.externalReferenceCount} external, ${repo.ambiguousReferenceCount} ambiguous, ${repo.unresolvedReferenceCount} unresolved`}
      >
        {resolvedPct > 0 ? (
          <div className="bg-[#30D158]" style={{ width: `${resolvedPct}%` }} />
        ) : null}
        {externalPct > 0 ? (
          <div className="bg-[#0A84FF]/80" style={{ width: `${externalPct}%` }} />
        ) : null}
        {ambiguousPct > 0 ? (
          <div className="bg-[#FFD60A]" style={{ width: `${ambiguousPct}%` }} />
        ) : null}
        {unresolvedPct > 0 ? (
          <div className="bg-[#6E6E73]" style={{ width: `${unresolvedPct}%` }} />
        ) : null}
      </div>
    </div>
  );
}

export default function RepositoriesPage() {
  const [repositories, setRepositories] = useState<RepositorySummary[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [totalItems, setTotalItems] = useState(0);
  const [searchInput, setSearchInput] = useState("");
  const [query, setQuery] = useState("");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  useEffect(() => {
    let active = true;
    quillApi
      .listRepositoriesPage({
        page,
        size: PAGE_SIZE,
        q: query,
      })
      .then((response) => {
        if (!active) {
          return;
        }
        setRepositories(response.items);
        setPage(response.page);
        setTotalPages(response.totalPages);
        setTotalItems(response.totalItems);
        setError(null);
      })
      .catch((err: unknown) => {
        if (!active) {
          return;
        }
        if (err instanceof QuillApiError) {
          setError(err.detail ? `${err.message} (${err.detail})` : err.message);
        } else {
          setError("Unable to load repositories.");
        }
        setRepositories([]);
      })
      .finally(() => {
        if (active) {
          setLoading(false);
        }
      });
    return () => {
      active = false;
    };
  }, [page, query, reloadNonce]);

  const handleSearchSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    setError(null);
    setPage(0);
    setQuery(searchInput.trim());
  };

  const handleRetry = () => {
    setLoading(true);
    setError(null);
    setReloadNonce((n) => n + 1);
  };

  return (
    <AppShell
      title="Repositories"
      subtitle="Connected codebases, latest snapshot status, and persisted code intelligence counts."
    >
      <div className="mb-6 flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <form onSubmit={handleSearchSubmit} className="relative w-full max-w-sm">
          <Search
            className="pointer-events-none absolute top-1/2 left-3.5 h-3.5 w-3.5 -translate-y-1/2 text-[#6E6E73]"
            aria-hidden="true"
          />
          <input
            type="search"
            value={searchInput}
            onChange={(e) => {
              const next = e.target.value;
              setSearchInput(next);
              if (next === "" && query !== "") {
                setLoading(true);
                setError(null);
                setPage(0);
                setQuery("");
              }
            }}
            placeholder="Search by repository or owner..."
            aria-label="Search repositories"
            className="w-full rounded-full border border-white/[0.1] bg-[#0A0A0C] py-2 pr-4 pl-9 text-xs text-[#F5F5F7] placeholder:text-[#6E6E73] focus:border-[#0A84FF] focus:outline-none"
          />
        </form>

        <Link
          href="/connect"
          className="inline-flex items-center justify-center rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white transition-opacity hover:opacity-90"
        >
          Connect repository
        </Link>
      </div>

      {error ? (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-5 py-4 text-sm"
        >
          <div>
            <p className="font-medium text-[#FF453A]">Could not load repositories</p>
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
      ) : loading ? (
        <div className="divide-y divide-white/[0.08] rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
          {[1, 2, 3, 4].map((row) => (
            <div key={row} className="grid grid-cols-6 gap-4 px-5 py-4">
              <div className="col-span-2 h-4 animate-pulse rounded bg-white/[0.06]" />
              <div className="h-4 animate-pulse rounded bg-white/[0.05]" />
              <div className="h-4 animate-pulse rounded bg-white/[0.05]" />
              <div className="h-4 animate-pulse rounded bg-white/[0.05]" />
              <div className="h-4 animate-pulse rounded bg-white/[0.05]" />
            </div>
          ))}
        </div>
      ) : repositories.length === 0 ? (
        <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
          <p className="text-sm font-medium text-[#F5F5F7]">
            {query ? `No repositories matching "${query}"` : "No repositories connected yet"}
          </p>
          <p className="mt-1 text-xs text-[#A1A1A6]">
            {query
              ? "Try a different repository name or clear the search filter."
              : "Connect a GitHub repository to index files, symbols, and dependency references."}
          </p>
          {!query ? (
            <Link
              href="/connect"
              className="mt-5 inline-flex items-center rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white transition-opacity hover:opacity-90"
            >
              Connect repository
            </Link>
          ) : null}
        </div>
      ) : (
        <>
          <div className="overflow-x-auto rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
            <table className="w-full border-collapse text-left">
              <thead>
                <tr className="border-b border-white/[0.08] text-[11px] font-medium uppercase tracking-wider text-[#6E6E73]">
                  <th className="px-5 py-3">Repository</th>
                  <th className="px-4 py-3">Commit</th>
                  <th className="px-4 py-3">Status</th>
                  <th className="px-4 py-3 text-right">Files</th>
                  <th className="px-4 py-3 text-right">Symbols</th>
                  <th className="px-4 py-3">References</th>
                  <th className="px-5 py-3 text-right">Last Indexed</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-white/[0.06] text-xs">
                {repositories.map((repo) => {
                  const status = repo.latestIndexStatus;
                  return (
                    <tr key={repo.id} className="transition-colors hover:bg-white/[0.02]">
                      <td className="px-5 py-3.5">
                        <Link
                          href={`/app/repositories/${repo.id}`}
                          className="group inline-flex flex-col focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
                        >
                          <span className="font-medium text-[#F5F5F7] transition-colors group-hover:text-[#0A84FF]">
                            {repo.fullName}
                          </span>
                          <span className="mt-0.5 font-mono text-[11px] text-[#6E6E73]">
                            {repo.defaultBranch}
                            {repo.primaryLanguage ? ` · ${repo.primaryLanguage}` : ""}
                          </span>
                        </Link>
                      </td>
                      <td className="px-4 py-3.5 font-mono text-[11px] text-[#A1A1A6]">
                        {repo.latestCommitSha ? repo.latestCommitSha.slice(0, 7) : "—"}
                      </td>
                      <td className="px-4 py-3.5">
                        <span
                          className={cn(
                            "inline-block rounded-full px-2.5 py-0.5 font-mono text-[11px]",
                            status ? STATUS_STYLE[status] : "bg-white/[0.06] text-[#6E6E73]"
                          )}
                        >
                          {status ?? "UNINDEXED"}
                        </span>
                      </td>
                      <td className="px-4 py-3.5 text-right font-mono tabular-nums text-[#F5F5F7]">
                        {repo.latestVersionId ? (
                          <div>
                            <span>{repo.fileCount}</span>
                            {repo.javaFileCount > 0 ? (
                              <span className="ml-1 text-[11px] text-[#6E6E73]">
                                ({repo.javaFileCount} Java)
                              </span>
                            ) : null}
                          </div>
                        ) : (
                          <span className="text-[#6E6E73]">—</span>
                        )}
                      </td>
                      <td className="px-4 py-3.5 text-right font-mono tabular-nums text-[#F5F5F7]">
                        {repo.latestVersionId ? repo.symbolCount : "—"}
                      </td>
                      <td className="px-4 py-3.5">
                        <ResolutionBar repo={repo} />
                      </td>
                      <td className="px-5 py-3.5 text-right font-mono text-[11px] text-[#A1A1A6]">
                        {formatDate(repo.lastIndexedAt)}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>

          <div className="mt-4 flex items-center justify-between text-xs text-[#A1A1A6]">
            <span className="font-mono text-[11px] tabular-nums">
              {totalItems} {totalItems === 1 ? "repository" : "repositories"}
              {totalPages > 1 ? ` · Page ${page + 1} of ${totalPages}` : ""}
            </span>
            {totalPages > 1 ? (
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={page <= 0}
                  onClick={() => {
                    setLoading(true);
                    setError(null);
                    setPage((p) => Math.max(0, p - 1));
                  }}
                  className="inline-flex items-center gap-1 rounded-full border border-white/[0.1] px-3 py-1.5 text-xs text-[#F5F5F7] transition-colors hover:bg-white/[0.05] disabled:cursor-not-allowed disabled:opacity-40"
                >
                  <ChevronLeft className="h-3.5 w-3.5" aria-hidden="true" />
                  Previous
                </button>
                <button
                  type="button"
                  disabled={page + 1 >= totalPages}
                  onClick={() => {
                    setLoading(true);
                    setError(null);
                    setPage((p) => p + 1);
                  }}
                  className="inline-flex items-center gap-1 rounded-full border border-white/[0.1] px-3 py-1.5 text-xs text-[#F5F5F7] transition-colors hover:bg-white/[0.05] disabled:cursor-not-allowed disabled:opacity-40"
                >
                  Next
                  <ChevronRight className="h-3.5 w-3.5" aria-hidden="true" />
                </button>
              </div>
            ) : null}
          </div>
        </>
      )}
    </AppShell>
  );
}
