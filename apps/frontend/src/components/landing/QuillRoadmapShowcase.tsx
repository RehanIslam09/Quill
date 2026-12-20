"use client";

import { useState } from "react";
import Link from "next/link";
import { motion } from "motion/react";
import {
  ArrowRight,
  Check,
  CheckCircle2,
  Circle,
  GitBranch,
  Layers,
  Sparkles,
} from "lucide-react";
import { cn } from "@/lib/utils/cn";

const AUTOPILOT_TASKS = [
  { id: "callers", label: "Trace breaking caller signatures", defaultOn: true },
  { id: "tests", label: "Scaffold missing regression tests", defaultOn: true },
  { id: "tx", label: "Verify @Transactional thread safety", defaultOn: false },
  { id: "reindex", label: "Incremental AST + SCIP re-index", defaultOn: true },
  { id: "gate", label: "Attach file & line-span citations", defaultOn: true },
  { id: "merge", label: "Gate merge until evidence passes", defaultOn: true },
] as const;

const TARGET_LANGUAGES = ["Java 21", "TypeScript", "Python", "Go"] as const;

const PLATFORM_PILLARS = [
  {
    title: "GitHub & CI Integrations",
    description:
      "Connect repositories via GitHub App webhooks and Maven/Gradle workflows to surface blast-radius findings directly on every PR.",
    cta: "Connect GitHub",
    href: "/connect",
  },
  {
    title: "Quill MCP",
    description:
      "Expose versioned symbol indexes, reverse-dependency graphs, and grounded line spans to your IDE and coding agents.",
    cta: "View Repositories",
    href: "/app/repositories",
  },
  {
    title: "Code Intelligence API",
    description:
      "Query PostgreSQL recursive dependency edges, semantic symbols, and pgvector hybrid retrieval across every indexed branch.",
    cta: "Open Workbench",
    href: "/app",
  },
] as const;

