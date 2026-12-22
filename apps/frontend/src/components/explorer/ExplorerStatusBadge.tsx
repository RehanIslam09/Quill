"use client";

import { AlertCircle, CheckCircle2, Clock, HelpCircle, Loader2, ShieldAlert } from "lucide-react";
import { cn } from "@/lib/utils/cn";
import type { IndexStatus, ReferenceResolutionStatus } from "@/types/quill";

const INDEX_STYLE: Record<IndexStatus, string> = {
  READY: "bg-[#30D158]/15 text-[#30D158] border-[#30D158]/25",
  INDEXING: "bg-[#0A84FF]/15 text-[#0A84FF] border-[#0A84FF]/25",
  PARTIAL: "bg-[#FFD60A]/15 text-[#FFD60A] border-[#FFD60A]/25",
  FAILED: "bg-[#FF453A]/15 text-[#FF453A] border-[#FF453A]/25",
  PENDING: "bg-white/[0.06] text-[#A1A1A6] border-white/[0.1]",
};

export function IndexStatusBadge({ status }: { status: IndexStatus | null }) {
  if (!status) {
    return (
      <span className="inline-flex items-center gap-1.5 rounded-full border border-white/[0.1] bg-white/[0.05] px-2.5 py-0.5 font-mono text-[11px] text-[#A1A1A6]">
        <Clock className="h-3 w-3" aria-hidden="true" />
        UNINDEXED
      </span>
    );
  }
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 font-mono text-[11px]",
        INDEX_STYLE[status]
      )}
    >
      {status === "READY" ? <CheckCircle2 className="h-3 w-3" aria-hidden="true" /> : null}
      {status === "INDEXING" ? <Loader2 className="h-3 w-3 animate-spin" aria-hidden="true" /> : null}
      {status === "FAILED" || status === "PARTIAL" ? (
        <AlertCircle className="h-3 w-3" aria-hidden="true" />
      ) : null}
      {status === "PENDING" ? <Clock className="h-3 w-3" aria-hidden="true" /> : null}
      {status}
    </span>
  );
}

const REF_STYLE: Record<ReferenceResolutionStatus, { classes: string; label: string }> = {
  RESOLVED: {
    classes: "bg-[#30D158]/15 text-[#30D158] border-[#30D158]/25",
    label: "RESOLVED",
  },
  UNRESOLVED: {
    classes: "bg-[#FF453A]/15 text-[#FF453A] border-[#FF453A]/25",
    label: "UNRESOLVED",
  },
  AMBIGUOUS: {
    classes: "bg-[#FFD60A]/15 text-[#FFD60A] border-[#FFD60A]/25",
    label: "AMBIGUOUS",
  },
  EXTERNAL: {
    classes: "bg-[#0A84FF]/15 text-[#0A84FF] border-[#0A84FF]/25",
    label: "EXTERNAL",
  },
  UNSUPPORTED: {
    classes: "bg-white/[0.06] text-[#A1A1A6] border-white/[0.12]",
    label: "UNSUPPORTED",
  },
};

export function ReferenceStatusBadge({ status }: { status: ReferenceResolutionStatus }) {
  const cfg = REF_STYLE[status];
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1 rounded-full border px-2 py-0.5 font-mono text-[10px] font-medium",
        cfg.classes
      )}
    >
      {status === "RESOLVED" ? <CheckCircle2 className="h-2.5 w-2.5" aria-hidden="true" /> : null}
      {status === "UNRESOLVED" ? <AlertCircle className="h-2.5 w-2.5" aria-hidden="true" /> : null}
      {status === "AMBIGUOUS" ? <HelpCircle className="h-2.5 w-2.5" aria-hidden="true" /> : null}
      {status === "EXTERNAL" || status === "UNSUPPORTED" ? (
        <ShieldAlert className="h-2.5 w-2.5" aria-hidden="true" />
      ) : null}
      {cfg.label}
    </span>
  );
}

export function formatTimestamp(iso: string | null): string {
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
