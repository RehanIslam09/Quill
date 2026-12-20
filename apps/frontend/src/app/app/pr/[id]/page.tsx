"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useParams } from "next/navigation";
import {
  AlertCircle,
  ArrowLeft,
  CheckCircle2,
  Clock,
  GitPullRequest,
  Loader2,
  RefreshCw,
} from "lucide-react";
import { AppShell } from "@/components/layout/AppShell";
import { QuillApiError, quillApi } from "@/lib/api/quillClient";
import type { PullRequestDetail, PullRequestDetailLive } from "@/types/quill";

type PrViewState =
  | { kind: "loading" }
  | { kind: "not_found" }
  | { kind: "invalid_id"; message: string }
  | { kind: "error"; message: string }
  | { kind: "live"; data: PullRequestDetailLive }
  | { kind: "demo"; data: PullRequestDetail };

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function JobStatusBadge({ status }: { status: string }) {
  if (status === "COMPLETED") {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-[#30D158]/15 px-2.5 py-0.5 font-mono text-[11px] text-[#30D158]">
        <CheckCircle2 className="h-3 w-3" aria-hidden="true" />
        COMPLETED
      </span>
    );
  }
  if (status === "RUNNING") {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-[#0A84FF]/15 px-2.5 py-0.5 font-mono text-[11px] text-[#0A84FF]">
        <Loader2 className="h-3 w-3 animate-spin" aria-hidden="true" />
        RUNNING
      </span>
    );
  }
  if (status === "FAILED") {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-[#FF453A]/15 px-2.5 py-0.5 font-mono text-[11px] text-[#FF453A]">
        <AlertCircle className="h-3 w-3" aria-hidden="true" />
        FAILED
      </span>
    );
  }
  return (
    <span className="inline-flex items-center gap-1 rounded-full bg-white/[0.06] px-2.5 py-0.5 font-mono text-[11px] text-[#A1A1A6]">
      <Clock className="h-3 w-3" aria-hidden="true" />
      {status}
    </span>
  );
}

