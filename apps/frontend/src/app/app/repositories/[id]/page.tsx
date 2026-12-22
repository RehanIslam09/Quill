"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useParams } from "next/navigation";
import { AlertCircle, ArrowLeft, Compass, Layers, RefreshCw } from "lucide-react";
import { FileExplorerPanel } from "@/components/explorer/FileExplorerPanel";
import { ReferencesInspector } from "@/components/explorer/ReferencesInspector";
import { RepositoryOverviewHeader } from "@/components/explorer/RepositoryOverviewHeader";
import { SymbolDependencyView } from "@/components/explorer/SymbolDependencyView";
import { SymbolDetailInspector } from "@/components/explorer/SymbolDetailInspector";
import { SymbolExplorerPanel } from "@/components/explorer/SymbolExplorerPanel";
import { AppShell } from "@/components/layout/AppShell";
import { QuillApiError, quillApi } from "@/lib/api/quillClient";
import type {
  PagedResponse,
  ReferenceDirection,
  ReferenceResolutionStatus,
  RepositoryDetail,
  RepositoryFile,
  RepositoryFileDetail,
  RepositoryVersionSummary,
  SymbolDependencies,
  SymbolDetail,
  SymbolReference,
  SymbolReferenceSummary,
  SymbolSummary,
} from "@/types/quill";

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const FILE_PAGE_SIZE = 25;
const SYMBOL_PAGE_SIZE = 25;
const REF_PAGE_SIZE = 20;

function formatApiError(err: unknown, fallback: string): string {
  if (err instanceof QuillApiError) {
    return err.detail ? `${err.message} (${err.detail})` : err.message;
  }
  return fallback;
}

