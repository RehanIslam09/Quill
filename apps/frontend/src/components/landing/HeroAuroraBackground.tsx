"use client";

import { usePrefersReducedMotion } from "@/hooks/useReducedMotion";
import { HeroDotWaveCanvas } from "@/components/landing/HeroDotWaveCanvas";

export function HeroAuroraBackground() {
  const reducedMotion = usePrefersReducedMotion();

  return (
    <div
      aria-hidden="true"
      className="pointer-events-none absolute inset-0 overflow-hidden"
    >
      <HeroDotWaveCanvas reducedMotion={reducedMotion} />
      <div
        className="absolute inset-0"
        style={{
          background:
            "linear-gradient(to bottom, rgba(0,0,0,0.18) 0%, transparent 18%, transparent 62%, rgba(0,0,0,0.65) 86%, #000000 100%)",
        }}
      />
    </div>
  );
}
