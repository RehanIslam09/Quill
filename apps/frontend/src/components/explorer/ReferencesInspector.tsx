"use client";

import { ChevronLeft, ChevronRight } from "lucide-react";
import { ReferenceStatusBadge } from "@/components/explorer/ExplorerStatusBadge";
import type {
  PagedResponse,
  ReferenceDirection,
  ReferenceResolutionStatus,
  SymbolReference,
  SymbolReferenceSummary,
} from "@/types/quill";

const STATUS_OPTIONS: ReferenceResolutionStatus[] = [
  "RESOLVED",
  "UNRESOLVED",
  "AMBIGUOUS",
  "EXTERNAL",
  "UNSUPPORTED",
];

const KIND_OPTIONS = [
  "CALL",
  "CONSTRUCTOR_CALL",
  "FIELD_ACCESS",
  "TYPE_REF",
  "IMPORT",
  "EXTENDS",
  "IMPLEMENTS",
  "ANNOTATION",
  "THROWS",
  "METHOD_REF",
] as const;

export function ReferencesInspector({
  summary,
  summaryLoading,
  summaryError,
  referencesPage,
  loading,
  error,
  directionFilter,
  statusFilter,
  kindFilter,
  onDirectionChange,
  onStatusChange,
  onKindChange,
  onSelectSymbol,
  onPageChange,
  onRetry,
}: {
  summary: SymbolReferenceSummary | null;
  summaryLoading: boolean;
  summaryError: string | null;
  referencesPage: PagedResponse<SymbolReference> | null;
  loading: boolean;
  error: string | null;
  directionFilter: ReferenceDirection;
  statusFilter: "" | ReferenceResolutionStatus;
  kindFilter: string;
  onDirectionChange: (direction: ReferenceDirection) => void;
  onStatusChange: (status: "" | ReferenceResolutionStatus) => void;
  onKindChange: (kind: string) => void;
  onSelectSymbol: (symbolId: string) => void;
  onPageChange: (nextPage: number) => void;
  onRetry: () => void;
}) {
  const items = referencesPage?.items ?? [];
  const totalItems = referencesPage?.totalItems ?? 0;
  const page = referencesPage?.page ?? 0;
  const totalPages = referencesPage?.totalPages ?? 0;

  return (
    <section
      aria-labelledby="references-inspector-heading"
      className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-5"
    >
      <div className="flex flex-col gap-3 border-b border-white/[0.08] pb-4 lg:flex-row lg:items-center lg:justify-between">
        <div>
          <h3 id="references-inspector-heading" className="text-sm font-medium text-[#F5F5F7]">
            Symbol References
          </h3>
          <p className="mt-0.5 text-xs text-[#6E6E73]">
            Complete outgoing and incoming reference ledger, including unresolved and external items.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <select
            aria-label="Filter references by direction"
            value={directionFilter}
            onChange={(e) => onDirectionChange(e.target.value as ReferenceDirection)}
            className="rounded-lg border border-white/[0.1] bg-black px-2.5 py-1.5 font-mono text-[11px] text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none"
          >
            <option value="ALL">Outgoing + Incoming</option>
            <option value="OUTGOING">Outgoing only</option>
            <option value="INCOMING">Incoming only</option>
          </select>

          <select
            aria-label="Filter references by resolution status"
            value={statusFilter}
            onChange={(e) =>
              onStatusChange(e.target.value as "" | ReferenceResolutionStatus)
            }
            className="rounded-lg border border-white/[0.1] bg-black px-2.5 py-1.5 font-mono text-[11px] text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none"
          >
            <option value="">All statuses</option>
            {STATUS_OPTIONS.map((status) => (
              <option key={status} value={status}>
                {status}
              </option>
            ))}
          </select>

          <select
            aria-label="Filter references by reference kind"
            value={kindFilter}
            onChange={(e) => onKindChange(e.target.value)}
            className="rounded-lg border border-white/[0.1] bg-black px-2.5 py-1.5 font-mono text-[11px] text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none"
          >
            <option value="">All kinds</option>
            {KIND_OPTIONS.map((kind) => (
              <option key={kind} value={kind}>
                {kind}
              </option>
            ))}
          </select>
        </div>
      </div>

      {/* Reference Summary Strip */}
      {summaryError ? (
        <p className="mt-3 text-xs text-[#FF453A]">{summaryError}</p>
      ) : summaryLoading ? (
        <div className="mt-3 h-10 animate-pulse rounded-lg bg-white/[0.04]" />
      ) : summary ? (
        <div className="mt-4 grid grid-cols-1 gap-3 rounded-xl border border-white/[0.06] bg-black/40 p-3.5 sm:grid-cols-2">
          <div>
            <p className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
              Outgoing ({summary.outgoing.total})
            </p>
            <div className="mt-1.5 flex flex-wrap gap-1.5">
              {STATUS_OPTIONS.map((status) => {
                const count = summary.outgoing.byResolutionStatus[status] ?? 0;
                if (count === 0) {
                  return null;
                }
                return (
                  <span
                    key={status}
                    className="rounded border border-white/[0.08] bg-[#0A0A0C] px-2 py-0.5 font-mono text-[10px] text-[#A1A1A6]"
                  >
                    {status}: {count}
                  </span>
                );
              })}
              {summary.outgoing.total === 0 ? (
                <span className="font-mono text-[11px] text-[#6E6E73]">No outgoing references</span>
              ) : null}
            </div>
          </div>

          <div>
            <p className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
              Incoming ({summary.incoming.total})
            </p>
            <div className="mt-1.5 flex flex-wrap gap-1.5">
              {STATUS_OPTIONS.map((status) => {
                const count = summary.incoming.byResolutionStatus[status] ?? 0;
                if (count === 0) {
                  return null;
                }
                return (
                  <span
                    key={status}
                    className="rounded border border-white/[0.08] bg-[#0A0A0C] px-2 py-0.5 font-mono text-[10px] text-[#A1A1A6]"
                  >
                    {status}: {count}
                  </span>
                );
              })}
              {summary.incoming.total === 0 ? (
                <span className="font-mono text-[11px] text-[#6E6E73]">No incoming references</span>
              ) : null}
            </div>
          </div>
        </div>
      ) : null}

      {error ? (
        <div role="alert" className="mt-4 flex items-center justify-between gap-3 rounded-xl border border-[#FF453A]/25 bg-[#FF453A]/10 px-4 py-3 text-xs">
          <span className="text-[#FF453A]">{error}</span>
          <button
            type="button"
            onClick={onRetry}
            className="rounded-full border border-white/[0.15] px-3 py-1 text-[#F5F5F7] hover:bg-white/[0.08]"
          >
            Retry
          </button>
        </div>
      ) : loading ? (
        <div className="mt-4 space-y-2">
          {[1, 2, 3].map((row) => (
            <div key={row} className="h-14 animate-pulse rounded-lg bg-white/[0.04]" />
          ))}
        </div>
      ) : items.length === 0 ? (
        <div className="mt-4 rounded-xl border border-white/[0.06] bg-black/40 p-6 text-center text-xs text-[#6E6E73]">
          No references match the selected filters.
        </div>
      ) : (
        <div className="mt-4 divide-y divide-white/[0.06] rounded-xl border border-white/[0.08] bg-black/40">
          {items.map((ref) => (
            <div key={`${ref.id}-${ref.direction}`} className="px-4 py-3 text-xs">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="rounded border border-white/[0.1] bg-white/[0.04] px-2 py-0.5 font-mono text-[10px] text-[#A1A1A6]">
                    {ref.direction}
                  </span>
                  <ReferenceStatusBadge status={ref.resolutionStatus} />
                  <span className="font-mono text-[11px] font-medium text-[#F5F5F7]">
                    {ref.referenceKind}
                  </span>
                  <span className="font-mono text-[11px] text-[#A1A1A6]">
                    {ref.qualifier ? `${ref.qualifier}.` : ""}
                    {ref.candidateTargetName}
                  </span>
                </div>

                <span className="font-mono text-[10px] text-[#6E6E73]">
                  {ref.resolutionMethod} · {ref.provenance}
                </span>
              </div>

              <div className="mt-1.5 flex flex-wrap items-center gap-x-4 gap-y-1 font-mono text-[11px] text-[#A1A1A6]">
                <span>
                  {ref.sourceFilePath}:{ref.span.startLine}
                  {ref.span.startColumn !== null ? `:${ref.span.startColumn}` : ""}
                </span>

                {ref.direction === "OUTGOING" && ref.targetSymbol ? (
                  <span>
                    Target:{" "}
                    <button
                      type="button"
                      onClick={() => onSelectSymbol(ref.targetSymbol!.id)}
                      className="text-[#0A84FF] underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-[#0A84FF]"
                    >
                      {ref.targetSymbol.canonicalSignature ?? ref.targetSymbol.qualifiedName}
                    </button>
                  </span>
                ) : null}

                {ref.direction === "INCOMING" && ref.sourceSymbol ? (
                  <span>
                    From:{" "}
                    <button
                      type="button"
                      onClick={() => onSelectSymbol(ref.sourceSymbol!.id)}
                      className="text-[#0A84FF] underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-[#0A84FF]"
                    >
                      {ref.sourceSymbol.canonicalSignature ?? ref.sourceSymbol.qualifiedName}
                    </button>
                  </span>
                ) : null}

                {ref.externalFqn ? (
                  <span className="text-[#0A84FF]">External: {ref.externalFqn}</span>
                ) : null}

                {ref.diagnosticCode ? (
                  <span className="text-[#FFD60A]">Diagnostic: {ref.diagnosticCode}</span>
                ) : null}
              </div>

              {ref.candidateTargetSymbolKeys.length > 0 ? (
                <p className="mt-1 font-mono text-[10px] text-[#6E6E73]">
                  Ambiguous candidates: {ref.candidateTargetSymbolKeys.join(", ")}
                </p>
              ) : null}
            </div>
          ))}
        </div>
      )}

      {totalPages > 1 ? (
        <div className="mt-3 flex items-center justify-between font-mono text-[11px] text-[#A1A1A6]">
          <span>
            {totalItems} references · Page {page + 1} / {totalPages}
          </span>
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              disabled={page <= 0}
              onClick={() => onPageChange(Math.max(0, page - 1))}
              className="inline-flex items-center gap-1 rounded-md border border-white/[0.1] px-2.5 py-1 text-[11px] text-[#F5F5F7] hover:bg-white/[0.05] disabled:opacity-40"
            >
              <ChevronLeft className="h-3 w-3" aria-hidden="true" />
              Prev
            </button>
            <button
              type="button"
              disabled={page + 1 >= totalPages}
              onClick={() => onPageChange(page + 1)}
              className="inline-flex items-center gap-1 rounded-md border border-white/[0.1] px-2.5 py-1 text-[11px] text-[#F5F5F7] hover:bg-white/[0.05] disabled:opacity-40"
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