export default function RepositoryExplorerPage() {
  const params = useParams<{ id: string }>();
  const repositoryId = typeof params?.id === "string" ? params.id : "";
  const isInvalidLiveUuid =
    quillApi.mode !== "demo" && repositoryId.length > 0 && !UUID_REGEX.test(repositoryId);

  // Monotonic sequence counters prevent stale async responses across version/symbol switches
  const repoSeqRef = useRef(0);
  const versionScopeSeqRef = useRef(0);
  const filesSeqRef = useRef(0);
  const fileDetailSeqRef = useRef(0);
  const symbolsSeqRef = useRef(0);
  const symbolDetailSeqRef = useRef(0);
  const refSummarySeqRef = useRef(0);
  const refsSeqRef = useRef(0);
  const depsSeqRef = useRef(0);

  // Repository + versions
  const [repoDetail, setRepoDetail] = useState<RepositoryDetail | null>(null);
  const [repoLoading, setRepoLoading] = useState(!isInvalidLiveUuid);
  const [repoNotFound, setRepoNotFound] = useState(false);
  const [repoError, setRepoError] = useState<string | null>(null);
  const [repoReloadNonce, setRepoReloadNonce] = useState(0);

  const [versions, setVersions] = useState<RepositoryVersionSummary[]>([]);
  const [versionsLoading, setVersionsLoading] = useState(!isInvalidLiveUuid);
  const [selectedVersionId, setSelectedVersionId] = useState<string | null>(null);

  // Files state
  const [filePathInput, setFilePathInput] = useState("");
  const [filePathFilter, setFilePathFilter] = useState("");
  const [fileLanguage, setFileLanguage] = useState("");
  const [fileCategory, setFileCategory] = useState<"" | "SOURCE" | "TEST">("");
  const [filePage, setFilePage] = useState(0);
  const [filesData, setFilesData] = useState<PagedResponse<RepositoryFile> | null>(null);
  const [filesLoading, setFilesLoading] = useState(false);
  const [filesError, setFilesError] = useState<string | null>(null);
  const [filesReloadNonce, setFilesReloadNonce] = useState(0);

  const [selectedFileId, setSelectedFileId] = useState<string | null>(null);
  const [fileDetail, setFileDetail] = useState<RepositoryFileDetail | null>(null);
  const [fileDetailLoading, setFileDetailLoading] = useState(false);
  const [fileDetailError, setFileDetailError] = useState<string | null>(null);

  // Symbols list state
  const [symbolNameInput, setSymbolNameInput] = useState("");
  const [symbolNameFilter, setSymbolNameFilter] = useState("");
  const [symbolKindFilter, setSymbolKindFilter] = useState("");
  const [symbolPage, setSymbolPage] = useState(0);
  const [symbolsData, setSymbolsData] = useState<PagedResponse<SymbolSummary> | null>(null);
  const [symbolsLoading, setSymbolsLoading] = useState(false);
  const [symbolsError, setSymbolsError] = useState<string | null>(null);
  const [symbolsReloadNonce, setSymbolsReloadNonce] = useState(0);

  // Selected symbol inspector state
  const [selectedSymbolId, setSelectedSymbolId] = useState<string | null>(null);
  const [symbolDetail, setSymbolDetail] = useState<SymbolDetail | null>(null);
  const [symbolDetailLoading, setSymbolDetailLoading] = useState(false);
  const [symbolDetailError, setSymbolDetailError] = useState<string | null>(null);
  const [symbolDetailReloadNonce, setSymbolDetailReloadNonce] = useState(0);

  const [refSummary, setRefSummary] = useState<SymbolReferenceSummary | null>(null);
  const [refSummaryLoading, setRefSummaryLoading] = useState(false);
  const [refSummaryError, setRefSummaryError] = useState<string | null>(null);

  const [refDirection, setRefDirection] = useState<ReferenceDirection>("ALL");
  const [refStatus, setRefStatus] = useState<"" | ReferenceResolutionStatus>("");
  const [refKind, setRefKind] = useState("");
  const [refPage, setRefPage] = useState(0);
  const [refsData, setRefsData] = useState<PagedResponse<SymbolReference> | null>(null);
  const [refsLoading, setRefsLoading] = useState(false);
  const [refsError, setRefsError] = useState<string | null>(null);
  const [refsReloadNonce, setRefsReloadNonce] = useState(0);

  const [depDirection, setDepDirection] = useState<ReferenceDirection>("ALL");
  const [depEdgeType, setDepEdgeType] = useState("");
  const [dependencies, setDependencies] = useState<SymbolDependencies | null>(null);
  const [depsLoading, setDepsLoading] = useState(false);
  const [depsError, setDepsError] = useState<string | null>(null);
  const [depsReloadNonce, setDepsReloadNonce] = useState(0);

  // Load repository detail + version list
  useEffect(() => {
    if (!repositoryId || isInvalidLiveUuid) {
      return;
    }
    const reqId = ++repoSeqRef.current;
    let active = true;

    Promise.all([
      quillApi.getRepositoryDetail(repositoryId),
      quillApi.listRepositoryVersions(repositoryId, { page: 0, size: 50 }).catch((err: unknown) => {
        if (err instanceof QuillApiError && err.status === 404) {
          return { items: [], page: 0, size: 50, totalItems: 0, totalPages: 0 };
        }
        throw err;
      }),
    ])
      .then(([detail, versionPage]) => {
        if (!active || repoSeqRef.current !== reqId) {
          return;
        }
        if (!detail) {
          setRepoDetail(null);
          setVersions([]);
          setSelectedVersionId(null);
          setRepoNotFound(true);
          setRepoError(null);
          return;
        }
        setRepoDetail(detail);
        setRepoNotFound(false);
        setRepoError(null);
        setVersions(versionPage.items);

        const initialVersion = detail.latestVersionId ?? versionPage.items[0]?.id ?? null;
        versionScopeSeqRef.current += 1;
        setSelectedVersionId(initialVersion);
        if (initialVersion) {
          setFilesLoading(true);
          setSymbolsLoading(true);
        }
      })
      .catch((err: unknown) => {
        if (!active || repoSeqRef.current !== reqId) {
          return;
        }
        if (err instanceof QuillApiError && err.code === "HTTP_ERROR" && err.status === 400) {
          setRepoError(err.detail || "Invalid repository identifier.");
        } else {
          setRepoError(formatApiError(err, "Unable to load repository details."));
        }
        setRepoDetail(null);
        setVersions([]);
        setSelectedVersionId(null);
      })
      .finally(() => {
        if (active && repoSeqRef.current === reqId) {
          setRepoLoading(false);
          setVersionsLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [repositoryId, isInvalidLiveUuid, repoReloadNonce]);

  // Debounce file path prefix search cleanly
  useEffect(() => {
    const trimmed = filePathInput.trim();
    if (trimmed === filePathFilter) {
      return;
    }
    const timer = setTimeout(() => {
      setFilePathFilter(trimmed);
      setFilePage(0);
      setFilesLoading(true);
    }, 200);
    return () => clearTimeout(timer);
  }, [filePathInput, filePathFilter]);

  // Debounce symbol search cleanly
  useEffect(() => {
    const trimmed = symbolNameInput.trim();
    if (trimmed === symbolNameFilter) {
      return;
    }
    const timer = setTimeout(() => {
      setSymbolNameFilter(trimmed);
      setSymbolPage(0);
      setSymbolsLoading(true);
    }, 200);
    return () => clearTimeout(timer);
  }, [symbolNameInput, symbolNameFilter]);

  // Load files for selected version
  useEffect(() => {
    if (!repositoryId || !selectedVersionId || isInvalidLiveUuid) {
      return;
    }
    const versionEpoch = versionScopeSeqRef.current;
    const reqId = ++filesSeqRef.current;
    let active = true;

    quillApi
      .listRepositoryFiles(repositoryId, selectedVersionId, {
        page: filePage,
        size: FILE_PAGE_SIZE,
        language: fileLanguage || undefined,
        category: fileCategory || undefined,
        pathPrefix: filePathFilter || undefined,
      })
      .then((res) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || filesSeqRef.current !== reqId) {
          return;
        }
        setFilesData(res);
        setFilesError(null);
      })
      .catch((err: unknown) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || filesSeqRef.current !== reqId) {
          return;
        }
        setFilesError(formatApiError(err, "Unable to load repository files."));
        setFilesData(null);
      })
      .finally(() => {
        if (active && versionScopeSeqRef.current === versionEpoch && filesSeqRef.current === reqId) {
          setFilesLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [
    repositoryId,
    selectedVersionId,
    isInvalidLiveUuid,
    filePage,
    fileLanguage,
    fileCategory,
    filePathFilter,
    filesReloadNonce,
  ]);

  // Load selected file metadata detail
  useEffect(() => {
    if (!repositoryId || !selectedVersionId || !selectedFileId) {
      return;
    }
    const versionEpoch = versionScopeSeqRef.current;
    const reqId = ++fileDetailSeqRef.current;
    let active = true;

    quillApi
      .getRepositoryFileDetail(repositoryId, selectedVersionId, selectedFileId)
      .then((detail) => {
        if (
          !active ||
          versionScopeSeqRef.current !== versionEpoch ||
          fileDetailSeqRef.current !== reqId
        ) {
          return;
        }
        setFileDetail(detail);
        setFileDetailError(detail ? null : "File metadata not found in this snapshot.");
      })
      .catch((err: unknown) => {
        if (
          !active ||
          versionScopeSeqRef.current !== versionEpoch ||
          fileDetailSeqRef.current !== reqId
        ) {
          return;
        }
        setFileDetailError(formatApiError(err, "Unable to load file detail."));
        setFileDetail(null);
      })
      .finally(() => {
        if (
          active &&
          versionScopeSeqRef.current === versionEpoch &&
          fileDetailSeqRef.current === reqId
        ) {
          setFileDetailLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [repositoryId, selectedVersionId, selectedFileId]);

  // Load symbols for selected version & optional file filter
  useEffect(() => {
    if (!repositoryId || !selectedVersionId || isInvalidLiveUuid) {
      return;
    }
    const versionEpoch = versionScopeSeqRef.current;
    const reqId = ++symbolsSeqRef.current;
    let active = true;

    quillApi
      .listVersionSymbols(repositoryId, selectedVersionId, {
        page: symbolPage,
        size: SYMBOL_PAGE_SIZE,
        fileId: selectedFileId || undefined,
        kind: symbolKindFilter || undefined,
        q: symbolNameFilter || undefined,
      })
      .then((res) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || symbolsSeqRef.current !== reqId) {
          return;
        }
        setSymbolsData(res);
        setSymbolsError(null);
      })
      .catch((err: unknown) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || symbolsSeqRef.current !== reqId) {
          return;
        }
        setSymbolsError(formatApiError(err, "Unable to load symbols."));
        setSymbolsData(null);
      })
      .finally(() => {
        if (active && versionScopeSeqRef.current === versionEpoch && symbolsSeqRef.current === reqId) {
          setSymbolsLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [
    repositoryId,
    selectedVersionId,
    isInvalidLiveUuid,
    symbolPage,
    selectedFileId,
    symbolKindFilter,
    symbolNameFilter,
    symbolsReloadNonce,
  ]);

  // Load selected symbol detail
  useEffect(() => {
    if (!repositoryId || !selectedVersionId || !selectedSymbolId) {
      return;
    }
    const versionEpoch = versionScopeSeqRef.current;
    const reqId = ++symbolDetailSeqRef.current;
    let active = true;

    quillApi
      .getSymbolDetail(repositoryId, selectedVersionId, selectedSymbolId)
      .then((detail) => {
        if (
          !active ||
          versionScopeSeqRef.current !== versionEpoch ||
          symbolDetailSeqRef.current !== reqId
        ) {
          return;
        }
        setSymbolDetail(detail);
        setSymbolDetailError(detail ? null : "Symbol not found in this snapshot.");
      })
      .catch((err: unknown) => {
        if (
          !active ||
          versionScopeSeqRef.current !== versionEpoch ||
          symbolDetailSeqRef.current !== reqId
        ) {
          return;
        }
        setSymbolDetailError(formatApiError(err, "Unable to load symbol details."));
        setSymbolDetail(null);
      })
      .finally(() => {
        if (
          active &&
          versionScopeSeqRef.current === versionEpoch &&
          symbolDetailSeqRef.current === reqId
        ) {
          setSymbolDetailLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [repositoryId, selectedVersionId, selectedSymbolId, symbolDetailReloadNonce]);

  // Load reference summary for selected symbol
  useEffect(() => {
    if (!repositoryId || !selectedVersionId || !selectedSymbolId) {
      return;
    }
    const versionEpoch = versionScopeSeqRef.current;
    const reqId = ++refSummarySeqRef.current;
    let active = true;

    quillApi
      .getSymbolReferenceSummary(repositoryId, selectedVersionId, selectedSymbolId)
      .then((res) => {
        if (
          !active ||
          versionScopeSeqRef.current !== versionEpoch ||
          refSummarySeqRef.current !== reqId
        ) {
          return;
        }
        setRefSummary(res);
        setRefSummaryError(null);
      })
      .catch((err: unknown) => {
        if (
          !active ||
          versionScopeSeqRef.current !== versionEpoch ||
          refSummarySeqRef.current !== reqId
        ) {
          return;
        }
        setRefSummaryError(formatApiError(err, "Unable to load reference summary."));
        setRefSummary(null);
      })
      .finally(() => {
        if (
          active &&
          versionScopeSeqRef.current === versionEpoch &&
          refSummarySeqRef.current === reqId
        ) {
          setRefSummaryLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [repositoryId, selectedVersionId, selectedSymbolId, refsReloadNonce]);

  // Load paginated symbol references
  useEffect(() => {
    if (!repositoryId || !selectedVersionId || !selectedSymbolId) {
      return;
    }
    const versionEpoch = versionScopeSeqRef.current;
    const reqId = ++refsSeqRef.current;
    let active = true;

    quillApi
      .listSymbolReferences(repositoryId, selectedVersionId, selectedSymbolId, {
        page: refPage,
        size: REF_PAGE_SIZE,
        direction: refDirection,
        status: refStatus || undefined,
        kind: refKind || undefined,
      })
      .then((res) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || refsSeqRef.current !== reqId) {
          return;
        }
        setRefsData(res);
        setRefsError(null);
      })
      .catch((err: unknown) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || refsSeqRef.current !== reqId) {
          return;
        }
        setRefsError(formatApiError(err, "Unable to load references."));
        setRefsData(null);
      })
      .finally(() => {
        if (active && versionScopeSeqRef.current === versionEpoch && refsSeqRef.current === reqId) {
          setRefsLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [
    repositoryId,
    selectedVersionId,
    selectedSymbolId,
    refPage,
    refDirection,
    refStatus,
    refKind,
    refsReloadNonce,
  ]);

  // Load direct 1-hop dependencies for selected symbol
  useEffect(() => {
    if (!repositoryId || !selectedVersionId || !selectedSymbolId) {
      return;
    }
    const versionEpoch = versionScopeSeqRef.current;
    const reqId = ++depsSeqRef.current;
    let active = true;

    quillApi
      .getSymbolDependencies(repositoryId, selectedVersionId, selectedSymbolId, {
        direction: depDirection,
        edgeType: depEdgeType || undefined,
        limit: 100,
      })
      .then((res) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || depsSeqRef.current !== reqId) {
          return;
        }
        setDependencies(res);
        setDepsError(null);
      })
      .catch((err: unknown) => {
        if (!active || versionScopeSeqRef.current !== versionEpoch || depsSeqRef.current !== reqId) {
          return;
        }
        setDepsError(formatApiError(err, "Unable to load direct dependencies."));
        setDependencies(null);
      })
      .finally(() => {
        if (active && versionScopeSeqRef.current === versionEpoch && depsSeqRef.current === reqId) {
          setDepsLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [repositoryId, selectedVersionId, selectedSymbolId, depDirection, depEdgeType, depsReloadNonce]);

  const handleSelectVersion = (nextVersionId: string) => {
    if (!nextVersionId || nextVersionId === selectedVersionId) {
      return;
    }
    versionScopeSeqRef.current += 1;
    setSelectedVersionId(nextVersionId);

    setFilePage(0);
    setFilesData(null);
    setFilesError(null);
    setFilesLoading(true);

    setSelectedFileId(null);
    setFileDetail(null);
    setFileDetailError(null);
    setFileDetailLoading(false);

    setSymbolPage(0);
    setSymbolsData(null);
    setSymbolsError(null);
    setSymbolsLoading(true);

    setSelectedSymbolId(null);
    setSymbolDetail(null);
    setSymbolDetailError(null);
    setSymbolDetailLoading(false);
    setRefSummary(null);
    setRefSummaryError(null);
    setRefSummaryLoading(false);
    setRefPage(0);
    setRefsData(null);
    setRefsError(null);
    setRefsLoading(false);
    setDependencies(null);
    setDepsError(null);
    setDepsLoading(false);
  };

  const handleSelectFile = (nextFileId: string | null) => {
    setSelectedFileId(nextFileId);
    setFileDetail(null);
    setFileDetailError(null);
    setFileDetailLoading(nextFileId !== null);
    setSymbolPage(0);
    setSymbolsLoading(true);
    setSymbolsError(null);
  };

  const handleSelectSymbol = (nextSymbolId: string) => {
    if (nextSymbolId === selectedSymbolId) {
      return;
    }
    setSelectedSymbolId(nextSymbolId);
    setSymbolDetail(null);
    setSymbolDetailError(null);
    setSymbolDetailLoading(true);

    setRefSummary(null);
    setRefSummaryError(null);
    setRefSummaryLoading(true);

    setRefPage(0);
    setRefsData(null);
    setRefsError(null);
    setRefsLoading(true);

    setDependencies(null);
    setDepsError(null);
    setDepsLoading(true);
  };

  const activeFilePath =
    filesData?.items.find((f) => f.id === selectedFileId)?.filePath ??
    fileDetail?.file.filePath ??
    null;

  return (
    <AppShell
      title={repoDetail ? repoDetail.fullName : "Repository Explorer"}
      subtitle="Versioned codebase structure, symbols, reference evidence, and direct dependencies."
    >
      {isInvalidLiveUuid ? (
        <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
          <AlertCircle className="mx-auto h-6 w-6 text-[#FF453A]" aria-hidden="true" />
          <h2 className="mt-3 text-base font-medium text-[#F5F5F7]">Invalid repository identifier</h2>
          <p className="mt-1 text-xs text-[#A1A1A6]">
            Expected a repository UUID in live backend mode.
          </p>
          <Link
            href="/app/repositories"
            className="mt-5 inline-flex items-center gap-1.5 rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white"
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to repositories
          </Link>
        </div>
      ) : repoLoading ? (
        <div className="space-y-4">
          <div className="h-32 animate-pulse rounded-2xl border border-white/[0.08] bg-[#0A0A0C]" />
          <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
            <div className="h-96 animate-pulse rounded-2xl border border-white/[0.08] bg-[#0A0A0C] lg:col-span-5" />
            <div className="h-96 animate-pulse rounded-2xl border border-white/[0.08] bg-[#0A0A0C] lg:col-span-7" />
          </div>
        </div>
      ) : repoError ? (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-5 py-4 text-sm"
        >
          <div>
            <p className="font-medium text-[#FF453A]">Could not load repository</p>
            <p className="mt-0.5 text-xs text-[#A1A1A6]">{repoError}</p>
          </div>
          <button
            type="button"
            onClick={() => {
              setRepoLoading(true);
              setVersionsLoading(true);
              setRepoError(null);
              setRepoReloadNonce((n) => n + 1);
            }}
            className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.12] bg-white/[0.06] px-3.5 py-1.5 text-xs font-medium text-[#F5F5F7] hover:bg-white/[0.1]"
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            Retry
          </button>
        </div>
      ) : repoNotFound || !repoDetail ? (
        <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
          <h2 className="text-base font-medium text-[#F5F5F7]">Repository not found</h2>
          <p className="mt-1 text-xs text-[#A1A1A6]">
            The repository does not exist or is marked for deletion.
          </p>
          <Link
            href="/app/repositories"
            className="mt-5 inline-flex items-center gap-1.5 rounded-full bg-[#0A84FF] px-4 py-2 text-xs font-medium text-white"
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to repositories
          </Link>
        </div>
      ) : (
        <>
          <RepositoryOverviewHeader
            repository={repoDetail}
            versions={versions}
            selectedVersionId={selectedVersionId}
            onSelectVersion={handleSelectVersion}
            versionsLoading={versionsLoading}
          />

          {!selectedVersionId ? (
            <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
              <Layers className="mx-auto h-6 w-6 text-[#6E6E73]" aria-hidden="true" />
              <h3 className="mt-3 text-sm font-medium text-[#F5F5F7]">No indexed versions yet</h3>
              <p className="mt-1 text-xs text-[#A1A1A6]">
                Files, symbols, references, and dependency edges appear once an indexing snapshot
                is created for this repository.
              </p>
            </div>
          ) : (
            <div className="grid grid-cols-1 items-start gap-6 lg:grid-cols-12">
              <div className="space-y-6 lg:col-span-5">
                <FileExplorerPanel
                  filesPage={filesData}
                  loading={filesLoading}
                  error={filesError}
                  selectedFileId={selectedFileId}
                  fileDetail={fileDetail}
                  fileDetailLoading={fileDetailLoading}
                  fileDetailError={fileDetailError}
                  pathSearch={filePathInput}
                  languageFilter={fileLanguage}
                  categoryFilter={fileCategory}
                  onPathSearchChange={(value) => setFilePathInput(value)}
                  onLanguageFilterChange={(value) => {
                    setFileLanguage(value);
                    setFilePage(0);
                    setFilesLoading(true);
                  }}
                  onCategoryFilterChange={(value) => {
                    setFileCategory(value);
                    setFilePage(0);
                    setFilesLoading(true);
                  }}
                  onSelectFile={handleSelectFile}
                  onSelectSymbol={handleSelectSymbol}
                  onPageChange={(nextPage) => {
                    setFilePage(nextPage);
                    setFilesLoading(true);
                  }}
                  onRetry={() => {
                    setFilesLoading(true);
                    setFilesError(null);
                    setFilesReloadNonce((n) => n + 1);
                  }}
                />

                <SymbolExplorerPanel
                  symbolsPage={symbolsData}
                  loading={symbolsLoading}
                  error={symbolsError}
                  selectedSymbolId={selectedSymbolId}
                  activeFilePath={activeFilePath}
                  nameSearch={symbolNameInput}
                  kindFilter={symbolKindFilter}
                  onNameSearchChange={(value) => setSymbolNameInput(value)}
                  onKindFilterChange={(value) => {
                    setSymbolKindFilter(value);
                    setSymbolPage(0);
                    setSymbolsLoading(true);
                  }}
                  onClearFileFilter={() => handleSelectFile(null)}
                  onSelectSymbol={handleSelectSymbol}
                  onPageChange={(nextPage) => {
                    setSymbolPage(nextPage);
                    setSymbolsLoading(true);
                  }}
                  onRetry={() => {
                    setSymbolsLoading(true);
                    setSymbolsError(null);
                    setSymbolsReloadNonce((n) => n + 1);
                  }}
                />
              </div>

              <div className="space-y-6 lg:col-span-7">
                {!selectedSymbolId ? (
                  <div className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-10 text-center">
                    <Compass className="mx-auto h-6 w-6 text-[#6E6E73]" aria-hidden="true" />
                    <h3 className="mt-3 text-sm font-medium text-[#F5F5F7]">
                      Select a symbol to inspect
                    </h3>
                    <p className="mt-1 text-xs text-[#A1A1A6]">
                      Choose a symbol from the Symbols panel or a selected file&apos;s declaration
                      list to examine its metadata, references ledger, and direct 1-hop
                      dependencies.
                    </p>
                  </div>
                ) : (
                  <>
                    <SymbolDetailInspector
                      symbol={symbolDetail}
                      loading={symbolDetailLoading}
                      error={symbolDetailError}
                      onSelectSymbol={handleSelectSymbol}
                      onRetry={() => {
                        setSymbolDetailLoading(true);
                        setSymbolDetailError(null);
                        setSymbolDetailReloadNonce((n) => n + 1);
                      }}
                    />

                    <SymbolDependencyView
                      dependencies={dependencies}
                      loading={depsLoading}
                      error={depsError}
                      direction={depDirection}
                      edgeType={depEdgeType}
                      onChangeDirection={(next) => {
                        setDepDirection(next);
                        setDepsLoading(true);
                      }}
                      onChangeEdgeType={(next) => {
                        setDepEdgeType(next);
                        setDepsLoading(true);
                      }}
                      onSelectSymbol={handleSelectSymbol}
                      onRetry={() => {
                        setDepsLoading(true);
                        setDepsError(null);
                        setDepsReloadNonce((n) => n + 1);
                      }}
                    />

                    <ReferencesInspector
                      summary={refSummary}
                      summaryLoading={refSummaryLoading}
                      summaryError={refSummaryError}
                      referencesPage={refsData}
                      loading={refsLoading}
                      error={refsError}
                      directionFilter={refDirection}
                      statusFilter={refStatus}
                      kindFilter={refKind}
                      onDirectionChange={(dir) => {
                        setRefDirection(dir);
                        setRefPage(0);
                        setRefsLoading(true);
                      }}
                      onStatusChange={(status) => {
                        setRefStatus(status);
                        setRefPage(0);
                        setRefsLoading(true);
                      }}
                      onKindChange={(kind) => {
                        setRefKind(kind);
                        setRefPage(0);
                        setRefsLoading(true);
                      }}
                      onSelectSymbol={handleSelectSymbol}
                      onPageChange={(nextPage) => {
                        setRefPage(nextPage);
                        setRefsLoading(true);
                      }}
                      onRetry={() => {
                        setRefSummaryLoading(true);
                        setRefSummaryError(null);
                        setRefsLoading(true);
                        setRefsError(null);
                        setRefsReloadNonce((n) => n + 1);
                      }}
                    />
                  </>
                )}
              </div>
            </div>
          )}
        </>
      )}
    </AppShell>
  );
}
