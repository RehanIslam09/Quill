"use client";

import { useEffect, useRef } from "react";

interface HeroDotWaveCanvasProps {
  reducedMotion?: boolean;
}

export function HeroDotWaveCanvas({ reducedMotion = false }: HeroDotWaveCanvasProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);

  useEffect(() => {
    if (typeof window === "undefined") {
      return undefined;
    }
    const canvas = canvasRef.current;
    if (!canvas) {
      return undefined;
    }

    let ctx: CanvasRenderingContext2D | null = null;
    try {
      ctx = canvas.getContext("2d");
    } catch {
      return undefined;
    }
    if (!ctx) {
      return undefined;
    }

    let width = 1;
    let height = 1;
    let dpr = 1;
    let rafId = 0;
    let alive = true;
    const startTime = performance.now();

    const pointer = {
      targetX: -9999,
      targetY: -9999,
      x: -9999,
      y: -9999,
      strength: 0,
      inside: false,
    };

    const resize = () => {
      const parent = canvas.parentElement;
      width = Math.max(1, parent?.clientWidth ?? window.innerWidth);
      height = Math.max(1, parent?.clientHeight ?? 720);
      dpr = Math.min(window.devicePixelRatio || 1, 2);
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(height * dpr);
    };

    const onPointerMove = (e: PointerEvent) => {
      const rect = canvas.getBoundingClientRect();
      const px = e.clientX - rect.left;
      const py = e.clientY - rect.top;
      const within = px >= 0 && px <= rect.width && py >= 0 && py <= rect.height;
      pointer.inside = within;
      if (within) {
        if (pointer.x < -1000) {
          pointer.x = px;
          pointer.y = py;
        }
        pointer.targetX = px;
        pointer.targetY = py;
      }
    };

    const onPointerLeave = () => {
      pointer.inside = false;
    };

    const drawFrame = (t: number) => {
      if (!ctx) return;

      const targetStrength = pointer.inside ? 1 : 0;
      pointer.strength += (targetStrength - pointer.strength) * 0.1;
      if (pointer.inside) {
        pointer.x += (pointer.targetX - pointer.x) * 0.16;
        pointer.y += (pointer.targetY - pointer.y) * 0.16;
      }

      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, width, height);

      const spacing = 22;
      const cols = Math.ceil(width / spacing) + 2;
      const rows = Math.ceil((height * 0.92) / spacing) + 2;
      const offsetX = (width - (cols - 1) * spacing) * 0.5;
      const interactRadius = 175;
      const interactRadiusSq = interactRadius * interactRadius;

      for (let r = 0; r < rows; r++) {
        const gy = r * spacing + 8;
        const yNorm = gy / Math.max(1, height);

        const topFade = Math.min(1, gy / 48);
        const bottomFade = Math.max(0, 1 - Math.max(0, (yNorm - 0.58) / 0.34));
        const rowMask = topFade * bottomFade * bottomFade;
        if (rowMask <= 0.01) continue;

        for (let c = 0; c < cols; c++) {
          const gx = offsetX + c * spacing;
          const xNorm = gx / Math.max(1, width);

          const nx = gx * 0.011;
          const ny = gy * 0.013;
          const w1 = Math.sin(nx * 0.95 + ny * 0.65 - t * 1.15);
          const w2 = Math.sin(nx * -0.72 + ny * 1.05 + t * 0.88);
          const w3 = Math.cos(nx * 1.35 - ny * 0.45 + t * 0.62);
          const w4 = Math.sin((nx + ny) * 0.55 - t * 0.45);

          const raw = (w1 * 0.36 + w2 * 0.32 + w3 * 0.2 + w4 * 0.12 + 1) * 0.5;
          const elevation = Math.max(0, Math.min(1, raw));
          let crest = Math.pow(elevation, 1.55);

          // Interactive cursor magnetic swell & outward ripple
          let pushX = 0;
          let pushY = 0;
          let hoverBoost = 0;
          if (pointer.strength > 0.01) {
            const dx = gx - pointer.x;
            const dy = gy - pointer.y;
            const distSq = dx * dx + dy * dy;
            if (distSq < interactRadiusSq) {
              const dist = Math.sqrt(distSq);
              const falloff = Math.exp(-distSq / (2 * 82 * 82)) * pointer.strength;
              const ripple = Math.sin(dist * 0.065 - t * 4.2) * 0.5 + 0.5;
              hoverBoost = falloff * (0.65 + ripple * 0.35);
              crest = Math.min(1, crest + hoverBoost * 0.72);
              const inv = dist > 0.5 ? 1 / dist : 0;
              pushX = dx * inv * falloff * 7;
              pushY = dy * inv * falloff * 4 - falloff * 11;
            }
          }

          const edgeX = Math.min(1, Math.min(xNorm, 1 - xNorm) / 0.08);
          const centerDist = Math.hypot((xNorm - 0.5) * 1.3, (yNorm - 0.32) * 1.6);
          const textReadabilityMask = 0.52 + 0.48 * Math.min(1, centerDist * 1.35);

          const px = gx + pushX;
          const py = gy - (crest - 0.35) * 18 + pushY;
          const radius = 0.55 + crest * 2.85 + hoverBoost * 1.15;
          const alpha =
            rowMask * edgeX * textReadabilityMask * (0.14 + crest * 0.72 + hoverBoost * 0.14);
          if (alpha <= 0.015) continue;

          // Troughs: deep ink-indigo -> Crests: crisp Quill blue -> Interactive hover: electric cyan-blue
          const rCol = Math.round(40 + crest * 99 + hoverBoost * 45);
          const gCol = Math.round(62 + crest * 122 + hoverBoost * 48);
          const bCol = Math.round(135 + crest * 120);

          ctx.fillStyle = `rgba(${Math.min(255, rCol)}, ${Math.min(255, gCol)}, ${Math.min(255, bCol)}, ${Math.min(1, alpha).toFixed(3)})`;
          ctx.beginPath();
          ctx.arc(px, py, radius, 0, Math.PI * 2);
          ctx.fill();
        }
      }
    };

    const tick = (now: number) => {
      if (!alive) return;
      drawFrame((now - startTime) / 1000);
      if (!reducedMotion) {
        rafId = requestAnimationFrame(tick);
      }
    };

    resize();
    const ro = typeof ResizeObserver !== "undefined" ? new ResizeObserver(resize) : null;
    if (canvas.parentElement) ro?.observe(canvas.parentElement);
    window.addEventListener("resize", resize, { passive: true });
    window.addEventListener("pointermove", onPointerMove, { passive: true });
    document.addEventListener("mouseleave", onPointerLeave);

    if (reducedMotion) {
      drawFrame(1.2);
    } else {
      rafId = requestAnimationFrame(tick);
    }

    return () => {
      alive = false;
      cancelAnimationFrame(rafId);
      ro?.disconnect();
      window.removeEventListener("resize", resize);
      window.removeEventListener("pointermove", onPointerMove);
      document.removeEventListener("mouseleave", onPointerLeave);
    };
  }, [reducedMotion]);

  return (
    <canvas
      ref={canvasRef}
      aria-hidden="true"
      className="pointer-events-none block h-full w-full"
    />
  );
}
