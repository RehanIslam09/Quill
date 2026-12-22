"use client";

import { ArrowRight, GitFork } from "lucide-react";
import { cn } from "@/lib/utils/cn";
import type { ReferenceDirection, SymbolDependencies, SymbolDependencyEdge } from "@/types/quill";

const EDGE_TYPES = ["CALLS", "EXTENDS", "IMPLEMENTS", "IMPORTS", "TESTS", "DEPENDS_ON"] as const;

function EdgeCard({
  edge,
  direction,
  onSelectSymbol,
}: {
  edge: SymbolDependencyEdge;
  direction: "incoming" | "outgoing";
  onSelectSymbol: (symbolId: string) => void;
}) {
  const peer = direction === "outgoing" ? edge.targetSymbol : edge.sourceSymbol;

  return (
    <div className="rounded-xl border border-white/[0.08] bg-black/50 p-3.5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2">
          <span className="rounded bg-[#0A84FF]/15 px-2 py-0.5 font-mono text-[10px] font-medium text-[#0A84FF]">
            {edge.edgeType}
          </span>
          <button
            type="button"
            onClick={() => onSelectSymbol(peer.id)}
            className="truncate text-left font-mono text-xs font-medium text-[#F5F5F7] underline-offset-2 hover:text-[#0A84FF] hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
          >
            {peer.canonicalSignature ?? peer.qualifiedName}
          </button>
        </div>

        <div className="flex items-center gap-2 font-mono text-[10px] text-[#A1A1A6]">
          <span>{edge.provenance}</span>
          <span>·</span>
          <span className="tabular-nums">conf {edge.confidence.toFixed(2)}</span>
          <span>·</span>
          <span className="tabular-nums">w {edge.weight.toFixed(2)}</span>
        </div>
      </div>

      <p className="mt-1 truncate font-mono text-[11px] text-[#6E6E73]">
        {peer.kind} · {peer.filePath}:{peer.startLine}–{peer.endLine}
      </p>

      {edge.evidenceSpans.length > 0 ? (
        <div className="mt-2.5 space-y-1 border-t border-white/[0.06] pt-2">
          <p className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
            Supporting evidence ({edge.evidenceSpans.length})
          </p>
          {edge.evidenceSpans.map((span) => (
            <div
              key={span.referenceId}
              className="flex flex-wrap items-center justify-between gap-2 font-mono text-[11px] text-[#A1A1A6]"
            >
              <span>
                {span.sourceFilePath}:{span.startLine}:{span.startColumn}–{span.endLine}:
                {span.endColumn}
              </span>
              <span className="text-[#6E6E73]">
                {span.referenceKind} · {span.resolutionMethod} · {span.candidateTargetName}
              </span>
            </div>
          ))}
        </div>
      ) : null}
    </div>
  );
}

