"use client";

import { useState } from "react";
import Link from "next/link";
import { motion } from "motion/react";
import {
  ArrowRight,
  Braces,
  Check,
  Database,
  Feather,
  FileCode2,
  GitBranch,
  GitPullRequest,
  ShieldCheck,
  Webhook,
} from "lucide-react";
import { cn } from "@/lib/utils/cn";

const PIPELINE_STEPS = [
  { id: "ingest", label: "Webhook Ingest", icon: Webhook, column: 0 },
  { id: "index", label: "AST + SCIP Index", icon: Braces, column: 1 },
  { id: "graph", label: "Blast Radius", icon: GitBranch, column: 2 },
  { id: "review", label: "Grounded Review", icon: ShieldCheck, column: 2 },
] as const;

const ENGINE_CHECKS = [
  "Deterministic Guardrails",
  "SCIP Call-Graph Engine",
  "Hybrid RRF Context",
  "Java AST Span Gate",
  "Transaction Scope Audit",
];

const MINI_TILES = [
  { icon: GitPullRequest, label: "PR Event" },
  { icon: Webhook, label: "HMAC" },
  { icon: FileCode2, label: "Java 21" },
  { icon: Braces, label: "AST" },
  { icon: Database, label: "pgvector" },
  { icon: GitBranch, label: "SCIP" },
  { icon: ShieldCheck, label: "Checks" },
  { icon: Feather, label: "Quill Core", center: true },
  { icon: FileCode2, label: "Spans" },
];