export default function PullRequestDetailPage() {
  const params = useParams<{ id: string }>();
  const prId = typeof params?.id === "string" ? params.id : "";
  const isInvalidLiveUuid = quillApi.mode !== "demo" && prId.length > 0 && !UUID_REGEX.test(prId);
  const [state, setState] = useState<PrViewState>({ kind: "loading" });
  const [reloadNonce, setReloadNonce] = useState(0);

  useEffect(() => {
    if (!prId || isInvalidLiveUuid) {
      return;
    }
    let active = true;

    if (quillApi.mode === "demo") {
      quillApi
        .getPullRequestDetail(prId)
        .then((demoData) => {
          if (!active) {
            return;
          }
          setState(demoData ? { kind: "demo", data: demoData } : { kind: "not_found" });
        })
        .catch(() => {
          if (active) {
            setState({ kind: "error", message: "Unable to load demo pull request." });
          }
        });
      return () => {
        active = false;
      };
    }

    quillApi
      .getPullRequestDetailLive(prId)
      .then((liveData) => {
        if (!active) {
          return;
        }
        setState(liveData ? { kind: "live", data: liveData } : { kind: "not_found" });
      })
      .catch((err: unknown) => {
        if (!active) {
          return;
        }
        if (err instanceof QuillApiError) {
          if (err.code === "HTTP_ERROR" && err.status === 400) {
            setState({
              kind: "invalid_id",
              message: err.detail || "Invalid pull request identifier.",
            });
            return;
          }
          setState({
            kind: "error",
            message: err.detail ? `${err.message} (${err.detail})` : err.message,
          });
          return;
        }
        setState({ kind: "error", message: "Unable to retrieve pull request analysis." });
      });

    return () => {
      active = false;
    };
  }, [prId, isInvalidLiveUuid, reloadNonce]);

  const handleRetry = () => {
    setState({ kind: "loading" });
    setReloadNonce((n) => n + 1);
  };

  if (!prId || isInvalidLiveUuid || state.kind === "invalid_id") {
    return (
      <AppShell
        title="Invalid Pull Request ID"
        subtitle={
          state.kind === "invalid_id"
            ? state.message
            : "Live pull request lookups require a persisted UUID."
        }
      >
        <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
          <p className="text-sm font-medium text-[#F5F5F7]">Invalid pull request identifier</p>
          <p className="mt-1 font-mono text-xs text-[#6E6E73]">{prId || "Missing ID"}</p>
          <Link
            href="/app/pr"
            className="mt-5 inline-flex items-center gap-1.5 rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white"
          >
            View Pull Requests
          </Link>
        </div>
      </AppShell>
    );
  }

  if (state.kind === "loading") {
    return (
      <AppShell title="Pull Request Analysis" subtitle="Loading pull request status…">
        <div className="grid gap-5 lg:grid-cols-12">
          <div className="h-56 animate-pulse rounded-2xl border border-white/[0.08] bg-[#0A0A0C] lg:col-span-4" />
          <div className="h-56 animate-pulse rounded-2xl border border-white/[0.08] bg-[#0A0A0C] lg:col-span-8" />
        </div>
      </AppShell>
    );
  }

  if (state.kind === "not_found") {
    return (
      <AppShell title="Pull Request Not Found" subtitle={`No pull request exists with ID ${prId}.`}>
        <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
          <GitPullRequest className="mx-auto h-6 w-6 text-[#6E6E73]" aria-hidden="true" />
          <p className="mt-3 text-sm font-medium text-[#F5F5F7]">Pull request not found</p>
          <p className="mt-1 text-xs text-[#A1A1A6]">
            This pull request has not been ingested via GitHub webhooks or does not exist.
          </p>
          <Link
            href="/app/pr"
            className="mt-5 inline-flex items-center gap-1.5 rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white"
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to Pull Requests
          </Link>
        </div>
      </AppShell>
    );
  }

  if (state.kind === "error") {
    return (
      <AppShell title="Pull Request Analysis" subtitle="Unable to load pull request details.">
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-5 py-4 text-sm"
        >
          <div>
            <p className="font-medium text-[#FF453A]">Could not retrieve pull request</p>
            <p className="mt-0.5 text-xs text-[#A1A1A6]">{state.message}</p>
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
      </AppShell>
    );
  }

  if (state.kind === "demo") {
    const { pullRequest, revision, findings } = state.data;
    return (
      <AppShell
        title={`#${pullRequest.githubPrNumber} ${pullRequest.title}`}
        subtitle={`${pullRequest.repositoryFullName} · ${revision.baseSha} → ${revision.headSha} · Demo Preview`}
      >
        <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-6">
          <h2 className="text-sm font-semibold text-[#F5F5F7]">Demo Findings ({findings.length})</h2>
          <ul className="mt-4 divide-y divide-white/[0.06]">
            {findings.map((f) => (
              <li key={f.id} className="py-3">
                <p className="text-sm font-medium text-[#F5F5F7]">{f.title}</p>
                <p className="mt-0.5 font-mono text-xs text-[#6E6E73]">
                  {f.filePath}:{f.startLine}-{f.endLine}
                </p>
                <p className="mt-1 text-xs text-[#A1A1A6]">{f.explanation}</p>
              </li>
            ))}
          </ul>
        </div>
      </AppShell>
    );
  }

  const { pullRequest, revision, analysisJob, repositorySnapshot, findings } = state.data;

  return (
    <AppShell
      title={`#${pullRequest.githubPrNumber} ${pullRequest.title}`}
      subtitle={`${pullRequest.repositoryFullName} · ${pullRequest.baseBranch} ← ${pullRequest.headBranch} · Author ${pullRequest.author}`}
    >
      <div className="grid gap-5 lg:grid-cols-12">
        <section className="space-y-4 rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-5 lg:col-span-4">
          <div className="flex items-center justify-between">
            <h2 className="text-xs font-semibold uppercase tracking-wider text-[#6E6E73]">
              Analysis Status
            </h2>
            {analysisJob ? (
              <JobStatusBadge status={analysisJob.status} />
            ) : (
              <JobStatusBadge status="NOT_RUN" />
            )}
          </div>

          {revision ? (
            <dl className="space-y-2 border-t border-white/[0.06] pt-3 text-xs">
              <div className="flex justify-between">
                <dt className="text-[#6E6E73]">Revision</dt>
                <dd className="font-mono text-[#F5F5F7]">#{revision.revisionNumber}</dd>
              </div>
              <div className="flex justify-between">
                <dt className="text-[#6E6E73]">Base SHA</dt>
                <dd className="font-mono text-[#F5F5F7]">{revision.baseSha.slice(0, 7)}</dd>
              </div>
              <div className="flex justify-between">
                <dt className="text-[#6E6E73]">Head SHA</dt>
                <dd className="font-mono text-[#F5F5F7]">{revision.headSha.slice(0, 7)}</dd>
              </div>
            </dl>
          ) : (
            <p className="text-xs text-[#A1A1A6]">No PR revision snapshot recorded yet.</p>
          )}

          {analysisJob?.status === "FAILED" ? (
            <div className="rounded-xl border border-[#FF453A]/25 bg-[#FF453A]/10 p-3 text-xs text-[#FF453A]">
              {analysisJob.errorMessage || "Analysis job failed."}
            </div>
          ) : null}

          {repositorySnapshot ? (
            <div className="border-t border-white/[0.06] pt-3">
              <p className="text-xs font-medium text-[#F5F5F7]">Snapshot Intelligence</p>
              <p className="mt-1 font-mono text-xs tabular-nums text-[#A1A1A6]">
                {repositorySnapshot.fileCount} files · {repositorySnapshot.symbolCount} symbols ·{" "}
                {repositorySnapshot.resolvedReferenceCount}/{repositorySnapshot.referenceCount} resolved refs
              </p>
            </div>
          ) : null}
        </section>

        <section className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-5 lg:col-span-8">
          <h2 className="text-xs font-semibold uppercase tracking-wider text-[#6E6E73]">
            Review Findings ({findings.length})
          </h2>
          {!analysisJob ? (
            <p className="mt-4 text-xs text-[#A1A1A6]">
              No analysis job has been scheduled for this revision yet.
            </p>
          ) : analysisJob.status === "PENDING" || analysisJob.status === "RUNNING" ? (
            <p className="mt-4 text-xs text-[#A1A1A6]">
              Analysis job is currently {analysisJob.status.toLowerCase()} (attempt{" "}
              {analysisJob.attemptCount} of {analysisJob.maxAttempts}). Refresh to check progress.
            </p>
          ) : findings.length === 0 ? (
            <p className="mt-4 text-xs text-[#A1A1A6]">
              No review findings have been persisted for this revision.
            </p>
          ) : (
            <ul className="mt-4 divide-y divide-white/[0.06]">
              {findings.map((f) => (
                <li key={f.id} className="py-3">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-sm font-medium text-[#F5F5F7]">{f.title}</span>
                    <span className="font-mono text-[11px] text-[#6E6E73]">{f.severity}</span>
                  </div>
                  <p className="mt-0.5 font-mono text-xs text-[#6E6E73]">
                    {f.filePath}:{f.startLine}-{f.endLine}
                  </p>
                  <p className="mt-1 text-xs text-[#A1A1A6]">{f.explanation}</p>
                </li>
              ))}
            </ul>
          )}
        </section>
      </div>
    </AppShell>
  );
}
