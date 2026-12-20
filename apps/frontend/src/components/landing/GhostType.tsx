"use client";

import { useEffect, useRef, useState } from "react";
import { cn } from "@/lib/utils/cn";

interface GhostTypeProps {
  prefix: string;
  completions: string[];
  className?: string;
}

type Phase = "ghost" | "accepting" | "hold" | "selecting";

export function GhostType({ prefix, completions, className }: GhostTypeProps) {
  const containerRef = useRef<HTMLSpanElement | null>(null);
  const [inView, setInView] = useState(false);
  const [completionIdx, setCompletionIdx] = useState(0);
  const [phase, setPhase] = useState<Phase>("ghost");
  const [typedLen, setTypedLen] = useState(0);
  const [reducedMotion, setReducedMotion] = useState(false);

  const activeCompletion = completions[completionIdx] ?? completions[0] ?? "";

  useEffect(() => {
    if (typeof window === "undefined") return undefined;
    const isReduced = Boolean(
      window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches
    );

    const node = containerRef.current;
    if (!node || typeof IntersectionObserver === "undefined") {
      const id = window.requestAnimationFrame(() => {
        setReducedMotion(isReduced);
        setInView(true);
      });
      return () => window.cancelAnimationFrame(id);
    }

    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          setReducedMotion(isReduced);
          setInView(true);
        }
      },
      { threshold: 0.25 }
    );
    observer.observe(node);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    if (!inView || reducedMotion || completions.length === 0) {
      return undefined;
    }

    let timeoutId: number;

    if (phase === "ghost") {
      timeoutId = window.setTimeout(() => {
        setTypedLen(0);
        setPhase("accepting");
      }, 950);
    } else if (phase === "accepting") {
      if (typedLen < activeCompletion.length) {
        const step = Math.max(1, Math.min(2, activeCompletion.length - typedLen));
        timeoutId = window.setTimeout(() => {
          setTypedLen((prev) => prev + step);
        }, 28);
      } else {
        timeoutId = window.setTimeout(() => {
          setPhase("hold");
        }, 260);
      }
    } else if (phase === "hold") {
      timeoutId = window.setTimeout(() => {
        setPhase(completions.length > 1 ? "selecting" : "hold");
      }, 2400);
    } else if (phase === "selecting") {
      timeoutId = window.setTimeout(() => {
        setTypedLen(0);
        setCompletionIdx((prev) => (prev + 1) % completions.length);
        setPhase("ghost");
      }, 520);
    }

    return () => window.clearTimeout(timeoutId);
  }, [activeCompletion.length, completions.length, inView, phase, reducedMotion, typedLen]);

  const acceptedText =
    reducedMotion || phase === "hold" || phase === "selecting"
      ? activeCompletion
      : activeCompletion.slice(0, typedLen);

  const remainingGhost =
    phase === "ghost"
      ? activeCompletion
      : phase === "accepting"
        ? activeCompletion.slice(typedLen)
        : "";

  return (
    <span
      ref={containerRef}
      aria-label={`${prefix}${activeCompletion}`}
      className={cn("inline", className)}
    >
      <span className="text-[#F5F5F7]">{prefix}</span>

      {acceptedText && (
        <span
          className={cn(
            "transition-colors duration-300",
            phase === "selecting"
              ? "rounded-sm bg-[#7C6CFF]/30 text-[#F5F5F7]"
              : phase === "accepting"
                ? "text-[#B8B0FF]"
                : "text-[#F5F5F7]"
          )}
        >
          {acceptedText}
        </span>
      )}

      {!reducedMotion && phase !== "selecting" && (
        <span
          aria-hidden="true"
          className="mx-[1px] inline-block h-[0.9em] w-[2px] translate-y-[0.08em] animate-pulse bg-[#7C6CFF]"
        />
      )}

      {remainingGhost && (
        <span aria-hidden="true" className="text-[#F5F5F7]/28">
          {remainingGhost}
          {phase === "ghost" && (
            <kbd className="ml-2 inline-flex -translate-y-[0.14em] items-center rounded border border-white/[0.14] bg-white/[0.06] px-1.5 py-0.5 align-middle font-mono text-[11px] font-medium tracking-normal text-[#A1A1A6]">
              Tab
            </kbd>
          )}
        </span>
      )}
    </span>
  );
}
