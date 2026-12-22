"use client";

import { ChevronLeft, ChevronRight, Search, X } from "lucide-react";
import { cn } from "@/lib/utils/cn";
import type { PagedResponse, SymbolSummary } from "@/types/quill";

const SYMBOL_KINDS = [
  "CLASS",
  "INTERFACE",
  "ENUM",
  "RECORD",
  "ANNOTATION",
  "METHOD",
  "CONSTRUCTOR",
  "FIELD",
] as const;

export function SymbolExplorerPanel({
  symbolsPage,
  loading,
  error,
  selectedSymbolId,
  activeFilePath,
  nameSearch,
  kindFilter,
  onNameSearchChange,
  onKindFilterChange,
  onClearFileFilter,
  onSelectSymbol,
  onPageChange,
  onRetry,
}: {
  symbolsPage: PagedResponse<SymbolSummary> | null;
  loading: boolean;
  error: string | null;
  selectedSymbolId: string | null;
  activeFilePath: string | null;
  nameSearch: string;
  kindFilter: string;
  onNameSearchChange: (value: string) => void;
  onKindFilterChange: (value: string) => void;
  onClearFileFilter: () => void;
  onSelectSymbol: (symbolId: string) => void;
  onPageChange: (nextPage: number) => void;
  onRetry: () => void;
}) {
  const items = symbolsPage?.items ?? [];
  const totalItems = symbolsPage?.totalItems ?? 0;
  const page = symbolsPage?.page ?? 0;
  const totalPages = symbolsPage?.totalPages ?? 0;

  return (
    <section
      aria-labelledby="symbols-explorer-heading"
      className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C]"
    >
      <div className="border-b border-white/[0.08] px-4 py-3.5">
        <div className="flex items-center justify-between gap-2">
          <h3 id="symbols-explorer-heading" className="text-sm font-medium text-[#F5F5F7]">
            Symbols
          </h3>
          <span className="font-mono text-[11px] tabular-nums text-[#6E6E73]">
            {loading ? "…" : `${totalItems} extracted`}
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
              value={nameSearch}
              onChange={(e) => onNameSearchChange(e.target.value)}
              placeholder="Search symbol name or signature..."
              aria-label="Search symbols"
              className="w-full rounded-lg border border-white/[0.1] bg-black py-1.5 pr-8 pl-8 font-mono text-xs text-[#F5F5F7] placeholder:text-[#6E6E73] focus:border-[#0A84FF] focus:outline-none"
            />
            {nameSearch ? (
              <button
                type="button"
                aria-label="Clear symbol search"
                onClick={() => onNameSearchChange("")}
                className="absolute top-1/2 right-2.5 -translate-y-1/2 text-[#6E6E73] hover:text-[#F5F5F7]"
              >
                <X className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            ) : null}
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <select
              aria-label="Filter symbols by kind"
              value={kindFilter}
              onChange={(e) => onKindFilterChange(e.target.value)}
              className="flex-1 rounded-lg border border-white/[0.1] bg-black px-2.5 py-1.5 font-mono text-[11px] text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none"
            >
              <option value="">All symbol kinds</option>
              {SYMBOL_KINDS.map((kind) => (
                <option key={kind} value={kind}>
                  {kind}
                </option>
              ))}
            </select>

            {activeFilePath ? (
              <button
                type="button"
                onClick={onClearFileFilter}
                className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-[#0A84FF]/30 bg-[#0A84FF]/10 px-2.5 py-1.5 font-mono text-[11px] text-[#0A84FF] hover:bg-[#0A84FF]/15"
                title={`Scoped to ${activeFilePath}`}
              >
                <span className="max-w-[140px] truncate">{activeFilePath}</span>
                <X className="h-3 w-3 shrink-0" aria-hidden="true" />
              </button>
            ) : null}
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
          {[1, 2, 3, 4].map((row) => (
            <div key={row} className="h-14 animate-pulse rounded-lg bg-white/[0.04]" />
          ))}
        </div>
      ) : items.length === 0 ? (
        <div className="p-6 text-center text-xs text-[#6E6E73]">
          No symbols match the current filters.
        </div>
      ) : (
        <ul className="max-h-[420px] divide-y divide-white/[0.06] overflow-y-auto">
          {items.map((sym) => {
            const isSelected = sym.id === selectedSymbolId;
            return (
              <li key={sym.id}>
                <button
                  type="button"
                  onClick={() => onSelectSymbol(sym.id)}
                  aria-pressed={isSelected}
                  className={cn(
                    "w-full px-4 py-3 text-left transition-colors focus-visible:outline-2 focus-visible:outline-[#0A84FF]",
                    isSelected ? "bg-[#0A84FF]/12" : "hover:bg-white/[0.03]"
                  )}
                >
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex min-w-0 items-center gap-2">
                      <span className="shrink-0 rounded border border-white/[0.1] bg-white/[0.05] px-1.5 py-0.5 font-mono text-[10px] text-[#A1A1A6]">
                        {sym.kind}
                      </span>
                      <span className="truncate font-mono text-xs font-medium text-[#F5F5F7]">
                        {sym.canonicalSignature ?? sym.simpleName}
                      </span>
                    </div>
                    <span className="shrink-0 font-mono text-[10px] tabular-nums text-[#6E6E73]">
                      L{sym.span.startLine}–{sym.span.endLine}
                    </span>
                  </div>

                  <div className="mt-1 flex flex-wrap items-center gap-x-2 gap-y-0.5 font-mono text-[11px] text-[#6E6E73]">
                    <span className="truncate">{sym.filePath}</span>
                    {sym.parentQualifiedName ? (
                      <>
                        <span>·</span>
                        <span className="truncate text-[#A1A1A6]">in {sym.parentQualifiedName}</span>
                      </>
                    ) : null}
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
    </section>
  );
}