export function QuillWorkflowShowcase() {
  const [activeStep, setActiveStep] = useState<string>("ingest");
  const [selectedEngine, setSelectedEngine] = useState<string>("SCIP Call-Graph Engine");

  const activeColumn =
    PIPELINE_STEPS.find((step) => step.id === activeStep)?.column ?? 0;

  return (
    <div className="mx-auto max-w-5xl px-6 pb-24">
      {/* Section A: Shared Code Intelligence Foundation (Linear-style 4-step pipeline + 3-col bento) */}
      <section className="pt-8 pb-24">
        <motion.div
          initial={{ opacity: 0, y: 18 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.25 }}
          transition={{ duration: 0.55, ease: [0.22, 1, 0.36, 1] }}
          className="max-w-2xl"
        >
          <h2 className="text-3xl font-semibold tracking-[-0.03em] text-[#F5F5F7] sm:text-[38px] sm:leading-[1.12]">
            Verify across your whole repository.
            <span className="block text-[#8E8E93]">
              Structured context for every pull request.
            </span>
          </h2>
        </motion.div>

        {/* 4-Step Pipeline Strip */}
        <div className="mt-10">
          <div className="grid grid-cols-2 items-center gap-3 sm:grid-cols-4 sm:gap-4">
            {PIPELINE_STEPS.map((step, idx) => {
              const Icon = step.icon;
              const isSelected = activeStep === step.id;
              return (
                <div key={step.id} className="relative flex items-center">
                  <button
                    type="button"
                    onClick={() => setActiveStep(step.id)}
                    onMouseEnter={() => setActiveStep(step.id)}
                    className={cn(
                      "flex w-full items-center gap-2.5 rounded-xl border px-4 py-3 text-left text-xs font-medium transition-all duration-200 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]",
                      isSelected
                        ? "border-white/[0.2] bg-white/[0.05] text-[#F5F5F7]"
                        : "border-white/[0.08] bg-[#08080A] text-[#A1A1A6] hover:border-white/[0.14] hover:text-[#F5F5F7]"
                    )}
                  >
                    <Icon
                      className={cn(
                        "h-3.5 w-3.5 shrink-0",
                        isSelected ? "text-[#0A84FF]" : "text-[#6E6E73]"
                      )}
                      aria-hidden="true"
                    />
                    <span className="truncate">{step.label}</span>
                  </button>
                  {idx < PIPELINE_STEPS.length - 1 && (
                    <span
                      aria-hidden="true"
                      className="hidden pl-2 font-mono text-xs text-[#3A3A3F] sm:inline"
                    >
                      →
                    </span>
                  )}
                </div>
              );
            })}
          </div>

          {/* Hairline Connector Rail (desktop) */}
          <div aria-hidden="true" className="relative hidden h-9 sm:block">
            <div className="absolute top-0 bottom-0 left-[12%] w-px bg-gradient-to-b from-white/[0.14] to-white/[0.08]" />
            <div className="absolute top-4 right-[12%] left-[12%] h-px bg-white/[0.08]" />
            <div className="absolute top-0 left-[37.5%] h-4 w-px bg-white/[0.1]" />
            <div className="absolute top-0 left-[62.5%] h-4 w-px bg-white/[0.1]" />
            <div className="absolute top-0 right-[12%] h-4 w-px bg-white/[0.1]" />
          </div>
        </div>

        {/* Unified 3-Column Divided Bento Panel */}
        <div className="grid divide-y divide-white/[0.08] overflow-hidden rounded-[18px] border border-white/[0.09] bg-[#08080A] lg:grid-cols-3 lg:divide-x lg:divide-y-0">
          {/* Column 1: Webhooks & Ingestion */}
          <div
            className={cn(
              "group relative flex flex-col justify-between p-6 transition-colors duration-300",
              activeColumn === 0 ? "bg-white/[0.015]" : "hover:bg-white/[0.01]"
            )}
          >
            <div className="relative mx-auto mt-1 grid w-full max-w-[240px] grid-cols-3 gap-2.5 py-4">
              {MINI_TILES.map((tile, idx) => {
                const TileIcon = tile.icon;
                if (tile.center) {
                  return (
                    <div
                      key={idx}
                      className="flex aspect-square items-center justify-center rounded-2xl border border-white/[0.2] bg-gradient-to-b from-white/[0.12] to-white/[0.03] shadow-[0_12px_30px_-8px_rgba(10,132,255,0.45)]"
                    >
                      <TileIcon className="h-5 w-5 text-[#F5F5F7]" aria-hidden="true" />
                    </div>
                  );
                }
                return (
                  <div
                    key={idx}
                    className="flex aspect-square items-center justify-center rounded-2xl border border-white/[0.06] bg-white/[0.02] text-[#3A3A40]"
                  >
                    <TileIcon className="h-4 w-4" aria-hidden="true" />
                  </div>
                );
              })}
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-0 bg-gradient-to-t from-[#08080A] via-transparent to-[#08080A]/70"
              />
            </div>

            <div className="mt-6 flex items-end justify-between gap-3">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Signals &amp; Webhooks.</strong>{" "}
                Ingest GitHub PR events and HMAC deliveries deterministically.
              </p>
              <Link
                href="/connect"
                aria-label="Connect GitHub repository"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>

          {/* Column 2: Symbol Index */}
          <div
            className={cn(
              "group relative flex flex-col justify-between p-6 transition-colors duration-300",
              activeColumn === 1 ? "bg-white/[0.015]" : "hover:bg-white/[0.01]"
            )}
          >
            <div className="relative mx-auto mt-2 h-[196px] w-full max-w-[260px] pt-3">
              <div className="absolute inset-x-4 top-1 h-28 rounded-xl border border-white/[0.05] bg-white/[0.015]" />
              <div className="relative rounded-xl border border-white/[0.09] bg-[#101014] p-4 shadow-2xl">
                <div className="flex items-center gap-2 text-[#0A84FF]">
                  <Braces className="h-4 w-4" aria-hidden="true" />
                  <span className="font-mono text-[11px] text-[#A1A1A6]">quill-java-sym-v1</span>
                </div>
                <p className="mt-3 text-xs font-medium text-[#F5F5F7]">OrderService.java</p>
                <p className="mt-0.5 font-mono text-[10px] text-[#6E6E73]">
                  Indexed SHA · 14 symbols · 9 edges
                </p>
                <div className="mt-3 space-y-1.5 font-mono text-[10px] text-[#52525B]">
                  <p>1. class OrderService :L18</p>
                  <p>2. method checkout(CheckoutRequest)</p>
                </div>
              </div>
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-0 bottom-0 h-20 bg-gradient-to-t from-[#08080A] to-transparent"
              />
            </div>

            <div className="mt-6 flex items-end justify-between gap-3">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Symbol Index.</strong>{" "}
                Turn Java source into versioned ASTs and stable symbol identities.
              </p>
              <Link
                href="/app/repositories"
                aria-label="Browse indexed repositories"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>

          {/* Column 3: Blast Radius Tree */}
          <div
            className={cn(
              "group relative flex flex-col justify-between p-6 transition-colors duration-300",
              activeColumn === 2 ? "bg-white/[0.015]" : "hover:bg-white/[0.01]"
            )}
          >
            <div className="relative mx-auto mt-2 w-full max-w-[260px] py-3 font-mono text-[11px]">
              <div className="flex items-center gap-2 text-[#A1A1A6]">
                <GitBranch className="h-3.5 w-3.5 text-[#0A84FF]" aria-hidden="true" />
                <span>OrderService.checkout()</span>
              </div>
              <div className="mt-2 ml-2 space-y-2.5 border-l border-white/[0.09] pl-4">
                <div className="flex items-center gap-2 text-[#8E8E93]">
                  <span className="h-1.5 w-1.5 rounded-full bg-[#FF453A]" />
                  <span className="truncate text-[#D4D4D8]">CheckoutController.submit</span>
                </div>
                <div className="flex items-center gap-2 text-[#8E8E93]">
                  <span className="h-1.5 w-1.5 rounded-full bg-[#FFD60A]" />
                  <span className="truncate">InventoryService.reserve</span>
                </div>
                <div className="flex items-center gap-2 text-[#8E8E93]">
                  <span className="h-1.5 w-1.5 rounded-full bg-[#FFD60A]" />
                  <span className="truncate">PaymentService.authorize</span>
                </div>
                <div className="flex items-center gap-2 text-[#6E6E73]">
                  <span className="h-1.5 w-1.5 rounded-full bg-[#30D158]" />
                  <span className="truncate">OrderServiceTest · coverage</span>
                </div>
              </div>
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-0 bottom-0 h-14 bg-gradient-to-t from-[#08080A] to-transparent"
              />
            </div>

            <div className="mt-6 flex items-end justify-between gap-3">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Blast Radius.</strong>{" "}
                A clear hierarchy across every caller, override, and test impacted.
              </p>
              <Link
                href="/app"
                aria-label="Inspect blast radius workspace"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>
        </div>
      </section>

      {/* Section B: Review Workbench + Evidence Gate (Linear AI Workbench split panel style) */}
      <section className="pt-4">
        <motion.div
          initial={{ opacity: 0, y: 18 }}
          whileInView={{ opacity: 1, y: 0 }}
          viewport={{ once: true, amount: 0.25 }}
          transition={{ duration: 0.55, ease: [0.22, 1, 0.36, 1] }}
          className="max-w-2xl"
        >
          <h2 className="text-3xl font-semibold tracking-[-0.03em] text-[#F5F5F7] sm:text-[38px] sm:leading-[1.12]">
            The safest place to review AI-written code.
            <span className="block text-[#8E8E93]">
              Trace, verify, and ship pull requests with proof.
            </span>
          </h2>
        </motion.div>

        <div className="mt-10 grid divide-y divide-white/[0.08] overflow-hidden rounded-[18px] border border-white/[0.09] bg-[#08080A] lg:grid-cols-[1.35fr_0.95fr] lg:divide-x lg:divide-y-0">
          {/* Left Panel: Review Workbench Mock UI */}
          <div className="flex flex-col justify-between p-6">
            <div className="relative overflow-hidden rounded-xl border border-white/[0.08] bg-[#0D0D10]">
              {/* Miniature App Chrome */}
              <div className="flex items-center justify-between border-b border-white/[0.06] px-4 py-2.5">
                <div className="flex items-center gap-2 text-xs font-medium text-[#D4D4D8]">
                  <Feather className="h-3.5 w-3.5 text-[#0A84FF]" aria-hidden="true" />
                  <span>Workbench</span>
                </div>
                <span className="font-mono text-[10px] text-[#6E6E73]">feat/async-checkout</span>
              </div>

              <div className="grid sm:grid-cols-[0.82fr_1.18fr]">
                {/* Left miniature run sidebar */}
                <div className="space-y-1.5 border-r border-white/[0.06] p-3 text-[11px]">
                  <p className="px-2 py-1 font-mono text-[10px] text-[#6E6E73]">Active Reviews</p>
                  <div className="rounded-lg bg-white/[0.06] px-2.5 py-1.5 text-[#F5F5F7]">
                    OrderService.checkout
                  </div>
                  <div className="px-2.5 py-1 text-[#6E6E73]">PaymentGateway.retry</div>
                  <div className="px-2.5 py-1 text-[#6E6E73]">InventoryLock.guard</div>
                </div>

                {/* Right miniature selector menu */}
                <div className="relative p-3">
                  <p className="font-mono text-[10px] text-[#6E6E73]">Analyzed in 420ms</p>
                  <div className="mt-2 rounded-xl border border-white/[0.1] bg-[#141418] p-1.5 shadow-2xl">
                    {ENGINE_CHECKS.map((check) => {
                      const active = selectedEngine === check;
                      return (
                        <button
                          key={check}
                          type="button"
                          onClick={() => setSelectedEngine(check)}
                          className={cn(
                            "flex w-full items-center justify-between rounded-lg px-2.5 py-1.5 text-left text-[11px] transition-colors",
                            active
                              ? "bg-white/[0.08] text-[#F5F5F7]"
                              : "text-[#8E8E93] hover:text-[#D4D4D8]"
                          )}
                        >
                          <span>{check}</span>
                          {active && <Check className="h-3 w-3 text-[#0A84FF]" aria-hidden="true" />}
                        </button>
                      );
                    })}
                  </div>
                </div>
              </div>

              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-0 bottom-0 h-10 bg-gradient-to-t from-[#08080A]/80 to-transparent"
              />
            </div>

            <div className="mt-6 flex items-end justify-between gap-4">
              <p className="max-w-md text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Review Workbench.</strong>{" "}
                A focused workspace for your repositories, dependency graphs, and review runs.
              </p>
              <Link
                href="/app"
                aria-label="Open Quill Workbench"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>

          {/* Right Panel: Grounded Evidence Gate */}
          <div className="flex flex-col justify-between p-6">
            <div className="relative flex flex-1 flex-col justify-between overflow-hidden rounded-xl border border-white/[0.08] bg-[#0D0D10] p-4">
              <div className="space-y-3">
                <p className="text-xs text-[#8E8E93]">
                  Finding gated against verified PostgreSQL symbol spans:
                </p>

                <div className="rounded-lg border border-white/[0.07] bg-black/50 p-3 font-mono text-[11px] leading-5 text-[#A1A1A6]">
                  <div>
                    <span className="text-[#FF7AB2]">record</span>{" "}
                    <span className="text-[#67D4FF]">EvidenceSpan</span> {"("}
                  </div>
                  <div className="pl-3">
                    file: <span className="text-[#7CE38B]">&quot;CheckoutController.java&quot;</span>,
                  </div>
                  <div className="pl-3">
                    lines: <span className="text-[#FFD60A]">37..41</span>,
                  </div>
                  <div className="pl-3">
                    status: <span className="text-[#FF6961]">&quot;BREAKING_CALLER&quot;</span>
                  </div>
                  <div>{")"}</div>
                </div>
              </div>

              <div className="mt-4 flex items-center justify-between rounded-lg border border-white/[0.08] bg-white/[0.03] px-3 py-2 text-xs text-[#6E6E73]">
                <span>Quill, verify CheckoutController callers...</span>
                <span className="font-mono text-[10px] text-[#0A84FF]">Verified</span>
              </div>
            </div>

            <div className="mt-6 flex items-end justify-between gap-4">
              <p className="text-[13px] leading-relaxed text-[#8E8E93]">
                <strong className="font-medium text-[#F5F5F7]">Evidence Gate.</strong>{" "}
                Every claim backed by indexed files, symbols, and reproducible checks.
              </p>
              <Link
                href="/app/pr"
                aria-label="Explore pull request evidence"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-[#A1A1A6] transition-colors duration-150 hover:border-white/[0.22] hover:text-[#F5F5F7]"
              >
                <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </div>
          </div>
        </div>
      </section>
    </div>
  );
}
