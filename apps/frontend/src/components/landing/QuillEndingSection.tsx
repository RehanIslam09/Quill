"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { ArrowRight, Feather } from "lucide-react";
import FlexCarousel, { type FlexCarouselItem } from "@/components/FlexCarousel";

const QUILL_SHOWCASE_ITEMS: FlexCarouselItem[] = [
  {
    src: "/showcase/01-webhooks.svg",
    alt: "GitHub webhook HMAC verification and idempotent PR revision pipeline",
    title: "01 · GitHub Webhook Ingestion",
    subtitle: "HMAC-SHA256 · Immutable PR Revisions",
  },
  {
    src: "/showcase/02-ast-scip.svg",
    alt: "Tree-sitter Java 21 AST extraction paired with SCIP symbol resolution",
    title: "02 · Tree-Sitter & SCIP Parsing",
    subtitle: "Java 21 ASTs · Versioned Symbol Keys",
  },
  {
    src: "/showcase/03-blast-radius.svg",
    alt: "Multi-hop reverse dependency blast radius graph across modules",
    title: "03 · 2-Hop Blast Radius Graph",
    subtitle: "PostgreSQL Recursive CTE · Caller Tracing",
  },
  {
    src: "/showcase/04-hybrid-rag.svg",
    alt: "Hybrid vector cosine, full-text search, and call graph Reciprocal Rank Fusion",
    title: "04 · Hybrid Graph + Vector RAG",
    subtitle: "pgvector HNSW · FTS · RRF Context Window",
  },
  {
    src: "/showcase/05-guardrails.svg",
    alt: "Deterministic guardrails flagging breaking signatures and thread-bound transaction leaks",
    title: "05 · Deterministic Guardrails",
    subtitle: "Contract & @Transactional Checks First",
  },
  {
    src: "/showcase/06-evidence-gate.svg",
    alt: "Citation verification gate validating file paths, symbol keys, and source line spans",
    title: "06 · Grounded Citation Gate",
    subtitle: "100% Span-Verified Review Findings",
  },
  {
    src: "/showcase/07-autopilot.svg",
    alt: "Upcoming PR Autopilot rules scaffolding missing regression tests automatically",
    title: "07 · PR Autopilot (Coming Soon)",
    subtitle: "Automated Checks · Test Scaffolds",
  },
  {
    src: "/showcase/08-polyglot-mcp.svg",
    alt: "Planned TypeScript, Python, and Go indexing with Quill MCP context server",
    title: "08 · Polyglot Monorepos & Quill MCP",
    subtitle: "TypeScript · Python · Go · IDE Agents",
  },
];

const FOOTER_COLUMNS = [
  {
    heading: "Core Product",
    links: [
      { label: "Workspace", href: "/app" },
      { label: "Repositories", href: "/app/repositories" },
      { label: "Pull Requests", href: "/app/pr" },
      { label: "Connect GitHub", href: "/connect" },
      { label: "Settings", href: "/settings" },
    ],
  },
  {
    heading: "Capabilities",
    links: [
      { label: "Dependency Graph", href: "#architecture" },
      { label: "Hybrid Retrieval", href: "#architecture" },
      { label: "Guardrail Engine", href: "#architecture" },
      { label: "Evidence Gate", href: "#architecture" },
    ],
  },
  {
    heading: "Roadmap",
    links: [
      { label: "PR Autopilot", href: null },
      { label: "TypeScript SCIP", href: null },
      { label: "Python & Go Indexer", href: null },
      { label: "Quill MCP Server", href: null },
    ],
  },
  {
    heading: "Architecture",
    links: [
      { label: "PostgreSQL + pgvector", href: "#architecture" },
      { label: "Tree-Sitter Java", href: "#architecture" },
      { label: "Redis Job Coordination", href: "#architecture" },
      { label: "Workspace Security", href: "/settings" },
    ],
  },
  {
    heading: "Connect",
    links: [
      { label: "Open Dashboard", href: "/app" },
      { label: "GitHub Integration", href: "/connect" },
      { label: "Review Queue", href: "/app/pr" },
      { label: "Configuration", href: "/settings" },
    ],
  },
] as const;

