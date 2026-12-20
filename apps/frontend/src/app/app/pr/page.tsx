"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { GitPullRequest, RefreshCw } from "lucide-react";
import { AppShell } from "@/components/layout/AppShell";
import { QuillApiError, quillApi } from "@/lib/api/quillClient";
import type { PullRequestSummary } from "@/types/quill";

export default function PullRequestsIndexPage() {
  const [pullRequests, setPullRequests] = useState<PullRequestSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  useEffect(() => {
    let active = true;
    quillApi
      .listPullRequestsPage({ page: 0, size: 20 })
      .then((res) => {
        if (!active) {
          return;
        }
        setPullRequests(res.items);
        setError(null);
      })
      .catch((err: unknown) => {
        if (!active) {
          return;
        }
        if (err instanceof QuillApiError) {
          setError(err.detail ? `${err.message} (${err.detail})` : err.message);
        } else {
          setError("Unable to load pull requests.");
        }
        setPullRequests([]);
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

  return (
    <AppShell
      title="Pull Requests"
      subtitle="Ingested GitHub pull requests and their revision analysis status."
    >
      {error ? (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-5 py-4 text-sm"
        >
          <div>
            <p className="font-medium text-[#FF453A]">Could not load pull requests</p>
            <p className="mt-0.5 text-xs text-[#A1A1A6]">{error}</p>
          </div>
          <button
            type="button"
            onClick={handleRetry}
            className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.12] bg-white/[0.06] px-3.5 py-1.5 text-xs font-medium text-[#F5F5F7] hover:bg-white/[0.1]"
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            Retry
          </button>
        </div>
      ) : loading ? (
        <div className="divide-y divide-white/[0.08] rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
          {[1, 2, 3].map((i) => (
            <div key={i} className="h-16 animate-pulse px-5 py-4" />
          ))}
        </div>
      ) : pullRequests.length === 0 ? (
        <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
          <GitPullRequest className="mx-auto h-6 w-6 text-[#6E6E73]" aria-hidden="true" />
          <p className="mt-3 text-sm font-medium text-[#F5F5F7]">No pull requests ingested yet</p>
          <p className="mt-1 text-xs text-[#A1A1A6]">
            Connect a repository via GitHub App webhooks and open or synchronize a pull request to
            trigger analysis.
          </p>
          <Link
            href="/connect"
            className="mt-5 inline-flex items-center rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white"
          >
            Connect GitHub
          </Link>
        </div>
      ) : (
        <div className="divide-y divide-white/[0.08] rounded-2xl border border-white/[0.08] bg-[#0A0A0C]">
          {pullRequests.map((pr) => (
            <Link
              key={pr.id}
              href={`/app/pr/${pr.id}`}
              className="flex items-center justify-between gap-4 px-5 py-4 transition-colors hover:bg-white/[0.02]"
            >
              <div className="min-w-0">
                <div className="flex items-center gap-2">
                  <GitPullRequest className="h-3.5 w-3.5 text-[#0A84FF]" aria-hidden="true" />
                  <span className="font-mono text-xs text-[#6E6E73]">#{pr.githubPrNumber}</span>
                  <span className="truncate text-sm font-medium text-[#F5F5F7]">{pr.title}</span>
                </div>
                <p className="mt-1 font-mono text-[11px] text-[#6E6E73]">
                  {pr.repositoryFullName} · {pr.baseBranch} ← {pr.headBranch} · Author {pr.author}
                </p>
              </div>
              <span className="shrink-0 rounded-full bg-white/[0.06] px-2.5 py-0.5 font-mono text-[11px] text-[#F5F5F7]">
                {pr.latestAnalysisStatus ?? pr.state}
              </span>
            </Link>
          ))}
        </div>
      )}
    </AppShell>
  );
}
