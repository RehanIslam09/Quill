"use client";

import { ChevronLeft, ChevronRight, FileCode2, Info, Search, X } from "lucide-react";
import { cn } from "@/lib/utils/cn";
import type { PagedResponse, RepositoryFile, RepositoryFileDetail } from "@/types/quill";

export function FileExplorerPanel({
  filesPage,
  loading,
  error,
  selectedFileId,
  fileDetail,
  fileDetailLoading,
  fileDetailError,
  pathSearch,
  languageFilter,
  categoryFilter,
  onPathSearchChange,
  onLanguageFilterChange,
  onCategoryFilterChange,
  onSelectFile,
  onSelectSymbol,
  onPageChange,
  onRetry,
}: {
  filesPage: PagedResponse<RepositoryFile> | null;
  loading: boolean;
  error: string | null;
  selectedFileId: string | null;
  fileDetail: RepositoryFileDetail | null;
  fileDetailLoading: boolean;
  fileDetailError: string | null;
  pathSearch: string;
  languageFilter: string;
  categoryFilter: "" | "SOURCE" | "TEST";
  onPathSearchChange: (value: string) => void;
  onLanguageFilterChange: (value: string) => void;
  onCategoryFilterChange: (value: "" | "SOURCE" | "TEST") => void;
  onSelectFile: (fileId: string | null) => void;
  onSelectSymbol: (symbolId: string) => void;
  onPageChange: (nextPage: number) => void;
  onRetry: () => void;
}) {
  const items = filesPage?.items ?? [];
  const totalItems = filesPage?.totalItems ?? 0;
  const page = filesPage?.page ?? 0;
  const totalPages = filesPage?.totalPages ?? 0;

  return (
    <section
      aria-labelledby="files-explorer-heading"
      className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C]"
    >
      <div className="border-b border-white/[0.08] px-4 py-3.5">
        <div className="flex items-center justify-between gap-2">
          <h3 id="files-explorer-heading" className="text-sm font-medium text-[#F5F5F7]">
            Files
          </h3>
          <span className="font-mono text-[11px] tabular-nums text-[#6E6E73]">
            {loading ? "…" : `${totalItems} indexed`}
          </span>
        </div>

        <div className="mt-3 space-y-2">
          <div className="relative">
            <Search
              className="pointer-events-none absolute top-1/2 left-3 h-3.5 w-3.5 -translate-y-1/2 text-[#6E6E73]"
              aria-hidden="true"
            />
            <input
              type="search"
              value={pathSearch}
              onChange={(e) => onPathSearchChange(e.target.value)}
              placeholder="Filter path prefix..."
              aria-label="Filter files by path prefix"
              className="w-full rounded-lg border border-white/[0.1] bg-black py-1.5 pr-8 pl-8 font-mono text-xs text-[#F5F5F7] placeholder:text-[#6E6E73] focus:border-[#0A84FF] focus:outline-none"
            />
            {pathSearch ? (
              <button
                type="button"
                aria-label="Clear file path filter"
                onClick={() => onPathSearchChange("")}
                className="absolute top-1/2 right-2.5 -translate-y-1/2 text-[#6E6E73] hover:text-[#F5F5F7]"
              >
                <X className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            ) : null}
          </div>

          <div className="grid grid-cols-2 gap-2">
            <select
              aria-label="Filter files by language"
              value={languageFilter}
              onChange={(e) => onLanguageFilterChange(e.target.value)}
              className="rounded-lg border border-white/[0.1] bg-black px-2.5 py-1.5 font-mono text-[11px] text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none"
            >
              <option value="">All languages</option>
              <option value="JAVA">JAVA</option>
              <option value="XML">XML</option>
              <option value="YAML">YAML</option>
              <option value="MARKDOWN">MARKDOWN</option>
            </select>

            <select
              aria-label="Filter files by category"
              value={categoryFilter}
              onChange={(e) =>
                onCategoryFilterChange(e.target.value as "" | "SOURCE" | "TEST")
              }
              className="rounded-lg border border-white/[0.1] bg-black px-2.5 py-1.5 font-mono text-[11px] text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none"
            >
              <option value="">Source + Test</option>
              <option value="SOURCE">Source only</option>
              <option value="TEST">Tests only</option>
            </select>
          </div>
        </div>
      </div>

      {error ? (
        <div role="alert" className="m-4 flex items-center justify-between gap-2 rounded-xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-3.5 py-2.5 text-xs">
          <span className="text-[#FF453A]">{error}</span>
          <button
            type="button"
            onClick={onRetry}
            className="rounded-full border border-white/[0.15] px-2.5 py-1 text-[#F5F5F7] hover:bg-white/[0.08]"
          >
            Retry
          </button>
        </div>
      ) : loading ? (
        <div className="space-y-2 p-4">
          {[1, 2, 3].map((row) => (
            <div key={row} className="h-11 animate-pulse rounded-lg bg-white/[0.04]" />
          ))}
        </div>
      ) : items.length === 0 ? (
        <div className="p-6 text-center text-xs text-[#6E6E73]">
          No files match the current snapshot filters.
        </div>
      ) : (
        <ul className="max-h-72 divide-y divide-white/[0.06] overflow-y-auto">
          {items.map((file) => {
            const isSelected = file.id === selectedFileId;
            return (
              <li key={file.id}>
                <button
                  type="button"
                  onClick={() => onSelectFile(isSelected ? null : file.id)}
                  aria-pressed={isSelected}
                  className={cn(
                    "flex w-full items-start justify-between gap-3 px-4 py-2.5 text-left transition-colors focus-visible:outline-2 focus-visible:outline-[#0A84FF]",
                    isSelected ? "bg-[#0A84FF]/12" : "hover:bg-white/[0.03]"
                  )}
                >
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center gap-1.5">
                      <FileCode2
                        className={cn(
                          "h-3.5 w-3.5 shrink-0",
                          isSelected ? "text-[#0A84FF]" : "text-[#6E6E73]"
                        )}
                        aria-hidden="true"
                      />
                      <span className="truncate font-mono text-xs text-[#F5F5F7]">
                        {file.filePath}
                      </span>
                    </div>
                    <div className="mt-1 flex flex-wrap items-center gap-2 font-mono text-[10px] text-[#6E6E73]">
                      <span>{file.language}</span>
                      <span>·</span>
                      <span>{file.lineCount} lines</span>
                      <span>·</span>
                      <span>{file.isTest ? "TEST" : "SOURCE"}</span>
                      <span>·</span>
                      <span className="text-[#A1A1A6]">
                        {file.symbolCount} sym · {file.referenceCount} ref
                      </span>
                    </div>
                  </div>
                </button>
              </li>
            );
          })}
        </ul>
      )}

      {totalPages > 1 ? (
        <div className="flex items-center justify-between border-t border-white/[0.08] px-4 py-2.5 font-mono text-[11px] text-[#A1A1A6]">
          <span>
            Page {page + 1} / {totalPages}
          </span>
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              disabled={page <= 0}
              onClick={() => onPageChange(Math.max(0, page - 1))}
              className="inline-flex items-center gap-1 rounded-md border border-white/[0.1] px-2 py-1 text-[11px] text-[#F5F5F7] hover:bg-white/[0.05] disabled:opacity-40"
            >
              <ChevronLeft className="h-3 w-3" aria-hidden="true" />
              Prev
            </button>
            <button
              type="button"
              disabled={page + 1 >= totalPages}
              onClick={() => onPageChange(page + 1)}
              className="inline-flex items-center gap-1 rounded-md border border-white/[0.1] px-2 py-1 text-[11px] text-[#F5F5F7] hover:bg-white/[0.05] disabled:opacity-40"
            >
              Next
              <ChevronRight className="h-3 w-3" aria-hidden="true" />
            </button>
          </div>
        </div>
      ) : null}

      {selectedFileId ? (
        <div className="border-t border-white/[0.08] bg-black/40 p-4">
          <div className="mb-2 flex items-center justify-between gap-2">
            <span className="font-mono text-[11px] font-medium uppercase tracking-wider text-[#A1A1A6]">
              File Metadata
            </span>
            <button
              type="button"
              onClick={() => onSelectFile(null)}
              className="font-mono text-[11px] text-[#0A84FF] hover:underline"
            >
              Clear selection
            </button>
          </div>

          {fileDetailError ? (
            <p className="text-xs text-[#FF453A]">{fileDetailError}</p>
          ) : fileDetailLoading ? (
            <div className="h-16 animate-pulse rounded-lg bg-white/[0.04]" />
          ) : fileDetail ? (
            <div className="space-y-2.5 text-xs">
              <div className="space-y-1 font-mono text-[11px]">
                <p className="truncate text-[#F5F5F7]">{fileDetail.file.filePath}</p>
                {fileDetail.file.previousPath ? (
                  <p className="text-[#6E6E73]">Renamed from {fileDetail.file.previousPath}</p>
                ) : null}
                <p className="truncate text-[#6E6E73]">
                  Hash {fileDetail.file.contentHash} · {fileDetail.file.lineCount} lines
                </p>
              </div>

              {Object.keys(fileDetail.referenceStatusCounts).length > 0 ? (
                <div className="flex flex-wrap gap-1.5">
                  {Object.entries(fileDetail.referenceStatusCounts).map(([status, count]) => (
                    <span
                      key={status}
                      className="rounded-md border border-white/[0.08] bg-white/[0.03] px-2 py-0.5 font-mono text-[10px] text-[#A1A1A6]"
                    >
                      {status}: {count}
                    </span>
                  ))}
                </div>
              ) : null}

              {fileDetail.symbols.length > 0 ? (
                <div>
                  <p className="mb-1 font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
                    Symbols in file ({fileDetail.symbols.length})
                  </p>
                  <div className="flex flex-wrap gap-1.5">
                    {fileDetail.symbols.map((sym) => (
                      <button
                        key={sym.id}
                        type="button"
                        onClick={() => onSelectSymbol(sym.id)}
                        className="rounded-md border border-white/[0.1] bg-[#0A0A0C] px-2 py-1 font-mono text-[11px] text-[#F5F5F7] transition-colors hover:border-[#0A84FF]"
                      >
                        {sym.canonicalSignature ?? sym.simpleName}
                      </button>
                    ))}
                  </div>
                </div>
              ) : null}

              <div className="flex items-start gap-2 rounded-lg border border-white/[0.06] bg-white/[0.02] px-3 py-2 text-[11px] text-[#A1A1A6]">
                <Info className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[#6E6E73]" aria-hidden="true" />
                <span>
                  Source preview unavailable — the backend snapshot persists file metadata, symbol
                  spans, and references without raw source file contents.
                </span>
              </div>
            </div>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}
