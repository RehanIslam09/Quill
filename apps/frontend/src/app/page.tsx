"use client";

import Link from "next/link";
import { motion } from "motion/react";
import { ArrowRight, CheckCircle2, Database, GitBranch, ShieldCheck } from "lucide-react";
import SplitText from "@/components/SplitText";
import Magnet from "@/components/Magnet";
import { PillNav } from "@/components/layout/PillNav";
import { HeroAuroraBackground } from "@/components/landing/HeroAuroraBackground";
import { ProductDeckShowcase } from "@/components/landing/ProductDeckShowcase";
import { ShaderCard, type ShaderCardVariant } from "@/components/landing/ShaderCard";
import { GhostType } from "@/components/landing/GhostType";
import { QuillWorkflowShowcase } from "@/components/landing/QuillWorkflowShowcase";
import { QuillRoadmapShowcase } from "@/components/landing/QuillRoadmapShowcase";
import { QuillEndingSection } from "@/components/landing/QuillEndingSection";

const FEATURES: Array<{
  title: string;
  description: string;
  icon: typeof GitBranch;
  tag: string;
  variant: ShaderCardVariant;
  badgeClass: string;
}> = [
  {
    title: "Dependency Graph",
    description:
      "Combines SCIP Java inheritance and override edges with derived caller-callee traversal to trace multi-hop blast radius.",
    icon: GitBranch,
    tag: "PostgreSQL Recursive CTE",
    variant: "graph",
    badgeClass: "bg-[#0A84FF]/15 text-[#0A84FF]",
  },
  {
    title: "Hybrid Retrieval",
    description:
      "Fuses pgvector cosine similarity, code-normalized full-text search, and graph neighborhood expansion via Reciprocal Rank Fusion.",
    icon: Database,
    tag: "Vector + FTS + Graph",
    variant: "retrieval",
    badgeClass: "bg-[#7C6CFF]/15 text-[#9F92FF]",
  },
  {
    title: "Deterministic Guardrails",
    description:
      "Catches un-updated callers, signature breaks, and missing test coverage deterministically before AI reasoning runs.",
    icon: ShieldCheck,
    tag: "Zero Hallucination",
    variant: "guardrail",
    badgeClass: "bg-[#FF9F0A]/15 text-[#FFB340]",
  },
  {
    title: "Evaluation & Evidence",
    description:
      "Every AI finding is gated against indexed files, line spans, and symbol tables with explicit citations.",
    icon: CheckCircle2,
    tag: "Grounded Citations",
    variant: "evidence",
    badgeClass: "bg-[#30D158]/15 text-[#32D74B]",
  },
];

export default function LandingPage() {
  return (
    <div className="relative min-h-screen overflow-x-hidden bg-black text-[#F5F5F7]">
      <PillNav />

      <main>
        {/* Hero */}
        <section className="relative flex min-h-[88vh] flex-col items-center justify-center px-6 pt-28 pb-20">
          <HeroAuroraBackground />

          <div className="relative z-10 mx-auto flex max-w-5xl flex-col items-center text-center">
            <h1 className="quill-display max-w-3xl text-4xl leading-[1.05] text-[#F5F5F7] sm:text-6xl lg:text-[64px]">
              <SplitText
                text="Reviews that understand your whole codebase."
                delay={35}
                duration={0.65}
                ease="power3.out"
                splitType="words"
                from={{ opacity: 0, y: 24 }}
                to={{ opacity: 1, y: 0 }}
                textAlign="center"
              />
            </h1>

            <motion.p
              initial={{ opacity: 0, y: 16 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 0.6, delay: 0.25, ease: [0.22, 1, 0.36, 1] }}
              className="mt-5 max-w-2xl text-base leading-relaxed text-[#C7C7CC] sm:text-[19px]"
            >
              Quill traces the blast radius of every pull request before it merges.
            </motion.p>

            <motion.div
              initial={{ opacity: 0, y: 16 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 0.6, delay: 0.35, ease: [0.22, 1, 0.36, 1] }}
              className="mt-8 flex flex-wrap items-center justify-center gap-4"
            >
              <Magnet padding={48} magnetStrength={6}>
                <Link
                  href="/app"
                  className="inline-flex items-center gap-2 rounded-full bg-[#0A84FF] px-6 py-3 text-sm font-medium text-white shadow-[0_0_28px_-6px_rgba(10,132,255,0.65)] transition-opacity duration-150 hover:opacity-90 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
                >
                  <span>Open Workspace</span>
                  <ArrowRight className="h-4 w-4" aria-hidden="true" />
                </Link>
              </Magnet>

              <a
                href="#architecture"
                className="quill-glass inline-flex items-center rounded-full px-6 py-3 text-sm font-medium text-[#F5F5F7] transition-colors duration-150 hover:bg-white/[0.08] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
              >
                See how it works
              </a>
            </motion.div>

            <motion.p
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              transition={{ duration: 0.6, delay: 0.45 }}
              className="mt-4 text-[13px] text-[#8E8E93]"
            >
              Built for Spring Boot teams · Free for open source · Works with GitHub
            </motion.p>

            <ProductDeckShowcase />
          </div>
        </section>

        {/* Scroll Reveal Statement */}
        <section id="architecture" className="mx-auto max-w-5xl px-6 py-24">
          <motion.div
            initial={{ opacity: 0, y: 24 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.35 }}
            transition={{ duration: 0.65, ease: [0.22, 1, 0.36, 1] }}
            className="mx-auto max-w-3xl text-center"
          >
            <h2 className="quill-display min-h-[2.2em] text-3xl text-[#F5F5F7] sm:text-4xl">
              <GhostType
                prefix="Diff-only reviewers "
                completions={[
                  "miss broken callers three modules away.",
                  "miss transactional leaks across worker threads.",
                  "miss missing test coverage before merge.",
                ]}
              />
            </h2>
            <p className="mt-4 text-base leading-relaxed text-[#A1A1A6]">
              Quill indexes syntactic ASTs and SCIP semantics into PostgreSQL, expands context
              across callers and tests, and gates every finding against verifiable source spans.
            </p>
          </motion.div>

          {/* 4-Feature Shader Bento */}
          <div className="mt-14 grid gap-4 sm:grid-cols-2">
            {FEATURES.map((feature) => {
              const Icon = feature.icon;
              return (
                <ShaderCard
                  key={feature.title}
                  variant={feature.variant}
                  className="transition-transform duration-200 hover:-translate-y-0.5"
                >
                  <div className="flex items-center justify-between">
                    <span
                      className={`flex h-9 w-9 items-center justify-center rounded-full ${feature.badgeClass}`}
                    >
                      <Icon className="h-4 w-4" aria-hidden="true" />
                    </span>
                    <span className="font-mono text-[11px] text-[#6E6E73]">{feature.tag}</span>
                  </div>
                  <h3 className="mt-5 text-lg font-semibold text-[#F5F5F7]">{feature.title}</h3>
                  <p className="mt-2 text-sm leading-relaxed text-[#A1A1A6]">
                    {feature.description}
                  </p>
                </ShaderCard>
              );
            })}
          </div>
        </section>

        <QuillWorkflowShowcase />
        <QuillRoadmapShowcase />
      </main>

      <QuillEndingSection />
    </div>
  );
}
