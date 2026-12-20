"use client";

import { useEffect, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import {
  AlertTriangle,
  CheckCircle2,
  GitCommitHorizontal,
  Network,
  Pause,
  Play,
  ShieldAlert,
  Sparkles,
} from "lucide-react";
import { cn } from "@/lib/utils/cn";

type TokenKind =
  | "plain"
  | "keyword"
  | "type"
  | "method"
  | "annotation"
  | "string"
  | "comment"
  | "added"
  | "removed"
  | "danger"
  | "safe";

interface CodeToken {
  text: string;
  kind?: TokenKind;
  highlight?: "danger" | "safe" | "accent";
}

interface CodeLine {
  lineNumber: number;
  marker?: "+" | "-" | "~";
  tone?: "danger" | "safe" | "neutral";
  tokens: CodeToken[];
}

interface FixStage {
  id: "broken" | "trace" | "fixed";
  label: string;
  badge: string;
  tone: "danger" | "warning" | "safe";
  windowSubtitle: string;
  problemTitle: string;
  problemDetail: string;
  fixTitle: string;
  fixDetail: string;
  lines: CodeLine[];
}

interface ShowcaseTab {
  id: string;
  label: string;
  title: string;
  subtitle: string;
  footerMeta: string;
  icon: typeof GitCommitHorizontal;
  stages: FixStage[];
}

const TOKEN_COLOR: Record<TokenKind, string> = {
  plain: "text-[#D4D4D8]",
  keyword: "text-[#FF7AB2]",
  type: "text-[#67D4FF]",
  method: "text-[#9CDCFE]",
  annotation: "text-[#FFD60A]",
  string: "text-[#7CE38B]",
  comment: "text-[#6E6E73] italic",
  added: "text-[#32D74B]",
  removed: "text-[#FF6961]",
  danger: "text-[#FF6961] font-medium",
  safe: "text-[#32D74B] font-medium",
};

const SHOWCASE_TABS: ShowcaseTab[] = [
  {
    id: "diff",
    label: "1. Pull request diff",
    title: "OrderService.java",
    subtitle: "feat/async-checkout · AST Symbol Analysis",
    footerMeta: "src/main/java/dev/orders/OrderService.java · Java 21 · Tree-sitter + SCIP",
    icon: GitCommitHorizontal,
    stages: [
      {
        id: "broken",
        label: "Broken Diff",
        badge: "Breaking Signature · Thread Leak",
        tone: "danger",
        windowSubtitle: "OrderService.java · Broken Commit",
        problemTitle: "What is broken",
        problemDetail:
          "Changing checkout() to CompletableFuture<OrderReceipt> breaks CheckoutController.submit() and detaches @Transactional inside supplyAsync(), risking un-rolled-back inventory locks.",
        fixTitle: "How Quill fixes it",
        fixDetail:
          "Scanning 2-hop SCIP callers to isolate the synchronous contract while preserving explicit transaction boundaries.",
        lines: [
          {
            lineNumber: 54,
            tone: "neutral",
            tokens: [{ text: "@Transactional", kind: "annotation" }],
          },
          {
            lineNumber: 55,
            marker: "-",
            tone: "danger",
            tokens: [
              { text: "public ", kind: "keyword" },
              { text: "OrderReceipt ", kind: "type" },
              { text: "checkout", kind: "method" },
              { text: "(", kind: "plain" },
              { text: "CheckoutRequest ", kind: "type" },
              { text: "req) {", kind: "plain" },
            ],
          },
          {
            lineNumber: 55,
            marker: "+",
            tone: "danger",
            tokens: [
              { text: "public ", kind: "keyword" },
              { text: "CompletableFuture", kind: "danger", highlight: "danger" },
              { text: "<OrderReceipt> ", kind: "type" },
              { text: "checkout", kind: "method" },
              { text: "(", kind: "plain" },
              { text: "CheckoutRequest ", kind: "type" },
              { text: "req) {", kind: "plain" },
            ],
          },
          {
            lineNumber: 56,
            marker: "+",
            tone: "danger",
            tokens: [
              { text: "  return ", kind: "keyword" },
              { text: "CompletableFuture", kind: "type" },
              { text: ".", kind: "plain" },
              { text: "supplyAsync", kind: "danger", highlight: "danger" },
              { text: "(() -> {", kind: "plain" },
            ],
          },
          {
            lineNumber: 57,
            marker: "+",
            tone: "neutral",
            tokens: [
              { text: "    var ", kind: "keyword" },
              { text: "res = inventoryService.", kind: "plain" },
              { text: "reserve", kind: "method" },
              { text: "(req.items());", kind: "plain" },
            ],
          },
          {
            lineNumber: 58,
            marker: "+",
            tone: "neutral",
            tokens: [
              { text: "    return ", kind: "keyword" },
              { text: "paymentService.", kind: "plain" },
              { text: "authorize", kind: "method" },
              { text: "(req.total(), res);", kind: "plain" },
            ],
          },
          {
            lineNumber: 59,
            marker: "+",
            tone: "neutral",
            tokens: [{ text: "  });", kind: "plain" }],
          },
          {
            lineNumber: 60,
            tone: "neutral",
            tokens: [{ text: "}", kind: "plain" }],
          },
          {
            lineNumber: 62,
            tone: "neutral",
            tokens: [
              { text: "private ", kind: "keyword" },
              { text: "OrderReceipt ", kind: "type" },
              { text: "executeCheckout", kind: "method" },
              { text: "(CheckoutRequest req) {", kind: "plain" },
            ],
          },
          {
            lineNumber: 63,
            tone: "neutral",
            tokens: [
              { text: "  return ", kind: "keyword" },
              { text: "orderRepo.save", kind: "method" },
              { text: "(Order.from(req));", kind: "plain" },
            ],
          },
          {
            lineNumber: 64,
            tone: "neutral",
            tokens: [{ text: "}", kind: "plain" }],
          },
        ],
      },
      {
        id: "trace",
        label: "Quill Trace",
        badge: "Tracing 4 Symbols · 2 Hops",
        tone: "warning",
        windowSubtitle: "OrderService.java · Quill AST + Graph Guardrail",
        problemTitle: "Root cause verified",
        problemDetail:
          "CheckoutController:L37 expects OrderReceipt synchronously, while @Transactional proxies bind JDBC connections to the calling thread — never ForkJoinPool workers.",
        fixTitle: "Synthesizing safe overload",
        fixDetail:
          "Quill keeps checkout() transactional & synchronous for existing callers and extracts executeCheckout(req) wrapped with TransactionTemplate for checkoutAsync().",
        lines: [
          {
            lineNumber: 37,
            tone: "danger",
            tokens: [
              { text: "// CheckoutController.java:L37 — compile mismatch", kind: "comment" },
            ],
          },
          {
            lineNumber: 38,
            tone: "danger",
            tokens: [
              { text: "OrderReceipt ", kind: "type", highlight: "danger" },
              { text: "receipt = orderService.", kind: "plain" },
              { text: "checkout", kind: "method" },
              { text: "(request);", kind: "plain" },
            ],
          },
          {
            lineNumber: 54,
            tone: "neutral",
            tokens: [
              { text: "// Guardrail: @Transactional boundary lost across worker thread", kind: "comment" },
            ],
          },
          {
            lineNumber: 55,
            tone: "neutral",
            tokens: [
              { text: "txTemplate.", kind: "plain" },
              { text: "execute", kind: "method", highlight: "accent" },
              { text: "(status -> ", kind: "plain" },
              { text: "executeCheckout", kind: "method" },
              { text: "(req));", kind: "plain" },
            ],
          },
          {
            lineNumber: 57,
            tone: "neutral",
            tokens: [
              { text: "// Preserves JDBC transaction scope & callers", kind: "comment" },
            ],
          },
          {
            lineNumber: 58,
            tone: "safe",
            tokens: [
              { text: "public ", kind: "keyword" },
              { text: "OrderReceipt ", kind: "safe" },
              { text: "checkout", kind: "method" },
              { text: "(CheckoutRequest req) {", kind: "plain" },
            ],
          },
          {
            lineNumber: 59,
            tone: "safe",
            tokens: [
              { text: "  return ", kind: "keyword" },
              { text: "executeCheckout", kind: "method" },
              { text: "(req);", kind: "plain" },
            ],
          },
          {
            lineNumber: 60,
            tone: "neutral",
            tokens: [{ text: "}", kind: "plain" }],
          },
        ],
      },
      {
        id: "fixed",
        label: "Quill Fix",
        badge: "Verified Safe · 0 Broken Callers",
        tone: "safe",
        windowSubtitle: "OrderService.java · Suggested Patch",
        problemTitle: "Contract preserved",
        problemDetail:
          "Synchronous checkout() keeps existing callers green while exposing an explicit async variant with deterministic transaction propagation.",
        fixTitle: "Patch ready to apply",
        fixDetail:
          "Zero caller compilation errors, atomic DB rollback restored via TransactionTemplate, and OrderServiceTest continues passing without regression.",
        lines: [
          {
            lineNumber: 54,
            tone: "safe",
            tokens: [{ text: "@Transactional", kind: "annotation" }],
          },
          {
            lineNumber: 55,
            marker: "+",
            tone: "safe",
            tokens: [
              { text: "public ", kind: "keyword" },
              { text: "OrderReceipt ", kind: "safe", highlight: "safe" },
              { text: "checkout", kind: "method" },
              { text: "(", kind: "plain" },
              { text: "CheckoutRequest ", kind: "type" },
              { text: "req) {", kind: "plain" },
            ],
          },
          {
            lineNumber: 56,
            marker: "+",
            tone: "safe",
            tokens: [
              { text: "  return ", kind: "keyword" },
              { text: "executeCheckout", kind: "method" },
              { text: "(req);", kind: "plain" },
            ],
          },
          {
            lineNumber: 57,
            tone: "neutral",
            tokens: [{ text: "}", kind: "plain" }],
          },
          {
            lineNumber: 59,
            marker: "+",
            tone: "safe",
            tokens: [
              { text: "public ", kind: "keyword" },
              { text: "CompletableFuture", kind: "type" },
              { text: "<OrderReceipt> ", kind: "type" },
              { text: "checkoutAsync", kind: "safe", highlight: "safe" },
              { text: "(", kind: "plain" },
              { text: "CheckoutRequest ", kind: "type" },
              { text: "req) {", kind: "plain" },
            ],
          },
          {
            lineNumber: 60,
            marker: "+",
            tone: "safe",
            tokens: [
              { text: "  return ", kind: "keyword" },
              { text: "CompletableFuture.", kind: "plain" },
              { text: "supplyAsync", kind: "method" },
              { text: "(() ->", kind: "plain" },
              { text: "\n    txTemplate.", kind: "plain" },
              { text: "execute", kind: "safe", highlight: "safe" },
              { text: "(_s -> executeCheckout(req)));", kind: "plain" },
            ],
          },
          {
            lineNumber: 61,
            tone: "neutral",
            tokens: [{ text: "}", kind: "plain" }],
          },
        ],
      },
    ],
  },
  {
    id: "graph",
    label: "2. Dependency graph",
    title: "2-Hop Blast Radius",
    subtitle: "SCIP Java + Derived Call Graph",
    footerMeta: "PostgreSQL Recursive CTE · 4 edges traversed across 2 modules",
    icon: Network,
    stages: [
      {
        id: "broken",
        label: "Impacted Edges",
        badge: "1 Breaking Caller",
        tone: "danger",
        windowSubtitle: "BlastRadiusGraph · Upstream & Downstream",
        problemTitle: "Broken call chain",
        problemDetail:
          "SCIP reverse edges expose CheckoutController.submit() calling OrderService.checkout(), plus 2 transactional downstream services inside the same unit of work.",
        fixTitle: "How Quill isolates impact",
        fixDetail:
          "Quill expands caller-callee edges in PostgreSQL to locate every caller impacted before CI even runs.",
        lines: [
          {
            lineNumber: 1,
            tone: "danger",
            tokens: [
              { text: "CheckoutController.submit()", kind: "method" },
              { text: " -[", kind: "plain" },
              { text: "BREAKING_CALL", kind: "danger", highlight: "danger" },
              { text: "]-> ", kind: "plain" },
              { text: "OrderService.checkout()", kind: "type" },
            ],
          },
          {
            lineNumber: 2,
            tone: "neutral",
            tokens: [
              { text: "OrderService.checkout()   ", kind: "method" },
              { text: " -[", kind: "plain" },
              { text: "TX_REQUIRED", kind: "annotation", highlight: "accent" },
              { text: "]---> ", kind: "plain" },
              { text: "InventoryService.reserve()", kind: "type" },
            ],
          },
          {
            lineNumber: 3,
            tone: "neutral",
            tokens: [
              { text: "OrderService.checkout()   ", kind: "method" },
              { text: " -[", kind: "plain" },
              { text: "TX_REQUIRED", kind: "annotation", highlight: "accent" },
              { text: "]---> ", kind: "plain" },
              { text: "PaymentService.authorize()", kind: "type" },
            ],
          },
          {
            lineNumber: 4,
            tone: "neutral",
            tokens: [
              { text: "OrderServiceTest          ", kind: "method" },
              { text: " -[", kind: "plain" },
              { text: "TESTS · STALE", kind: "annotation" },
              { text: "]-> ", kind: "plain" },
              { text: "OrderService.checkout()", kind: "type" },
            ],
          },
          {
            lineNumber: 5,
            tone: "neutral",
            tokens: [
              { text: "// Hop 1: 1 direct controller caller fails type check", kind: "comment" },
            ],
          },
          {
            lineNumber: 6,
            tone: "neutral",
            tokens: [
              { text: "// Hop 2: 2 @Transactional callees lose thread binding", kind: "comment" },
            ],
          },
        ],
      },
      {
        id: "fixed",
        label: "Resolved Graph",
        badge: "All Edges Compatible",
        tone: "safe",
        windowSubtitle: "BlastRadiusGraph · Post-Fix Verification",
        problemTitle: "Edges re-validated",
        problemDetail:
          "Existing caller edges stay pinned to synchronous checkout() while new async callers opt in via checkoutAsync().",
        fixTitle: "Atomic boundary intact",
        fixDetail:
          "Both InventoryService.reserve() and PaymentService.authorize() share an explicit programmatic transaction scope.",
        lines: [
          {
            lineNumber: 1,
            tone: "safe",
            tokens: [
              { text: "CheckoutController.submit()", kind: "method" },
              { text: " -[", kind: "plain" },
              { text: "SYNC · OK", kind: "safe", highlight: "safe" },
              { text: "]-----> ", kind: "plain" },
              { text: "OrderService.checkout()", kind: "type" },
            ],
          },
          {
            lineNumber: 2,
            tone: "safe",
            tokens: [
              { text: "OrderService.checkoutAsync()", kind: "method" },
              { text: "-[", kind: "plain" },
              { text: "TX_TEMPLATE", kind: "safe", highlight: "safe" },
              { text: "]-> ", kind: "plain" },
              { text: "InventoryService.reserve()", kind: "type" },
            ],
          },
          {
            lineNumber: 3,
            tone: "safe",
            tokens: [
              { text: "OrderService.checkoutAsync()", kind: "method" },
              { text: "-[", kind: "plain" },
              { text: "TX_TEMPLATE", kind: "safe", highlight: "safe" },
              { text: "]-> ", kind: "plain" },
              { text: "PaymentService.authorize()", kind: "type" },
            ],
          },
          {
            lineNumber: 4,
            tone: "safe",
            tokens: [
              { text: "OrderServiceTest          ", kind: "method" },
              { text: " -[", kind: "plain" },
              { text: "PASSING", kind: "safe" },
              { text: "]-------> ", kind: "plain" },
              { text: "OrderService.checkout()", kind: "type" },
            ],
          },
          {
            lineNumber: 5,
            tone: "neutral",
            tokens: [
              { text: "// Hop 1: CheckoutController contract unchanged (0 breaks)", kind: "comment" },
            ],
          },
          {
            lineNumber: 6,
            tone: "neutral",
            tokens: [
              { text: "// Hop 2: TransactionTemplate guarantees rollback integrity", kind: "comment" },
            ],
          },
        ],
      },
    ],
  },
  {
    id: "findings",
    label: "3. Evidence-backed review",
    title: "Deterministic + AI Findings",
    subtitle: "Verified against repository AST & symbols",
    footerMeta: "AST + Symbol Table Gate · 100% file & line-span grounded",
    icon: ShieldAlert,
    stages: [
      {
        id: "broken",
        label: "Flagged Findings",
        badge: "CRITICAL · 100% Grounded",
        tone: "danger",
        windowSubtitle: "QuillGuardrailEngine · Citation Gate",
        problemTitle: "Evidence-backed block",
        problemDetail:
          "Every finding cites exact file paths, AST symbol spans, and un-updated downstream callers with zero guesswork.",
        fixTitle: "Actionable remediation",
        fixDetail:
          "Quill pairs deterministic rule violations with a drop-in patch verified against the indexed symbol table.",
        lines: [
          {
            lineNumber: 1,
            tone: "danger",
            tokens: [
              { text: "[BREAKING_CHANGE]", kind: "danger", highlight: "danger" },
              { text: " CheckoutController.java:L37-L41", kind: "string" },
            ],
          },
          {
            lineNumber: 2,
            tone: "neutral",
            tokens: [
              { text: "  OrderReceipt receipt = orderService.", kind: "plain" },
              { text: "checkout", kind: "method" },
              { text: "(request);", kind: "plain" },
            ],
          },
          {
            lineNumber: 3,
            tone: "neutral",
            tokens: [
              { text: "  -> Caller expects OrderReceipt; incompatible with CompletableFuture.", kind: "comment" },
            ],
          },
          {
            lineNumber: 4,
            tone: "danger",
            tokens: [
              { text: "[TX_BOUNDARY_LEAK]", kind: "annotation", highlight: "accent" },
              { text: " OrderService.java:L55-L59", kind: "string" },
            ],
          },
          {
            lineNumber: 5,
            tone: "neutral",
            tokens: [
              { text: "  -> InventoryService.reserve() requires @Transactional thread-bound proxy.", kind: "comment" },
            ],
          },
          {
            lineNumber: 6,
            tone: "neutral",
            tokens: [
              { text: "  -> Guardrail verdict: BLOCK_MERGE until async contract isolated.", kind: "comment" },
            ],
          },
        ],
      },
      {
        id: "fixed",
        label: "Verified Clean",
        badge: "2 Checks Resolved",
        tone: "safe",
        windowSubtitle: "QuillGuardrailEngine · Re-check Passed",
        problemTitle: "Zero unverified claims",
        problemDetail:
          "Re-evaluating the patched AST confirms signature compatibility across CheckoutController and thread-safe rollback.",
        fixTitle: "Ready for merge",
        fixDetail:
          "Deterministic checks and AI reasoning both verify the updated symbol spans with clean test coverage.",
        lines: [
          {
            lineNumber: 1,
            tone: "safe",
            tokens: [
              { text: "[RESOLVED]", kind: "safe", highlight: "safe" },
              { text: " CheckoutController.java:L37-L41", kind: "string" },
            ],
          },
          {
            lineNumber: 2,
            tone: "neutral",
            tokens: [
              { text: "  -> Synchronous OrderReceipt contract preserved for existing callers.", kind: "comment" },
            ],
          },
          {
            lineNumber: 3,
            tone: "safe",
            tokens: [
              { text: "[RESOLVED]", kind: "safe", highlight: "safe" },
              { text: " OrderService.java:L55-L61", kind: "string" },
            ],
          },
          {
            lineNumber: 4,
            tone: "neutral",
            tokens: [
              { text: "  -> checkoutAsync() delegates inside TransactionTemplate.execute().", kind: "comment" },
            ],
          },
          {
            lineNumber: 5,
            tone: "safe",
            tokens: [
              { text: "[COVERAGE_OK]", kind: "safe", highlight: "safe" },
              { text: " OrderServiceTest.java:L19-L44", kind: "string" },
            ],
          },
          {
            lineNumber: 6,
            tone: "neutral",
            tokens: [
              { text: "  -> Guardrail verdict: SAFE_TO_MERGE (2 checks verified).", kind: "comment" },
            ],
          },
        ],
      },
    ],
  },
];

export function ProductDeckShowcase() {
  const [activeTabIndex, setActiveTabIndex] = useState(0);
  const [activeStageIndex, setActiveStageIndex] = useState(0);
  const [isHovered, setIsHovered] = useState(false);
  const [manualPaused, setManualPaused] = useState(false);

  const activeTab = SHOWCASE_TABS[activeTabIndex];
  const safeStageIndex = activeStageIndex < activeTab.stages.length ? activeStageIndex : 0;
  const activeStage = activeTab.stages[safeStageIndex];
  const isPaused = isHovered || manualPaused;

  useEffect(() => {
    if (isPaused || activeTab.stages.length <= 1) {
      return undefined;
    }
    const reduced = window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches;
    if (reduced) {
      return undefined;
    }
    const timer = window.setInterval(() => {
      setActiveStageIndex((prev) => (prev + 1) % activeTab.stages.length);
    }, 3800);
    return () => window.clearInterval(timer);
  }, [activeTab.stages.length, isPaused]);

  const handleTabSelect = (index: number) => {
    setActiveTabIndex(index);
    setActiveStageIndex(0);
  };

  return (
    <div
      className="mx-auto mt-10 w-full max-w-6xl text-left"
      onMouseEnter={() => setIsHovered(true)}
      onMouseLeave={() => setIsHovered(false)}
    >
      {/* Stage Switcher */}
      <div
        role="tablist"
        aria-label="Quill analysis stages"
        className="mb-6 flex flex-wrap justify-center gap-2"
      >
        {SHOWCASE_TABS.map((tab, index) => {
          const Icon = tab.icon;
          const isSelected = index === activeTabIndex;
          return (
            <button
              key={tab.id}
              type="button"
              role="tab"
              aria-selected={isSelected}
              onClick={() => handleTabSelect(index)}
              className={cn(
                "relative flex items-center gap-2 rounded-full px-4 py-2 text-xs font-medium transition-colors duration-200 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]",
                isSelected ? "text-[#F5F5F7]" : "quill-glass text-[#A1A1A6] hover:text-[#F5F5F7]"
              )}
            >
              {isSelected && (
                <motion.span
                  layoutId="showcase-tab-pill"
                  transition={{ type: "spring", stiffness: 380, damping: 32 }}
                  className="absolute inset-0 rounded-full bg-[#0A84FF]/18 ring-1 ring-[#0A84FF]/45"
                />
              )}
              <Icon className="relative z-10 h-3.5 w-3.5" aria-hidden="true" />
              <span className="relative z-10">{tab.label}</span>
            </button>
          );
        })}
      </div>

      {/* Dual Apple-Style Window Cards */}
      <div className="relative">
        {/* Barely-visible ambient blue glow behind demo cards */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute -inset-x-10 -inset-y-8 -z-10 rounded-[36px] bg-[radial-gradient(ellipse_75%_55%_at_50%_42%,rgba(10,132,255,0.11),transparent_72%)]"
        />

        <div className="grid items-stretch gap-4 lg:grid-cols-[1.52fr_0.88fr]">
          {/* Left Apple Window: Code / Graph / Evidence */}
          <div className="relative flex h-full flex-col justify-between overflow-hidden rounded-[22px] border border-[#0A84FF]/[0.14] bg-[#121215]/95 shadow-[inset_0_1px_0_rgba(255,255,255,0.08),0_28px_70px_-24px_rgba(0,0,0,0.9)] backdrop-blur-2xl">
            <div>
              {/* macOS Chrome Title Bar */}
              <div className="flex items-center justify-between border-b border-white/[0.08] bg-white/[0.025] px-4 py-3">
                <div className="flex w-12 items-center gap-1.5" aria-hidden="true">
                  <span className="h-2.5 w-2.5 rounded-full bg-[#FF5F57]/80" />
                  <span className="h-2.5 w-2.5 rounded-full bg-[#FEBC2E]/80" />
                  <span className="h-2.5 w-2.5 rounded-full bg-[#28C840]/80" />
                </div>
                <span className="font-mono text-xs font-medium text-[#A1A1A6]">
                  {activeStage.windowSubtitle}
                </span>
                <span className="w-12" aria-hidden="true" />
              </div>

              {/* Card Header Metadata */}
              <div className="border-b border-white/[0.06] px-5 py-3.5">
                <h3 className="text-sm font-semibold text-[#F5F5F7]">{activeTab.title}</h3>
                <p className="font-mono text-[11px] text-[#6E6E73]">{activeTab.subtitle}</p>
              </div>

              {/* Animated Syntax-Highlighted Code Body */}
              <div className="p-4 sm:p-5">
                <AnimatePresence mode="wait">
                  <motion.div
                    key={`${activeTab.id}-${activeStage.id}`}
                    initial={{ opacity: 0, y: 8 }}
                    animate={{ opacity: 1, y: 0 }}
                    exit={{ opacity: 0, y: -6 }}
                    transition={{ duration: 0.32, ease: [0.22, 1, 0.36, 1] }}
                    className="overflow-x-hidden font-mono text-[11px] leading-6 sm:text-[12px]"
                  >
                    {activeStage.lines.map((line, idx) => (
                      <motion.div
                        key={`${line.lineNumber}-${idx}`}
                        initial={{ opacity: 0, x: -6 }}
                        animate={{ opacity: 1, x: 0 }}
                        transition={{
                          duration: 0.28,
                          delay: idx * 0.04,
                          ease: [0.22, 1, 0.36, 1],
                        }}
                        className={cn(
                          "flex items-start gap-2.5 rounded-lg px-2.5 py-0.5",
                          line.tone === "danger" &&
                            "bg-[#FF453A]/[0.09] ring-1 ring-inset ring-[#FF453A]/15",
                          line.tone === "safe" &&
                            "bg-[#30D158]/[0.09] ring-1 ring-inset ring-[#30D158]/15"
                        )}
                      >
                        <span className="w-5 shrink-0 select-none text-right text-[11px] text-[#52525B]">
                          {line.lineNumber}
                        </span>
                        <span
                          className={cn(
                            "w-3 shrink-0 select-none text-center font-semibold",
                            line.marker === "-" && "text-[#FF6961]",
                            line.marker === "+" && "text-[#32D74B]",
                            !line.marker && "text-transparent"
                          )}
                        >
                          {line.marker ?? " "}
                        </span>
                        <span className="min-w-0 flex-1 whitespace-pre-wrap break-words">
                          {line.tokens.map((token, tokenIdx) => (
                            <span
                              key={tokenIdx}
                              className={cn(
                                TOKEN_COLOR[token.kind ?? "plain"],
                                token.highlight === "danger" &&
                                  "rounded bg-[#FF453A]/20 px-1 py-0.5 ring-1 ring-[#FF453A]/35",
                                token.highlight === "safe" &&
                                  "rounded bg-[#30D158]/20 px-1 py-0.5 ring-1 ring-[#30D158]/35",
                                token.highlight === "accent" &&
                                  "rounded bg-[#0A84FF]/20 px-1 py-0.5 ring-1 ring-[#0A84FF]/35"
                              )}
                            >
                              {token.text}
                            </span>
                          ))}
                        </span>
                      </motion.div>
                    ))}
                  </motion.div>
                </AnimatePresence>
              </div>
            </div>

            {/* Quiet Editor Status Footer so left & right cards share balanced visual weight */}
            <div className="flex items-center justify-between border-t border-white/[0.06] bg-white/[0.015] px-5 py-2.5 font-mono text-[11px] text-[#6E6E73]">
              <span className="truncate">{activeTab.footerMeta}</span>
              <span className="shrink-0 text-[#52525B]">UTF-8</span>
            </div>
          </div>

          {/* Right Apple Card: Animated Diagnosis & Remediation Timeline */}
          <div className="flex h-full flex-col justify-between overflow-hidden rounded-[22px] border border-[#0A84FF]/[0.14] bg-[#121215]/95 shadow-[inset_0_1px_0_rgba(255,255,255,0.08),0_28px_70px_-24px_rgba(0,0,0,0.9)] backdrop-blur-2xl">
            <div>
              <div className="flex items-center justify-between border-b border-white/[0.08] bg-white/[0.025] px-4 py-3">
                <span className="w-7" aria-hidden="true" />
                <span className="font-mono text-xs font-medium text-[#A1A1A6]">
                  Quill Resolution
                </span>
                <button
                  type="button"
                  onClick={() => {
                    if (isHovered && !manualPaused) {
                      setIsHovered(false);
                    } else {
                      setManualPaused((prev) => !prev);
                    }
                  }}
                  aria-label={isPaused ? "Play stage animation" : "Pause stage animation"}
                  title={isPaused ? "Play" : "Pause"}
                  className="flex h-6 w-6 items-center justify-center rounded-full text-[#8E8E93] transition-colors duration-150 hover:bg-white/[0.08] hover:text-[#F5F5F7] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
                >
                  {isPaused ? (
                    <Play className="h-3 w-3 fill-current" aria-hidden="true" />
                  ) : (
                    <Pause className="h-3 w-3 fill-current" aria-hidden="true" />
                  )}
                </button>
              </div>

              <div className="space-y-3 p-4 sm:p-5">
                {/* Interactive Stage Selector Rows (Apple Presets style) */}
                <div className="space-y-2">
                  {activeTab.stages.map((stage, idx) => {
                    const selected = idx === safeStageIndex;
                    const StageIcon =
                      stage.tone === "safe"
                        ? CheckCircle2
                        : stage.tone === "warning"
                          ? Sparkles
                          : AlertTriangle;
                    return (
                      <button
                        key={stage.id}
                        type="button"
                        onClick={() => {
                          setManualPaused(true);
                          setActiveStageIndex(idx);
                        }}
                        className={cn(
                          "flex w-full items-center justify-between rounded-2xl px-3.5 py-2.5 text-left transition-all duration-200",
                          selected
                            ? "bg-white/[0.07] ring-1 ring-white/[0.16]"
                            : "bg-white/[0.02] text-[#8E8E93] hover:bg-white/[0.045] hover:text-[#F5F5F7]"
                        )}
                      >
                        <span className="flex items-center gap-2.5">
                          <StageIcon
                            className={cn(
                              "h-4 w-4 shrink-0",
                              stage.tone === "safe"
                                ? "text-[#32D74B]"
                                : stage.tone === "warning"
                                  ? "text-[#FFD60A]"
                                  : "text-[#FF6961]"
                            )}
                            aria-hidden="true"
                          />
                          <span className="text-xs font-medium text-[#F5F5F7]">{stage.label}</span>
                        </span>
                        <span className="font-mono text-[11px] text-[#8E8E93]">
                          {stage.tone === "safe"
                            ? "0 callers broken"
                            : stage.tone === "warning"
                              ? "SCIP 2-hop"
                              : "2 violations"}
                        </span>
                      </button>
                    );
                  })}
                </div>

                {/* Animated Explanation Panels */}
                <AnimatePresence mode="wait">
                  <motion.div
                    key={`${activeTab.id}-${activeStage.id}-explain`}
                    initial={{ opacity: 0, y: 6 }}
                    animate={{ opacity: 1, y: 0 }}
                    exit={{ opacity: 0, y: -4 }}
                    transition={{ duration: 0.28, ease: [0.22, 1, 0.36, 1] }}
                    className="space-y-3 pt-1"
                  >
                    <div className="rounded-2xl border border-white/[0.08] bg-black/40 p-3.5">
                      <p
                        className={cn(
                          "font-mono text-[10px] uppercase tracking-[0.14em]",
                          activeStage.tone === "safe" ? "text-[#32D74B]" : "text-[#FF6961]"
                        )}
                      >
                        {activeStage.problemTitle}
                      </p>
                      <p className="mt-1.5 text-xs leading-relaxed text-[#A1A1A6]">
                        {activeStage.problemDetail}
                      </p>
                    </div>

                    <div className="rounded-2xl border border-[#0A84FF]/25 bg-[#0A84FF]/[0.06] p-3.5">
                      <p className="font-mono text-[10px] uppercase tracking-[0.14em] text-[#0A84FF]">
                        {activeStage.fixTitle}
                      </p>
                      <p className="mt-1.5 text-xs leading-relaxed text-[#D4D4D8]">
                        {activeStage.fixDetail}
                      </p>
                    </div>
                  </motion.div>
                </AnimatePresence>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