export function QuillRoadmapShowcase() {
  const [autopilotEnabled, setAutopilotEnabled] = useState(true);
  const [enabledTasks, setEnabledTasks] = useState<Record<string, boolean>>(() =>
    Object.fromEntries(AUTOPILOT_TASKS.map((t) => [t.id, t.defaultOn]))
  );
  const [selectedLang, setSelectedLang] = useState<string>("TypeScript");

  const toggleTask = (id: string) => {
    setEnabledTasks((prev) => ({ ...prev, [id]: !prev[id] }));
  };

  return (
    <div className="mx-auto max-w-5xl px-6 pb-28">
      {/* Section 1: Review Beyond Syntax (Beta + Guided Diffs) */}
      <section className="pb-24">
        <motion.div
          initial={{ opacity: 0, y: 18 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.25 }}
          transition={{ duration: 0.55, ease: [0.22, 1, 0.36, 1] }}
          className="max-w-2xl"
        >
          <h2 className="text-3xl font-semibold tracking-[-0.03em] text-[#F5F5F7] sm:text-[38px] sm:leading-[1.12]">
            Verify intent, not just syntax.
            <span className="block text-[#8E8E93]">
              Understand what changed and what it impacts.
            </span>
          </h2>
        </motion.div>

        <div className="mt-10 grid divide-y divide-white/[0.08] overflow-hidden rounded-[18px] border border-white/[0.09] bg-[#08080A] lg:grid-cols-2 lg:divide-x lg:divide-y-0">
          {/* Left Panel: Autonomous Review Agent (Beta) */}
          <div className="relative flex flex-col justify-between p-6">
            <span className="mb-4 inline-flex w-fit rounded-md border border-[#7C6CFF]/30 bg-[#7C6CFF]/12 px-2 py-0.5 text-[11px] font-medium text-[#B3A8FF]">
              Beta
            </span>

            <div className="relative mx-auto w-full max-w-[380px] overflow-hidden rounded-xl border border-white/[0.08] bg-[#0D0D11] p-4 shadow-2xl">
              <div className="flex items-center justify-between border-b border-white/[0.06] pb-3 text-xs">
                <span className="font-medium text-[#E4E4E7]">Quill Review</span>
                <span className="font-mono text-[10px] text-[#6E6E73]">Show resolved 2</span>
              </div>

              <div className="mt-3 space-y-3 text-[11px]">
                <div>
                  <p className="font-mono text-[10px] text-[#6E6E73]">Breaking Contracts</p>
                  <div className="mt-1.5 flex items-center gap-2 text-[#D4D4D8]">
                    <Circle className="h-3 w-3 shrink-0 text-[#6E6E73]" aria-hidden="true" />
                    <span className="truncate">
                      CheckoutController:L37 skips Future unwrap
                    </span>
                  </div>
                </div>

                <div>
                  <p className="font-mono text-[10px] text-[#6E6E73]">Concurrency &amp; Tx</p>
                  <div className="mt-1.5 flex items-center justify-between gap-2 text-[#A1A1A6]">
                    <span className="flex items-center gap-2 truncate">
                      <CheckCircle2
                        className="h-3.5 w-3.5 shrink-0 text-[#7C6CFF]"
                        aria-hidden="true"
                      />
                      <span className="truncate">
                        Preserve synchronous @Transactional checkout
                      </span>
                    </span>
                    <span className="shrink-0 rounded border border-white/[0.08] bg-white/[0.03] px-1.5 py-0.5 text-[10px] text-[#6E6E73]">
                      Fixed
                    </span>
                  </div>
                </div>

                <div>
                  <p className="font-mono text-[10px] text-[#6E6E73]">Coverage</p>
                  <div className="mt-1.5 space-y-1.5 text-[#8E8E93]">
                    <div className="flex items-center justify-between gap-2">
                      <span className="flex items-center gap-2 truncate">
                        <Circle className="h-3 w-3 shrink-0 text-[#52525B]" aria-hidden="true" />
                        <span className="truncate">OrderServiceTest misses rollback check</span>
                      </span>
                      <span className="shrink-0 rounded border border-white/[0.08] bg-white/[0.03] px-1.5 py-0.5 text-[10px] text-[#6E6E73]">
                        Gap
                      </span>
                    </div>
                  </div>
                </div>
              </div>

              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-0 bottom-0 h-14 bg-gradient-to-t from-[#0D0D11] to-transparent"
              />
            </div>

            <div className="mt-6 flex items-end justify-between gap-4">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Autonomous Review.</strong>{" "}
                Go beyond syntax lint. Evaluate caller breaks, transaction leaks, and test gaps together.
              </p>
              <Link
                href="/app/pr"
                aria-label="Inspect autonomous PR reviews"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>

          {/* Right Panel: Guided Blast-Radius Walkthroughs */}
          <div className="relative flex flex-col justify-between p-6">
            <div className="relative mx-auto mt-2 w-full max-w-[380px] overflow-hidden rounded-xl border border-white/[0.08] bg-[#0D0D11] p-4 shadow-2xl">
              <p className="text-xs font-medium text-[#E4E4E7]">Async Checkout Impact</p>
              <p className="mt-0.5 font-mono text-[10px] text-[#6E6E73]">
                04 / 07 · Causal Walkthrough
              </p>
              <p className="mt-2.5 text-[11px] leading-relaxed text-[#8E8E93]">
                CheckoutController invokes OrderService directly across 2 module boundaries.
              </p>

              <div className="mt-3 inline-flex items-center gap-1.5 rounded-md border border-white/[0.08] bg-white/[0.03] px-2 py-1 font-mono text-[10px] text-[#A1A1A6]">
                <GitBranch className="h-3 w-3 text-[#0A84FF]" aria-hidden="true" />
                <span>2-hop trace · 4 spans</span>
              </div>

              <div className="mt-3 rounded-lg border border-white/[0.06] bg-black/50 p-3 font-mono text-[10.5px] leading-5">
                <div className="text-[#FF6961]">- public OrderReceipt checkout(req) {"{"}</div>
                <div className="text-[#32D74B]">+ public CompletableFuture checkoutAsync(req)</div>
                <div className="text-[#6E6E73]">    var res = inventoryService.reserve();</div>
              </div>

              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-0 bottom-0 h-14 bg-gradient-to-t from-[#0D0D11] to-transparent"
              />
            </div>

            <div className="mt-6 flex items-end justify-between gap-4">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Guided Walkthroughs.</strong>{" "}
                Step through multi-module diffs in dependency order with exact symbol provenance.
              </p>
              <Link
                href="/app/pr"
                aria-label="Explore guided PR walkthroughs"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>
        </div>
      </section>

      {/* Section 2: Roadmap — Self-Driving Assurance & Polyglot Expansion */}
      <section className="pb-24">
        <motion.div
          initial={{ opacity: 0, y: 18 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.25 }}
          transition={{ duration: 0.55, ease: [0.22, 1, 0.36, 1] }}
          className="max-w-2xl"
        >
          <h2 className="text-3xl font-semibold tracking-[-0.03em] text-[#F5F5F7] sm:text-[38px] sm:leading-[1.12]">
            Self-driving codebase assurance.
            <span className="block text-[#8E8E93]">
              Where Quill is heading next.
            </span>
          </h2>
        </motion.div>

        <div className="mt-10 grid divide-y divide-white/[0.08] overflow-hidden rounded-[18px] border border-white/[0.09] bg-[#08080A] lg:grid-cols-2 lg:divide-x lg:divide-y-0">
          {/* Left Panel: PR Autopilot (Coming soon) */}
          <div className="relative flex flex-col justify-between p-6">
            <span className="mb-4 inline-flex w-fit rounded-md border border-white/[0.12] bg-white/[0.04] px-2 py-0.5 text-[11px] font-medium text-[#A1A1A6]">
              Coming soon
            </span>

            <div className="relative mx-auto w-full max-w-[340px] rounded-xl border border-white/[0.09] bg-[#101015] p-3.5 shadow-2xl">
              <div className="flex items-center justify-between border-b border-white/[0.07] pb-2.5">
                <span className="flex items-center gap-2 text-xs font-medium text-[#F5F5F7]">
                  <Sparkles className="h-3.5 w-3.5 text-[#7C6CFF]" aria-hidden="true" />
                  <span>Autopilot</span>
                </span>
                <button
                  type="button"
                  role="switch"
                  aria-checked={autopilotEnabled}
                  aria-label="Toggle PR Autopilot preview"
                  onClick={() => setAutopilotEnabled((prev) => !prev)}
                  className={cn(
                    "flex h-5 w-9 items-center rounded-full p-0.5 transition-colors duration-200",
                    autopilotEnabled ? "bg-[#7C6CFF]" : "bg-white/[0.12]"
                  )}
                >
                  <span
                    className={cn(
                      "h-4 w-4 rounded-full bg-white transition-transform duration-200",
                      autopilotEnabled ? "translate-x-4" : "translate-x-0"
                    )}
                  />
                </button>
              </div>

              <div className="mt-2.5 space-y-1.5">
                {AUTOPILOT_TASKS.map((task) => {
                  const checked = autopilotEnabled && enabledTasks[task.id];
                  return (
                    <button
                      key={task.id}
                      type="button"
                      onClick={() => toggleTask(task.id)}
                      className="flex w-full items-center gap-2.5 rounded-lg px-2 py-1 text-left text-[11px] transition-colors hover:bg-white/[0.04]"
                    >
                      <span
                        className={cn(
                          "flex h-3.5 w-3.5 shrink-0 items-center justify-center rounded border",
                          checked
                            ? "border-[#7C6CFF] bg-[#7C6CFF]/30 text-[#D4CCFF]"
                            : "border-white/[0.15] bg-transparent"
                        )}
                      >
                        {checked && <Check className="h-2.5 w-2.5" aria-hidden="true" />}
                      </span>
                      <span className={checked ? "text-[#E4E4E7]" : "text-[#6E6E73]"}>
                        {task.label}
                      </span>
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="mt-6 flex items-end justify-between gap-4">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">PR Autopilot.</strong>{" "}
                Continuous re-indexing, test-gap patching, and automated merge readiness checks.
              </p>
            </div>
          </div>

          {/* Right Panel: Polyglot & Scheduled Indexing */}
          <div className="relative flex flex-col justify-between p-6">
            <div className="relative mx-auto mt-4 w-full max-w-[360px] overflow-hidden rounded-xl border border-white/[0.08] bg-[#0D0D11] p-4 shadow-2xl">
              <div className="flex items-center gap-2.5">
                <span className="flex h-7 w-7 items-center justify-center rounded-lg border border-[#0A84FF]/30 bg-[#0A84FF]/15 text-[#0A84FF]">
                  <Layers className="h-3.5 w-3.5" aria-hidden="true" />
                </span>
                <span className="text-xs font-medium text-[#F5F5F7]">Polyglot Graph Index</span>
              </div>

              <div className="mt-4 rounded-lg border border-white/[0.07] bg-white/[0.02] p-3">
                <p className="font-mono text-[10px] text-[#6E6E73]">Target Language Scope</p>
                <div className="mt-2 flex flex-wrap gap-1.5">
                  {TARGET_LANGUAGES.map((lang) => {
                    const active = selectedLang === lang;
                    return (
                      <button
                        key={lang}
                        type="button"
                        onClick={() => setSelectedLang(lang)}
                        className={cn(
                          "rounded-full border px-2.5 py-0.5 font-mono text-[10px] transition-colors",
                          active
                            ? "border-[#0A84FF]/45 bg-[#0A84FF]/15 text-[#67B5FF]"
                            : "border-white/[0.08] bg-white/[0.03] text-[#8E8E93] hover:text-[#D4D4D8]"
                        )}
                      >
                        {lang}
                      </button>
                    );
                  })}
                </div>
              </div>

              <div className="mt-3 space-y-1.5">
                <p className="font-mono text-[10px] text-[#6E6E73]">Next Milestones</p>
                <p className="text-[11px] leading-relaxed text-[#8E8E93]">
                  Expand SCIP + Tree-sitter resolution from Java 21 to {selectedLang} services
                  and cross-repository API contracts.
                </p>
              </div>
            </div>

            <div className="mt-6 flex items-end justify-between gap-4">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Polyglot Expansion.</strong>{" "}
                Extending structural blast-radius analysis across TypeScript, Python, and Go monorepos.
              </p>
              <Link
                href="/connect"
                aria-label="Connect repositories for indexing"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>
        </div>
      </section>

      {/* Section 3: A platform you can build on */}
      <section className="border-t border-white/[0.08] pt-16">
        <h2 className="text-2xl font-semibold tracking-[-0.03em] text-[#F5F5F7] sm:text-3xl">
          A platform you can build on
        </h2>

        <div className="mt-10 grid divide-y divide-white/[0.08] lg:grid-cols-3 lg:divide-x lg:divide-y-0">
          {PLATFORM_PILLARS.map((pillar, idx) => (
            <div
              key={pillar.title}
              className={cn(
                "flex flex-col justify-between py-6 lg:py-0",
                idx === 0 && "lg:pr-8",
                idx === 1 && "lg:px-8",
                idx === 2 && "lg:pl-8"
              )}
            >
              <div>
                <h3 className="text-sm font-medium text-[#F5F5F7]">{pillar.title}</h3>
                <p className="mt-2.5 text-[13px] leading-relaxed text-[#8E8E93]">
                  {pillar.description}
                </p>
              </div>
              <Link
                href={pillar.href}
                className="mt-5 inline-flex items-center gap-1.5 text-xs font-medium text-[#A1A1A6] transition-colors duration-150 hover:text-[#F5F5F7]"
              >
                <span>{pillar.cta}</span>
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          ))}
        </div>
      </section>
    </div>
  );
}
