"use client";

import type { SymbolDetail } from "@/types/quill";

function MetadataList({ label, items }: { label: string; items: string[] }) {
  return (
    <div>
      <dt className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">{label}</dt>
      <dd className="mt-1">
        {items.length === 0 ? (
          <span className="font-mono text-xs text-[#6E6E73]">—</span>
        ) : (
          <div className="flex flex-wrap gap-1.5">
            {items.map((item) => (
              <span
                key={item}
                className="rounded-md border border-white/[0.1] bg-white/[0.04] px-2 py-0.5 font-mono text-[11px] text-[#F5F5F7]"
              >
                {item}
              </span>
            ))}
          </div>
        )}
      </dd>
    </div>
  );
}

export function SymbolDetailInspector({
  symbol,
  loading,
  error,
  onSelectSymbol,
  onRetry,
}: {
  symbol: SymbolDetail | null;
  loading: boolean;
  error: string | null;
  onSelectSymbol: (symbolId: string) => void;
  onRetry: () => void;
}) {
  if (error) {
    return (
      <section className="rounded-2xl border border-[#FF453A]/25 bg-[#FF453A]/10 p-5 text-xs">
        <div role="alert" className="flex items-center justify-between gap-3">
          <span className="text-[#FF453A]">{error}</span>
          <button
            type="button"
            onClick={onRetry}
            className="rounded-full border border-white/[0.15] px-3 py-1 text-[#F5F5F7] hover:bg-white/[0.08]"
          >
            Retry
          </button>
        </div>
      </section>
    );
  }

  if (loading) {
    return (
      <section className="space-y-3 rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-5">
        <div className="h-5 w-1/2 animate-pulse rounded bg-white/[0.06]" />
        <div className="h-4 w-3/4 animate-pulse rounded bg-white/[0.04]" />
        <div className="h-24 animate-pulse rounded bg-white/[0.03]" />
      </section>
    );
  }

  if (!symbol) {
    return null;
  }

  return (
    <section
      aria-labelledby="symbol-detail-heading"
      className="rounded-2xl border border-white/[0.08] bg-[#0A0A0C] p-5"
    >
      <div className="border-b border-white/[0.08] pb-4">
        <div className="flex flex-wrap items-center gap-2">
          <span className="rounded border border-[#0A84FF]/30 bg-[#0A84FF]/15 px-2 py-0.5 font-mono text-[10px] font-medium text-[#0A84FF]">
            {symbol.kind}
          </span>
          {symbol.visibility ? (
            <span className="rounded border border-white/[0.1] bg-white/[0.04] px-2 py-0.5 font-mono text-[10px] text-[#A1A1A6]">
              {symbol.visibility}
            </span>
          ) : null}
          <span className="rounded border border-white/[0.1] bg-white/[0.04] px-2 py-0.5 font-mono text-[10px] text-[#A1A1A6]">
            {symbol.extractionStatus}
          </span>
          <span className="rounded border border-white/[0.1] bg-white/[0.04] px-2 py-0.5 font-mono text-[10px] text-[#6E6E73]">
            {symbol.resolutionSource}
          </span>
          {symbol.isTest ? (
            <span className="rounded border border-[#FFD60A]/25 bg-[#FFD60A]/10 px-2 py-0.5 font-mono text-[10px] text-[#FFD60A]">
              TEST SYMBOL
            </span>
          ) : null}
        </div>

        <h3
          id="symbol-detail-heading"
          className="mt-2 break-all font-mono text-base font-medium text-[#F5F5F7]"
        >
          {symbol.canonicalSignature ?? symbol.qualifiedName}
        </h3>
        <p className="mt-0.5 break-all font-mono text-xs text-[#A1A1A6]">{symbol.qualifiedName}</p>
        {symbol.signature ? (
          <pre className="mt-2.5 overflow-x-auto rounded-lg border border-white/[0.08] bg-black px-3 py-2 font-mono text-xs text-[#F5F5F7]">
            {symbol.signature}
          </pre>
        ) : null}
      </div>

      <dl className="mt-4 grid grid-cols-1 gap-4 sm:grid-cols-2">
        <div>
          <dt className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
            Semantic Identity ({symbol.identityVersion})
          </dt>
          <dd className="mt-1 break-all font-mono text-xs text-[#F5F5F7]">{symbol.symbolKey}</dd>
        </div>

        <div>
          <dt className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
            Source Location
          </dt>
          <dd className="mt-1 font-mono text-xs text-[#F5F5F7]">
            {symbol.filePath}:{symbol.span.startLine}–{symbol.span.endLine}
            {symbol.span.startByte !== null && symbol.span.endByte !== null ? (
              <span className="ml-2 text-[#6E6E73]">
                (bytes {symbol.span.startByte}–{symbol.span.endByte})
              </span>
            ) : null}
          </dd>
        </div>

        <div>
          <dt className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
            Parent Symbol
          </dt>
          <dd className="mt-1 font-mono text-xs">
            {symbol.parentSymbolId && symbol.parentQualifiedName ? (
              <button
                type="button"
                onClick={() => onSelectSymbol(symbol.parentSymbolId!)}
                className="text-left text-[#0A84FF] underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-[#0A84FF]"
              >
                {symbol.parentQualifiedName}
              </button>
            ) : (
              <span className="text-[#6E6E73]">Top-level declaration</span>
            )}
          </dd>
        </div>

        <div>
          <dt className="font-mono text-[10px] uppercase tracking-wider text-[#6E6E73]">
            Return Type
          </dt>
          <dd className="mt-1 font-mono text-xs text-[#F5F5F7]">{symbol.returnType ?? "—"}</dd>
        </div>

        <MetadataList label="Modifiers" items={symbol.modifiers} />
        <MetadataList label="Annotations" items={symbol.annotations} />
        <MetadataList label="Type Parameters" items={symbol.typeParameters} />
        <MetadataList label="Throws" items={symbol.throwsTypes} />
        <MetadataList label="Extends" items={symbol.extendsTypes} />
        <MetadataList label="Implements" items={symbol.implementsTypes} />
      </dl>
    </section>
  );
}