export function QuillEndingSection() {
  const [webgl2Ready, setWebgl2Ready] = useState(false);

  useEffect(() => {
    if (typeof window === "undefined") return undefined;
    const raf = window.requestAnimationFrame(() => {
      try {
        const probe = document.createElement("canvas");
        const ctx = probe.getContext("webgl2");
        setWebgl2Ready(Boolean(ctx));
      } catch {
        setWebgl2Ready(false);
      }
    });
    return () => window.cancelAnimationFrame(raf);
  }, []);

  return (
    <footer className="border-t border-white/[0.08] bg-black">
      {/* Final Bold Heading + FlexCarousel Project Showcase */}
      <div className="mx-auto max-w-6xl px-6 pt-24 pb-16">
        <div className="mx-auto max-w-2xl text-center">
          <h2 className="text-4xl font-semibold tracking-[-0.035em] text-[#F5F5F7] sm:text-5xl sm:leading-[1.08]">
            Built for the future.
            <span className="block">Ready for your codebase.</span>
          </h2>

          <div className="mt-7 flex flex-wrap items-center justify-center gap-3">
            <Link
              href="/app"
              className="inline-flex items-center gap-2 rounded-full bg-[#F5F5F7] px-5 py-2 text-xs font-medium text-black transition-colors duration-150 hover:bg-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
            >
              <span>Open Workspace</span>
            </Link>
            <Link
              href="/connect"
              className="inline-flex items-center gap-2 rounded-full border border-white/[0.14] bg-white/[0.05] px-5 py-2 text-xs font-medium text-[#F5F5F7] transition-colors duration-150 hover:bg-white/[0.1] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
            >
              <span>Connect GitHub</span>
              <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
          </div>
        </div>

        {/* Full Platform & Roadmap Showcase Carousel directly beneath the ending headline */}
        <div className="relative mt-8 w-full" style={{ height: "540px" }}>
          {webgl2Ready ? (
            <FlexCarousel
              items={QUILL_SHOWCASE_ITEMS}
              preset="liquid"
              intro="rise"
              cardHeight={0.54}
              gap={16}
              radius={16}
              fit="natural"
              lensWidth={0.74}
              lensHeight={1.18}
              tilt={62}
              roundness={1}
              bend={0.34}
              reach={0.38}
              curl="twist"
              dispersion={0.45}
              liquid={0}
              followCursor={false}
              squeeze={0.2}
              focusOnClick
              autoplay={false}
              interval={4}
              captions
              captureWheel
            />
          ) : (
            <div
              role="region"
              aria-label="Quill platform showcase"
              className="grid h-full grid-cols-1 gap-4 overflow-hidden sm:grid-cols-2 lg:grid-cols-4"
            >
              {QUILL_SHOWCASE_ITEMS.slice(0, 4).map((item) => (
                <div
                  key={item.title}
                  className="flex flex-col justify-between rounded-2xl border border-white/[0.09] bg-[#0B0B10] p-5"
                >
                  <div>
                    <p className="font-mono text-xs text-[#0A84FF]">{item.subtitle}</p>
                    <h3 className="mt-2 text-sm font-semibold text-[#F5F5F7]">{item.title}</h3>
                  </div>
                  <p className="text-xs text-[#8E8E93]">{item.alt}</p>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      {/* Multi-Column Minimal Footer */}
      <div className="border-t border-white/[0.08]">
        <div className="mx-auto max-w-5xl px-6 py-16">
          <div className="grid gap-10 md:grid-cols-[0.7fr_repeat(5,1fr)]">
            <div>
              <Link
                href="/"
                aria-label="Quill home"
                className="inline-flex h-8 w-8 items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.04] text-[#F5F5F7] transition-colors hover:border-white/[0.2]"
              >
                <Feather className="h-4 w-4" aria-hidden="true" />
              </Link>
            </div>

            {FOOTER_COLUMNS.map((col) => (
              <div key={col.heading} className="space-y-3">
                <h3 className="text-xs font-medium text-[#F5F5F7]">{col.heading}</h3>
                <ul className="space-y-2.5 text-xs">
                  {col.links.map((item) => (
                    <li key={item.label}>
                      {item.href ? (
                        <Link
                          href={item.href}
                          className="text-[#6E6E73] transition-colors duration-150 hover:text-[#D4D4D8]"
                        >
                          {item.label}
                        </Link>
                      ) : (
                        <span className="text-[#52525B]">{item.label}</span>
                      )}
                    </li>
                  ))}
                </ul>
              </div>
            ))}
          </div>

          <div className="mt-14 flex flex-wrap items-center gap-6 text-xs text-[#52525B]">
            <span>Quill Code Intelligence</span>
            <Link href="/settings" className="transition-colors hover:text-[#8E8E93]">
              Security
            </Link>
            <a href="#architecture" className="transition-colors hover:text-[#8E8E93]">
              Architecture
            </a>
          </div>
        </div>
      </div>
    </footer>
  );
}