export function SymbolDependencyView({
  dependencies,
  loading,
  error,
  direction,
  edgeType,
  onChangeDirection,
  onChangeEdgeType,
  onSelectSymbol,
  onRetry,
}: {
  dependencies: SymbolDependencies | null;
  loading: boolean;
  error: string | null;
  direction: ReferenceDirection;
  edgeType: string;
  onChangeDirection: (next: ReferenceDirection) => void;
  onChangeEdgeType: (next: string) => void;
  onSelectSymbol: (symbolId: string) => void;
  onRetry: () => void;
}) {
  return (
    <section
      aria-labelledby="direct-deps-heading"
      className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-5"
    >
      <div className="flex flex-col gap-3 border-b border-white/[0.08] pb-4 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h3 id="direct-deps-heading" className="text-sm font-medium text-[#F5F5F7]">
            Direct 1-Hop Dependencies
          </h3>
          <p className="mt-0.5 text-xs text-[#6E6E73]">
            Persisted version-scoped edges backed by resolved reference spans.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <div role="group" aria-label="Dependency direction filter" className="flex rounded-lg border border-white/[0.1] p-0.5">
            {(["ALL", "OUTGOING", "INCOMING"] as const).map((dir) => (
              <button
                key={dir}
                type="button"
                onClick={() => onChangeDirection(dir)}
                className={cn(
                  "rounded-md px-2.5 py-1 font-mono text-[11px] transition-colors",
                  direction === dir
                    ? "bg-white/[0.1] text-[#F5F5F7]"
                    : "text-[#A1A1A6] hover:text-[#F5F5F7]"
                )}
              >
                {dir === "ALL" ? "All" : dir === "OUTGOING" ? "Outgoing" : "Incoming"}
              </button>
            ))}
          </div>

          <select
            aria-label="Filter dependency edge type"
            value={edgeType}
            onChange={(e) => onChangeEdgeType(e.target.value)}
            className="rounded-lg border border-white/[0.1] bg-black px-2.5 py-1 font-mono text-[11px] text-[#F5F5F7] focus:border-[#0A84FF] focus:outline-none"
          >
            <option value="">All edge types</option>
            {EDGE_TYPES.map((type) => (
              <option key={type} value={type}>
                {type}
              </option>
            ))}
          </select>
        </div>
      </div>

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
          <div className="h-20 animate-pulse rounded-xl bg-white/[0.04]" />
          <div className="h-20 animate-pulse rounded-xl bg-white/[0.04]" />
        </div>
      ) : !dependencies || (dependencies.outgoing.length === 0 && dependencies.incoming.length === 0) ? (
        <div className="mt-4 rounded-xl border border-white/[0.06] bg-black/40 p-6 text-center">
          <GitFork className="mx-auto h-5 w-5 text-[#6E6E73]" aria-hidden="true" />
          <p className="mt-2 text-xs font-medium text-[#F5F5F7]">
            No persisted 1-hop dependency edges for this symbol
          </p>
          <p className="mt-1 text-[11px] text-[#6E6E73]">
            Only resolved internal symbol-to-symbol relationships appear here; external and unresolved
            references remain visible in the References table below.
          </p>
        </div>
      ) : (
        <div className="mt-4 space-y-4">
          {/* Clean Hub-and-Spoke Visual Layout */}
          <div
            aria-label="Direct dependency relationship graph"
            className="grid grid-cols-1 items-center gap-3 rounded-xl border border-white/[0.08] bg-black/60 p-4 md:grid-cols-[1fr_auto_1fr]"
          >
            <div className="space-y-1.5">
              <p className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
                Incoming ({dependencies.incoming.length}
                {dependencies.incomingTruncated ? "+" : ""})
              </p>
              {dependencies.incoming.length === 0 ? (
                <p className="font-mono text-[11px] text-[#6E6E73]">None</p>
              ) : (
                dependencies.incoming.map((edge) => (
                  <button
                    key={edge.id}
                    type="button"
                    onClick={() => onSelectSymbol(edge.sourceSymbol.id)}
                    className="flex w-full items-center justify-between gap-2 rounded-lg border border-white/[0.08] bg-[#0A0A0C] px-3 py-2 text-left transition-colors hover:border-[#0A84FF]/60 focus-visible:outline-2 focus-visible:outline-[#0A84FF]"
                  >
                    <span className="truncate font-mono text-[11px] text-[#F5F5F7]">
                      {edge.sourceSymbol.canonicalSignature ?? edge.sourceSymbol.simpleName}
                    </span>
                    <span className="shrink-0 font-mono text-[10px] text-[#0A84FF]">
                      {edge.edgeType}
                    </span>
                  </button>
                ))
              )}
            </div>

            <div className="flex items-center justify-center gap-2 py-1">
              <ArrowRight className="hidden h-3.5 w-3.5 text-[#6E6E73] md:block" aria-hidden="true" />
              <div className="rounded-xl border border-[#0A84FF]/40 bg-[#0A84FF]/10 px-3.5 py-2.5 text-center">
                <p className="font-mono text-[10px] text-[#0A84FF]">{dependencies.focusSymbol.kind}</p>
                <p className="mt-0.5 font-mono text-xs font-medium text-[#F5F5F7]">
                  {dependencies.focusSymbol.canonicalSignature ?? dependencies.focusSymbol.simpleName}
                </p>
              </div>
              <ArrowRight className="hidden h-3.5 w-3.5 text-[#6E6E73] md:block" aria-hidden="true" />
            </div>

            <div className="space-y-1.5">
              <p className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
                Outgoing ({dependencies.outgoing.length}
                {dependencies.outgoingTruncated ? "+" : ""})
              </p>
              {dependencies.outgoing.length === 0 ? (
                <p className="font-mono text-[11px] text-[#6E6E73]">None</p>
              ) : (
                dependencies.outgoing.map((edge) => (
                  <button
                    key={edge.id}
                    type="button"
                    onClick={() => onSelectSymbol(edge.targetSymbol.id)}
                    className="flex w-full items-center justify-between gap-2 rounded-lg border border-white/[0.08] bg-[#0A0A0C] px-3 py-2 text-left transition-colors hover:border-[#0A84FF]/60 focus-visible:outline-2 focus-visible:outline-[#0A84FF]"
                  >
                    <span className="truncate font-mono text-[11px] text-[#F5F5F7]">
                      {edge.targetSymbol.canonicalSignature ?? edge.targetSymbol.simpleName}
                    </span>
                    <span className="shrink-0 font-mono text-[10px] text-[#30D158]">
                      {edge.edgeType}
                    </span>
                  </button>
                ))
              )}
            </div>
          </div>

          {(dependencies.outgoingTruncated || dependencies.incomingTruncated) ? (
            <p className="font-mono text-[11px] text-[#FFD60A]">
              Showing up to {dependencies.limitPerDirection} edges per direction (truncated by query limit).
            </p>
          ) : null}

          {dependencies.outgoing.length > 0 ? (
            <div className="space-y-2">
              <h4 className="font-mono text-[11px] uppercase tracking-wider text-[#A1A1A6]">
                Outgoing Edges
              </h4>
              {dependencies.outgoing.map((edge) => (
                <EdgeCard
                  key={edge.id}
                  edge={edge}
                  direction="outgoing"
                  onSelectSymbol={onSelectSymbol}
                />
              ))}
            </div>
          ) : null}

          {dependencies.incoming.length > 0 ? (
            <div className="space-y-2">
              <h4 className="font-mono text-[11px] uppercase tracking-wider text-[#A1A1A6]">
                Incoming Edges
              </h4>
              {dependencies.incoming.map((edge) => (
                <EdgeCard
                  key={edge.id}
                  edge={edge}
                  direction="incoming"
                  onSelectSymbol={onSelectSymbol}
                />
              ))}
            </div>
          ) : null}
        </div>
      )}
    </section>
  );
}
