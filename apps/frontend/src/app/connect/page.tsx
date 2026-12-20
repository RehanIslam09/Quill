"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { AlertCircle, CheckCircle2, ExternalLink, RefreshCw, Shield } from "lucide-react";
import { AppShell } from "@/components/layout/AppShell";
import { QuillApiError, quillApi } from "@/lib/api/quillClient";
import type {
  GitHubAvailableRepo,
  GitHubSelectRepositoriesResult,
  GitHubStatus,
} from "@/types/quill";

export default function ConnectPage() {
  const [status, setStatus] = useState<GitHubStatus | null>(null);
  const [selectedInstallationId, setSelectedInstallationId] = useState<number | null>(null);
  const [availableRepos, setAvailableRepos] = useState<GitHubAvailableRepo[]>([]);
  const [selectedRepoIds, setSelectedRepoIds] = useState<number[]>([]);
  const [loadingStatus, setLoadingStatus] = useState(true);
  const [loadingRepos, setLoadingRepos] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<GitHubSelectRepositoriesResult | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  useEffect(() => {
    let active = true;
    quillApi
      .getGitHubStatus()
      .then((s) => {
        if (!active) {
          return;
        }
        setStatus(s);
        setError(null);

        if (typeof window !== "undefined") {
          const rawParam = new URLSearchParams(window.location.search).get("installation_id");
          const parsed = rawParam ? Number(rawParam) : NaN;
          if (Number.isInteger(parsed) && parsed > 0) {
            setSelectedInstallationId(parsed);
            return;
          }
        }
        if (s.installations.length > 0) {
          setSelectedInstallationId(s.installations[0].githubInstallationId);
        }
      })
      .catch((err: unknown) => {
        if (!active) {
          return;
        }
        if (err instanceof QuillApiError) {
          setError(err.detail ? `${err.message} (${err.detail})` : err.message);
        } else {
          setError("Unable to check GitHub App status.");
        }
      })
      .finally(() => {
        if (active) {
          setLoadingStatus(false);
        }
      });

    return () => {
      active = false;
    };
  }, [reloadNonce]);

  useEffect(() => {
    if (!status?.configured || selectedInstallationId === null) {
      return;
    }
    let active = true;
    quillApi
      .listInstallationRepositories(selectedInstallationId)
      .then((repos) => {
        if (!active) {
          return;
        }
        setAvailableRepos(repos);
        setSelectedRepoIds(repos.filter((r) => r.connected).map((r) => r.githubRepoId));
      })
      .catch((err: unknown) => {
        if (!active) {
          return;
        }
        if (err instanceof QuillApiError) {
          setError(err.detail ? `${err.message} (${err.detail})` : err.message);
        } else {
          setError("Unable to load repositories for GitHub installation.");
        }
      })
      .finally(() => {
        if (active) {
          setLoadingRepos(false);
        }
      });
    return () => {
      active = false;
    };
  }, [status?.configured, selectedInstallationId]);

  const handleRetry = () => {
    setLoadingStatus(true);
    setError(null);
    setReloadNonce((n) => n + 1);
  };

  const handleStartInstall = async () => {
    setError(null);
    try {
      const installUrl = await quillApi.getGitHubInstallUrl();
      window.location.assign(installUrl);
    } catch (err: unknown) {
      if (err instanceof QuillApiError) {
        setError(err.detail ? `${err.message} (${err.detail})` : err.message);
      } else {
        setError("Unable to start GitHub App installation.");
      }
    }
  };

  const toggleRepo = (repoId: number) => {
    setSelectedRepoIds((prev) =>
      prev.includes(repoId) ? prev.filter((id) => id !== repoId) : [...prev, repoId]
    );
  };

  const handleSelectRepositories = async () => {
    if (selectedInstallationId === null || selectedRepoIds.length === 0) {
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const res = await quillApi.selectInstallationRepositories(
        selectedInstallationId,
        selectedRepoIds
      );
      setResult(res);
    } catch (err: unknown) {
      if (err instanceof QuillApiError) {
        setError(err.detail ? `${err.message} (${err.detail})` : err.message);
      } else {
        setError("Unable to persist selected repositories.");
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <AppShell
      title="Connect GitHub"
      subtitle="Install the Quill GitHub App and select repositories to index."
    >
      <div className="mx-auto max-w-2xl space-y-5">
        {error ? (
          <div
            role="alert"
            className="flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-5 py-4 text-sm"
          >
            <div>
              <p className="font-medium text-[#FF453A]">GitHub connection error</p>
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

        {loadingStatus ? (
          <div className="space-y-3 rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-6">
            <div className="h-4 w-48 animate-pulse rounded bg-white/[0.06]" />
            <div className="h-3 w-72 animate-pulse rounded bg-white/[0.04]" />
            <div className="h-24 animate-pulse rounded-xl bg-white/[0.04]" />
          </div>
        ) : status && !status.configured ? (
          <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-6 sm:p-8">
            <div className="flex items-start gap-3">
              <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-[#FFD60A]" aria-hidden="true" />
              <div>
                <h2 className="text-base font-semibold text-[#F5F5F7]">
                  GitHub App configuration required
                </h2>
                <p className="mt-1 text-xs leading-relaxed text-[#A1A1A6]">
                  The backend cannot initiate real GitHub App installations because the required
                  GitHub App credentials are not configured in this environment.
                </p>
              </div>
            </div>

            <div className="mt-5 rounded-xl border border-white/[0.08] bg-black/50 p-4">
              <p className="text-xs font-medium text-[#F5F5F7]">Missing environment variables</p>
              <ul className="mt-2 space-y-1 font-mono text-xs text-[#A1A1A6]">
                {status.missingConfiguration.map((key) => (
                  <li key={key}>• {key}</li>
                ))}
              </ul>
            </div>

            <p className="mt-4 text-xs text-[#6E6E73]">
              Configure these variables in <code className="font-mono text-[#F5F5F7]">.env</code>{" "}
              (see <code className="font-mono text-[#F5F5F7]">.env.example</code>) and restart the
              Spring Boot backend to enable live GitHub App installation.
            </p>
          </div>
        ) : status ? (
          <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-6 sm:p-8">
            <div className="flex flex-wrap items-center justify-between gap-4 border-b border-white/[0.08] pb-5">
              <div>
                <div className="flex items-center gap-2 text-sm font-semibold text-[#F5F5F7]">
                  <Shield className="h-4 w-4 text-[#0A84FF]" aria-hidden="true" />
                  <span>GitHub App: {status.appSlug}</span>
                </div>
                <p className="mt-1 text-xs text-[#A1A1A6]">
                  Authorize read-only contents and pull request access for your repositories.
                </p>
              </div>
              <button
                type="button"
                onClick={handleStartInstall}
                className="inline-flex items-center gap-1.5 rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white transition-opacity hover:opacity-90"
              >
                <span>Install on GitHub</span>
                <ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </div>

            {status.installations.length > 0 ? (
              <div className="mt-5">
                <p className="text-xs font-medium text-[#A1A1A6]">Active Installations</p>
                <div className="mt-2 flex flex-wrap gap-2">
                  {status.installations.map((inst) => (
                    <button
                      key={inst.id}
                      type="button"
                      onClick={() => {
                        setLoadingRepos(true);
                        setResult(null);
                        setSelectedInstallationId(inst.githubInstallationId);
                      }}
                      className={`rounded-full border px-3.5 py-1.5 text-xs font-medium transition-colors ${
                        selectedInstallationId === inst.githubInstallationId
                          ? "border-[#0A84FF] bg-[#0A84FF]/15 text-[#0A84FF]"
                          : "border-white/[0.1] bg-white/[0.04] text-[#F5F5F7] hover:bg-white/[0.08]"
                      }`}
                    >
                      {inst.accountLogin} ({inst.accountType.toLowerCase()})
                    </button>
                  ))}
                </div>
              </div>
            ) : (
              <p className="mt-5 text-xs text-[#6E6E73]">
                No GitHub App installations recorded yet. Click{" "}
                <strong className="text-[#F5F5F7]">Install on GitHub</strong> above to authorize an
                organization or account.
              </p>
            )}

            {selectedInstallationId !== null ? (
              <div className="mt-6 border-t border-white/[0.08] pt-5">
                {loadingRepos ? (
                  <div className="space-y-2">
                    <div className="h-10 animate-pulse rounded-xl bg-white/[0.05]" />
                    <div className="h-10 animate-pulse rounded-xl bg-white/[0.05]" />
                  </div>
                ) : availableRepos.length === 0 ? (
                  <p className="text-xs text-[#6E6E73]">
                    No repositories accessible under installation #{selectedInstallationId}.
                  </p>
                ) : (
                  <>
                    <fieldset className="space-y-2">
                      <legend className="text-xs font-medium text-[#A1A1A6]">
                        Select repositories to connect and index
                      </legend>
                      {availableRepos.map((repo) => {
                        const checked = selectedRepoIds.includes(repo.githubRepoId);
                        return (
                          <label
                            key={repo.githubRepoId}
                            className="flex cursor-pointer items-center justify-between rounded-xl border border-white/[0.08] bg-white/[0.03] px-4 py-3 transition-colors hover:bg-white/[0.06]"
                          >
                            <div>
                              <span className="font-mono text-xs font-medium text-[#F5F5F7]">
                                {repo.fullName}
                              </span>
                              <span className="ml-2 font-mono text-[11px] text-[#6E6E73]">
                                {repo.defaultBranch}
                                {repo.primaryLanguage ? ` · ${repo.primaryLanguage}` : ""}
                              </span>
                            </div>
                            <input
                              type="checkbox"
                              checked={checked}
                              onChange={() => toggleRepo(repo.githubRepoId)}
                              className="h-4 w-4 accent-[#0A84FF]"
                            />
                          </label>
                        );
                      })}
                    </fieldset>

                    <div className="mt-5 flex items-center justify-between">
                      <button
                        type="button"
                        disabled={submitting || selectedRepoIds.length === 0}
                        onClick={handleSelectRepositories}
                        className="rounded-full bg-[#0A84FF] px-5 py-2 text-xs font-medium text-white transition-opacity hover:opacity-90 disabled:opacity-40"
                      >
                        {submitting
                          ? "Connecting…"
                          : `Connect & Index (${selectedRepoIds.length})`}
                      </button>
                      {result ? (
                        <Link
                          href="/app/repositories"
                          className="inline-flex items-center gap-1.5 text-xs font-medium text-[#30D158] hover:underline"
                        >
                          <CheckCircle2 className="h-4 w-4" aria-hidden="true" />
                          Connected {result.repositoriesConnected} ({result.indexingJobsCreated}{" "}
                          queued) → View Repositories
                        </Link>
                      ) : null}
                    </div>
                  </>
                )}
              </div>
            ) : null}
          </div>
        ) : null}
      </div>
    </AppShell>
  );
}
