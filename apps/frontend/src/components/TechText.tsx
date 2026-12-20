"use client";

import { useEffect, useRef, type CSSProperties } from "react";
import "./TechText.css";

export interface TechTextProps {
  text?: string;
  fontFamily?: string;
  fontWeight?: number;
  fontSize?: number;
  letterSpacing?: number;
  align?: "left" | "center" | "right";
  color?: string;
  accentColor?: string;
  reveal?: "area" | "letter" | "off";
  reach?: number;
  softness?: number;
  dashLength?: number;
  dashGap?: number;
  lineStyle?: "dashed" | "solid";
  strokeWidth?: number;
  specks?: number;
  selection?: boolean;
  labels?: boolean;
  draggable?: boolean;
  bounce?: number;
  clickKick?: boolean;
  intro?: "none" | "type" | "assemble" | "metrics";
  introDuration?: number;
  guides?: boolean;
  sweep?: boolean;
  speed?: number;
  className?: string;
  style?: CSSProperties;
}

interface GlyphSprite {
  canvas: HTMLCanvasElement;
  left: number;
  top: number;
}

interface GlyphBox {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
}

interface GlyphState {
  char: string;
  index: number;
  x: number;
  box: GlyphBox;
  offsetX: number;
  offsetY: number;
  vx: number;
  vy: number;
  outlineAmount: number;
  shown: number;
  fill: GlyphSprite;
  outline: GlyphSprite;
}

interface GuideLine {
  y: number;
  label: string;
}

interface LayoutMetrics {
  size: number;
  baseline: number;
  left: number;
  right: number;
  top: number;
  bottom: number;
  lines: GuideLine[];
}

interface KickImpulse {
  index: number;
  triggerAt: number;
  velocity: number;
}

const MONO_FONT = "10px ui-monospace, SFMono-Regular, Menlo, Consolas, monospace";
const INHERIT_PATTERN = /^(currentcolor|inherit)$/i;
const SPRING_STIFFNESS = 320;
const INTRO_DELAY_SEC = 0.15;

function dampTowards(current: number, target: number, dt: number, tau: number): number {
  return current + (target - current) * (1 - Math.exp(-dt / Math.max(0.001, tau)));
}

function clampUnit(value: number): number {
  return Math.min(1, Math.max(0, Number.isFinite(value) ? value : 0));
}

function smoothStep(edge0: number, edge1: number, x: number): number {
  const t = clampUnit((x - edge0) / Math.max(0.0001, edge1 - edge0));
  return t * t * (3 - 2 * t);
}

function hashNoise(a: number, b: number, c: number, d = 0): number {
  let h = 2166136261;
  const inputs = [a | 0, b | 0, c | 0, d | 0];
  for (const val of inputs) {
    h = Math.imul(h ^ val, 16777619);
    h ^= h >>> 13;
    h = Math.imul(h, 0x5bd1e995);
    h ^= h >>> 15;
  }
  return (h >>> 0) / 4294967296;
}

function perimeterSample(
  dist: number,
  x1: number,
  y1: number,
  w: number,
  h: number
): [number, number, number, number] {
  const peri = 2 * (w + h);
  let d = ((dist % peri) + peri) % peri;
  if (d < w) return [x1 + d, y1, 0, -1];
  d -= w;
  if (d < h) return [x1 + w, y1 + d, 1, 0];
  d -= h;
  if (d < w) return [x1 + w - d, y1 + h, 0, 1];
  d -= w;
  return [x1, y1 + h - d, -1, 0];
}

export default function TechText({
  text = "React Bits",
  fontFamily = "",
  fontWeight = 600,
  fontSize = 150,
  letterSpacing = -0.05,
  align = "center",
  color = "currentColor",
  accentColor = "currentColor",
  reveal = "letter",
  reach = 200,
  softness = 0.7,
  dashLength = 4,
  dashGap = 2,
  lineStyle = "dashed",
  strokeWidth = 1.5,
  specks = 15,
  selection = true,
  labels = true,
  draggable = true,
  bounce = 0.4,
  clickKick = true,
  intro = "none",
  introDuration = 2,
  guides = false,
  sweep = true,
  speed = 1,
  className = "",
  style,
}: TechTextProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const wakeRef = useRef<() => void>(() => {});
  const configRef = useRef({
    text,
    fontFamily,
    fontWeight,
    fontSize,
    letterSpacing,
    align,
    color,
    accentColor,
    reveal,
    reach,
    softness,
    dashLength,
    dashGap,
    lineStyle,
    strokeWidth,
    specks,
    selection,
    labels,
    draggable,
    bounce,
    clickKick,
    intro,
    introDuration,
    guides,
    sweep,
    speed,
  });

  useEffect(() => {
    configRef.current = {
      text,
      fontFamily,
      fontWeight,
      fontSize,
      letterSpacing,
      align,
      color,
      accentColor,
      reveal,
      reach,
      softness,
      dashLength,
      dashGap,
      lineStyle,
      strokeWidth,
      specks,
      selection,
      labels,
      draggable,
      bounce,
      clickKick,
      intro,
      introDuration,
      guides,
      sweep,
      speed,
    };
    wakeRef.current();
  });

  useEffect(() => {
    if (typeof window === "undefined") {
      return undefined;
    }

    const container = containerRef.current;
    const canvas = canvasRef.current;
    if (!container || !canvas) {
      return undefined;
    }

    let ctx: CanvasRenderingContext2D | null = null;
    let scratchCtx: CanvasRenderingContext2D | null = null;
    try {
      ctx = canvas.getContext("2d");
      const scratch = document.createElement("canvas");
      scratchCtx = scratch.getContext("2d");
    } catch {
      return undefined;
    }
    if (!ctx || !scratchCtx) {
      return undefined;
    }

    const reducedMotion = Boolean(
      window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches
    );
    let width = 1;
    let height = 1;
    let dpr = 1;
    let rafId = 0;
    let lastTime = performance.now();
    let isVisible = true;
    let alive = true;
    let sizeDirty = true;
    let layoutSignature = "";
    let loadedFontQuery = "";
    let fontsReady = !document.fonts;
    let layout: LayoutMetrics | null = null;
    let glyphs: GlyphState[] = [];
    let presence = 0;
    let sweepClock = 0;
    let pulseClock = 0;
    let lensPlaced = false;
    let draggingIndex = -1;
    let currentCursor = "";
    let introElapsed = 0;
    let activeIntro = "";
    let guideAlpha = 0;

    const impulses: KickImpulse[] = [];
    const pointer = { x: 0, y: 0, inside: false };
    const press = { x: 0, y: 0, at: 0, index: -1 };
    const grabOffset = { x: 0, y: 0 };
    const lens = { x: 0, y: 0 };
    const frame = { x1: 0, y1: 0, x2: 0, y2: 0, alpha: 0, index: -1 };

    const resolveFamily = (cfg: typeof configRef.current): string => {
      if (cfg.fontFamily && cfg.fontFamily.trim().length > 0) {
        return cfg.fontFamily;
      }
      return getComputedStyle(container).fontFamily || "sans-serif";
    };

    const resolveColors = (cfg: typeof configRef.current): { ink: string; accent: string } => {
      const inherited = getComputedStyle(container).color || "#f5f5f7";
      const pick = (val: string) =>
        !val || INHERIT_PATTERN.test(val.trim()) ? inherited : val;
      return {
        ink: pick(cfg.color),
        accent: pick(cfg.accentColor),
      };
    };

    const applyFont = (
      target: CanvasRenderingContext2D,
      cfg: typeof configRef.current,
      pxSize: number
    ) => {
      target.font = `${cfg.fontWeight} ${pxSize}px ${resolveFamily(cfg)}`;
      if ("letterSpacing" in target) {
        (target as CanvasRenderingContext2D & { letterSpacing: string }).letterSpacing =
          `${cfg.letterSpacing * pxSize}px`;
      }
      target.textAlign = "left";
      target.textBaseline = "alphabetic";
    };

    const renderGlyphSprite = (
      cfg: typeof configRef.current,
      metrics: LayoutMetrics,
      char: string,
      glyphX: number,
      box: GlyphBox,
      asOutline: boolean,
      ink: string
    ): GlyphSprite => {
      const pad = Math.ceil(cfg.strokeWidth * 2 + 4);
      const left = box.x1 - pad;
      const top = box.y1 - pad;
      const spriteW = Math.max(1, box.x2 - box.x1 + pad * 2);
      const spriteH = Math.max(1, box.y2 - box.y1 + pad * 2);
      const spriteCanvas = document.createElement("canvas");
      spriteCanvas.width = Math.max(1, Math.ceil(spriteW * dpr));
      spriteCanvas.height = Math.max(1, Math.ceil(spriteH * dpr));
      const c = spriteCanvas.getContext("2d");
      if (c) {
        c.setTransform(dpr, 0, 0, dpr, -left * dpr, -top * dpr);
        applyFont(c, cfg, metrics.size);
        if (asOutline) {
          c.lineJoin = "round";
          c.lineCap = "butt";
          c.lineWidth = cfg.strokeWidth * 2;
          c.strokeStyle = ink;
          if (cfg.lineStyle !== "solid") {
            c.setLineDash([Math.max(1, cfg.dashLength), Math.max(1, cfg.dashGap)]);
          }
          c.strokeText(char, glyphX, metrics.baseline);
          c.setLineDash([]);
          c.globalCompositeOperation = "destination-out";
          c.fillStyle = "#000000";
          c.fillText(char, glyphX, metrics.baseline);
          c.globalCompositeOperation = "source-over";
        } else {
          c.fillStyle = ink;
          c.fillText(char, glyphX, metrics.baseline);
        }
      }
      return { canvas: spriteCanvas, left, top };
    };

    const invalidateLayout = () => {
      layoutSignature = "";
      wakeRef.current();
    };

    const onFontsReady = () => {
      fontsReady = true;
      invalidateLayout();
    };

    const ensureLayout = (cfg: typeof configRef.current, ink: string): LayoutMetrics => {
      const fam = resolveFamily(cfg);
      const nextSig = [
        cfg.text,
        fam,
        cfg.fontWeight,
        cfg.fontSize,
        cfg.letterSpacing,
        cfg.align,
        ink,
        cfg.dashLength,
        cfg.dashGap,
        cfg.strokeWidth,
        cfg.lineStyle,
        width,
        height,
        dpr,
      ].join("|");

      if (nextSig === layoutSignature && layout) {
        return layout;
      }
      layoutSignature = nextSig;

      const fontSpec = `${cfg.fontWeight} 64px ${fam}`;
      if (document.fonts && fontSpec !== loadedFontQuery) {
        loadedFontQuery = fontSpec;
        document.fonts.load(fontSpec, cfg.text).then(invalidateLayout, invalidateLayout);
      }

      const probe = scratchCtx;
      applyFont(probe, cfg, cfg.fontSize);
      let measured = probe.measureText(cfg.text);
      const measuredW = Math.max(
        measured.actualBoundingBoxLeft + measured.actualBoundingBoxRight,
        measured.width,
        1
      );
      const measuredH = Math.max(
        measured.actualBoundingBoxAscent + measured.actualBoundingBoxDescent,
        cfg.fontSize * 0.72,
        1
      );
      const fitScale = Math.min(1, (width * 0.9) / measuredW, (height * 0.72) / measuredH);
      const size = cfg.fontSize * fitScale;

      applyFont(probe, cfg, size);
      measured = probe.measureText(cfg.text);
      const inkW = Math.max(
        measured.actualBoundingBoxLeft + measured.actualBoundingBoxRight,
        measured.width
      );
      const ascent = measured.actualBoundingBoxAscent || size * 0.72;
      const descent = measured.actualBoundingBoxDescent || size * 0.16;
      const inkH = ascent + descent;

      const margin = width * 0.05;
      const originX =
        cfg.align === "left"
          ? margin
          : cfg.align === "right"
            ? width - margin - inkW
            : (width - inkW) / 2;
      const textX = originX + (measured.actualBoundingBoxLeft || 0);
      const baseline = (height - inkH) / 2 + ascent;

      const xHeight = baseline - (probe.measureText("x").actualBoundingBoxAscent || size * 0.48);
      const capHeight = baseline - (probe.measureText("H").actualBoundingBoxAscent || size * 0.7);
      const descender = baseline + (probe.measureText("p").actualBoundingBoxDescent || size * 0.18);

      const nextMetrics: LayoutMetrics = {
        size,
        baseline,
        left: textX - (measured.actualBoundingBoxLeft || 0),
        right: textX + (measured.actualBoundingBoxRight || inkW),
        top: baseline - ascent,
        bottom: baseline + descent,
        lines: [
          { y: baseline, label: "baseline" },
          { y: xHeight, label: "x-height" },
          { y: capHeight, label: "cap height" },
          { y: descender, label: "descender" },
        ],
      };
      layout = nextMetrics;

      const chars = Array.from(cfg.text);
      const prevGlyphs = glyphs;
      glyphs = [];
      let prefix = "";

      chars.forEach((char, idx) => {
        prefix += char;
        if (!char.trim()) {
          return;
        }
        const own = probe.measureText(char);
        const prefixWidth = probe.measureText(prefix).width;
        const charWidth = own.width || size * 0.5;
        const gx = textX + prefixWidth - charWidth;
        const charAscent = own.actualBoundingBoxAscent || size * 0.7;
        const charDescent = own.actualBoundingBoxDescent || size * 0.15;
        const box: GlyphBox = {
          x1: gx - (own.actualBoundingBoxLeft || 0),
          y1: baseline - charAscent,
          x2: gx + (own.actualBoundingBoxRight || charWidth),
          y2: baseline + charDescent,
        };
        const kept = prevGlyphs[glyphs.length];
        const same = kept?.char === char && kept.index === idx;

        glyphs.push({
          char,
          index: idx,
          x: gx,
          box,
          offsetX: same ? kept.offsetX : 0,
          offsetY: same ? kept.offsetY : 0,
          vx: same ? kept.vx : 0,
          vy: same ? kept.vy : 0,
          outlineAmount: same ? kept.outlineAmount : 0,
          shown: same ? kept.shown : 1,
          fill: renderGlyphSprite(cfg, nextMetrics, char, gx, box, false, ink),
          outline: renderGlyphSprite(cfg, nextMetrics, char, gx, box, true, ink),
        });
      });

      if (draggingIndex >= 0 && glyphs[draggingIndex]?.index !== prevGlyphs[draggingIndex]?.index) {
        draggingIndex = -1;
      }
      if (frame.index >= 0 && glyphs[frame.index]?.char !== prevGlyphs[frame.index]?.char) {
        frame.index = -1;
      }
      return nextMetrics;
    };

    const hitTestGlyph = (x: number, y: number): number => {
      if (!layout || y < layout.top - 16 || y > layout.bottom + 16) {
        return -1;
      }
      let bestIdx = -1;
      let bestDist = Infinity;
      glyphs.forEach((g, idx) => {
        const left = g.box.x1 + g.offsetX;
        const right = g.box.x2 + g.offsetX;
        const dx = x < left ? left - x : x > right ? x - right : 0;
        if (dx < bestDist) {
          bestDist = dx;
          bestIdx = idx;
        }
      });
      return bestDist < 24 ? bestIdx : -1;
    };

    const drawSprite = (sprite: GlyphSprite, dx: number, dy: number) => {
      ctx.drawImage(
        sprite.canvas,
        Math.round((sprite.left + dx) * dpr),
        Math.round((sprite.top + dy) * dpr)
      );
    };

    const crisp = (val: number) => (Math.round(val * dpr) + 0.5) / dpr;

    const drawSpecksAndTrace = (cfg: typeof configRef.current, alpha: number, accent: string) => {
      const w = frame.x2 - frame.x1;
      const h = frame.y2 - frame.y1;
      if (w < 2 || h < 2) return;
      const peri = 2 * (w + h);
      const seed = frame.index + 1;
      const grid = 3;
      ctx.fillStyle = accent;
      ctx.strokeStyle = accent;

      for (let k = 0; k < cfg.specks; k++) {
        const period = 0.5 + hashNoise(seed, k, 11) * 1.2;
        const phase = pulseClock / period + hashNoise(seed, k, 17);
        const cycle = Math.floor(phase);
        const life = phase - cycle;
        if (life > 0.7) continue;

        const [px, py, nx, ny] = perimeterSample(
          hashNoise(seed, k, cycle) * peri,
          frame.x1,
          frame.y1,
          w,
          h
        );
        const rSize = hashNoise(seed, k, cycle, 2);
        const size = rSize < 0.5 ? 2 : rSize < 0.78 ? 3 : rSize < 0.92 ? 4 : 6;
        const out = (size >= 4 ? 5 : 3) + Math.floor(hashNoise(seed, k, cycle, 1) * 3) * grid;
        const x = frame.x1 + Math.round((px + nx * out - frame.x1) / grid) * grid;
        const y = frame.y1 + Math.round((py + ny * out - frame.y1) / grid) * grid;
        const tone = hashNoise(seed, k, cycle, 3);
        const blink = life < 0.06 || (life > 0.32 && life < 0.36) ? 0.35 : 1;
        ctx.globalAlpha = alpha * (0.3 + 0.55 * tone) * blink;

        const left = Math.round(x - size / 2);
        const top = Math.round(y - size / 2);
        if (tone < 0.3) {
          ctx.strokeRect(left + 0.5, top + 0.5, size, size);
        } else {
          ctx.fillRect(left, top, size, size);
        }
      }

      for (let runner = 0; runner < 2; runner++) {
        const head = (pulseClock * 0.42 * cfg.speed + runner * 0.5) * peri;
        for (let seg = 0; seg < 4; seg++) {
          const [rx, ry] = perimeterSample(head - seg * 5, frame.x1, frame.y1, w, h);
          const dot = seg === 0 ? 2.5 : 1.5;
          ctx.globalAlpha = alpha * [0.9, 0.55, 0.3, 0.14][seg];
          ctx.fillRect(Math.round(rx - dot / 2), Math.round(ry - dot / 2), dot, dot);
        }
      }
      ctx.globalAlpha = 1;
    };

    const drawSelectionFrame = (cfg: typeof configRef.current, accent: string) => {
      const activeGlyph = glyphs[frame.index];
      if (!activeGlyph || frame.alpha < 0.01) return;
      const a = frame.alpha;
      const x1 = crisp(frame.x1);
      const y1 = crisp(frame.y1);
      const x2 = crisp(frame.x2);
      const y2 = crisp(frame.y2);

      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.fillStyle = accent;
      ctx.strokeStyle = accent;
      ctx.lineWidth = 1;

      const distMoved = Math.hypot(activeGlyph.offsetX, activeGlyph.offsetY);
      if (distMoved > 1) {
        const cx = (activeGlyph.box.x1 + activeGlyph.box.x2) / 2;
        const cy = (activeGlyph.box.y1 + activeGlyph.box.y2) / 2;
        ctx.beginPath();
        ctx.moveTo(cx, cy);
        ctx.lineTo(cx + activeGlyph.offsetX, cy + activeGlyph.offsetY);
        ctx.setLineDash([3, 3]);
        ctx.globalAlpha = 0.45 * a;
        ctx.stroke();
        ctx.setLineDash([]);
      }

      ctx.beginPath();
      ctx.rect(x1, y1, x2 - x1, y2 - y1);
      ctx.globalAlpha = 0.5 * a;
      ctx.stroke();

      ctx.beginPath();
      const handleSize = 4;
      const corners: [number, number][] = [
        [x1, y1],
        [x2, y1],
        [x2, y2],
        [x1, y2],
      ];
      for (const [cx, cy] of corners) {
        ctx.rect(Math.round(cx) - 2, Math.round(cy) - 2, handleSize, handleSize);
      }
      ctx.globalAlpha = 0.95 * a;
      ctx.fill();
      ctx.globalAlpha = 1;

      if (cfg.specks > 0) {
        drawSpecksAndTrace(cfg, a, accent);
      }

      if (cfg.labels) {
        ctx.font = MONO_FONT;
        ctx.textAlign = "left";
        ctx.textBaseline = "bottom";
        ctx.fillStyle = accent;
        ctx.globalAlpha = 0.7 * a;
        const textLabel =
          distMoved > 1
            ? `${Math.round(activeGlyph.offsetX)}, ${Math.round(-activeGlyph.offsetY)}`
            : `${activeGlyph.char} ${Math.round(activeGlyph.box.x2 - activeGlyph.box.x1)}×${Math.round(activeGlyph.box.y2 - activeGlyph.box.y1)}`;
        ctx.fillText(textLabel, Math.round(frame.x1), Math.round(frame.y1) - 5);
        ctx.globalAlpha = 1;
      }
    };

    const drawGuides = (metrics: LayoutMetrics, accent: string, alpha: number) => {
      const pad = Math.max(8, metrics.size * 0.12);
      const x1 = Math.round(metrics.left - pad);
      const x2 = Math.round(metrics.right + pad);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.strokeStyle = accent;
      ctx.lineWidth = 1;
      ctx.globalAlpha = alpha * 0.45;
      for (const line of metrics.lines) {
        const y = crisp(line.y);
        ctx.beginPath();
        ctx.moveTo(x1, y);
        ctx.lineTo(x2, y);
        ctx.stroke();
      }
      ctx.globalAlpha = 1;
    };

    const triggerKick = (idx: number) => {
      const cfg = configRef.current;
      const strength = (layout ? layout.size : 40) * 10;
      impulses.push({ index: idx, triggerAt: pulseClock, velocity: strength });
      for (let d = 1; d < glyphs.length; d++) {
        const vel = strength * Math.pow(0.62, d);
        if (vel < 24) break;
        for (const neighbor of [idx - d, idx + d]) {
          if (neighbor >= 0 && neighbor < glyphs.length) {
            impulses.push({
              index: neighbor,
              triggerAt: pulseClock + d * 0.055,
              velocity: vel * (cfg.bounce > 0 ? 1 : 0.7),
            });
          }
        }
      }
      wakeRef.current();
    };

    const frameTick = (now: number) => {
      rafId = 0;
      const cfg = configRef.current;
      if (sizeDirty) {
        sizeDirty = false;
        width = Math.max(1, container.clientWidth);
        height = Math.max(1, container.clientHeight);
        dpr = Math.min(window.devicePixelRatio || 1, 2);
        const pw = Math.round(width * dpr);
        const ph = Math.round(height * dpr);
        if (canvas.width !== pw) canvas.width = pw;
        if (canvas.height !== ph) canvas.height = ph;
      }

      const dt = Math.min(0.05, Math.max(0.001, (now - lastTime) / 1000));
      lastTime = now;

      const { ink, accent } = resolveColors(cfg);
      const metrics = ensureLayout(cfg, ink);
      const damping = 2 * Math.sqrt(SPRING_STIFFNESS) * (1 - clampUnit(cfg.bounce) * 0.96);

      if (cfg.intro !== activeIntro) {
        activeIntro = cfg.intro;
        introElapsed = 0;
      }
      const introActive = activeIntro !== "none" && !reducedMotion && glyphs.length > 0;
      if (introActive && fontsReady) introElapsed += dt;
      const introProgress = introActive
        ? clampUnit((introElapsed - INTRO_DELAY_SEC) / Math.max(0.3, cfg.introDuration))
        : 1;
      const introducing = introActive && introProgress < 1;

      const sweeping =
        !introducing && cfg.sweep && !reducedMotion && !pointer.inside && draggingIndex < 0;
      if (sweeping) sweepClock += dt * cfg.speed;
      pulseClock += dt;

      let targetX = pointer.x;
      let targetY = pointer.y;
      if (sweeping) {
        targetX = metrics.left + (metrics.right - metrics.left) * (0.5 - 0.5 * Math.cos(sweepClock * 0.48));
        targetY =
          metrics.top + (metrics.bottom - metrics.top) * (0.45 + 0.1 * Math.sin(sweepClock * 0.8));
      }

      const isActive = !introducing && (pointer.inside || sweeping || draggingIndex >= 0);
      if (isActive && !lensPlaced) {
        lens.x = targetX;
        lens.y = targetY;
      }
      if (isActive) {
        const tau = pointer.inside ? 0.05 : 0.22;
        lens.x = dampTowards(lens.x, targetX, dt, tau);
        lens.y = dampTowards(lens.y, targetY, dt, tau);
      }
      lensPlaced = isActive;

      presence = dampTowards(
        presence,
        cfg.reveal === "area" && isActive && draggingIndex < 0 ? 1 : 0,
        dt,
        0.16
      );

      for (let i = impulses.length - 1; i >= 0; i--) {
        if (impulses[i].triggerAt <= pulseClock) {
          const g = glyphs[impulses[i].index];
          if (g) g.vy -= impulses[i].velocity;
          impulses.splice(i, 1);
        }
      }

      let moving = false;
      glyphs.forEach((g, idx) => {
        if (idx === draggingIndex) {
          g.offsetX = dampTowards(g.offsetX, pointer.x - grabOffset.x, dt, 0.03);
          g.offsetY = dampTowards(g.offsetY, pointer.y - grabOffset.y, dt, 0.03);
          g.vx = 0;
          g.vy = 0;
          moving = true;
          return;
        }
        if (Math.abs(g.offsetX) < 0.05 && Math.abs(g.offsetY) < 0.05 && Math.hypot(g.vx, g.vy) < 0.5) {
          g.offsetX = 0;
          g.offsetY = 0;
          g.vx = 0;
          g.vy = 0;
          return;
        }
        g.vx += (-SPRING_STIFFNESS * g.offsetX - damping * g.vx) * dt;
        g.vy += (-SPRING_STIFFNESS * g.offsetY - damping * g.vy) * dt;
        g.offsetX += g.vx * dt;
        g.offsetY += g.vy * dt;
        moving = true;
      });

      const focusIdx = introducing
        ? -1
        : draggingIndex >= 0
          ? draggingIndex
          : isActive
            ? hitTestGlyph(lens.x, lens.y)
            : -1;

      if (focusIdx >= 0 && cfg.selection) {
        const g = glyphs[focusIdx];
        const pad = Math.min(5, Math.max(3, metrics.size * 0.14));
        const bx1 = g.box.x1 + g.offsetX - pad;
        const by1 = g.box.y1 + g.offsetY - pad;
        const bx2 = g.box.x2 + g.offsetX + pad;
        const by2 = g.box.y2 + g.offsetY + pad;
        if (frame.index < 0 || frame.alpha < 0.02) {
          frame.x1 = bx1;
          frame.y1 = by1;
          frame.x2 = bx2;
          frame.y2 = by2;
        } else {
          const glide = focusIdx === draggingIndex ? 0.02 : 0.08;
          frame.x1 = dampTowards(frame.x1, bx1, dt, glide);
          frame.y1 = dampTowards(frame.y1, by1, dt, glide);
          frame.x2 = dampTowards(frame.x2, bx2, dt, glide);
          frame.y2 = dampTowards(frame.y2, by2, dt, glide);
        }
        frame.index = focusIdx;
      }
      frame.alpha = dampTowards(frame.alpha, focusIdx >= 0 && cfg.selection ? 1 : 0, dt, 0.1);

      glyphs.forEach((g, idx) => {
        const target =
          cfg.reveal === "letter" && idx === focusIdx && idx !== draggingIndex
            ? 1
            : cfg.reveal === "area" && isActive && draggingIndex < 0
              ? Math.max(
                  0,
                  1 -
                    smoothStep(
                      cfg.reach * (1 - clampUnit(cfg.softness)),
                      Math.max(1, cfg.reach),
                      Math.hypot(
                        (g.box.x1 + g.box.x2) / 2 - lens.x,
                        (g.box.y1 + g.box.y2) / 2 - lens.y
                      )
                    )
                ) * presence
              : 0;
        g.outlineAmount = dampTowards(g.outlineAmount, target, dt, 0.09);
        if (Math.abs(g.outlineAmount - target) > 0.002) {
          moving = true;
        } else {
          g.outlineAmount = target;
        }
      });

      guideAlpha = dampTowards(
        guideAlpha,
        cfg.guides && !introducing && focusIdx >= 0 ? 1 : 0,
        dt,
        0.14
      );

      const hovering = !introducing && focusIdx >= 0 && pointer.inside;
      const desiredCursor =
        draggingIndex >= 0
          ? "grabbing"
          : hovering && cfg.draggable
            ? "grab"
            : hovering && cfg.clickKick
              ? "pointer"
              : "";
      if (desiredCursor !== currentCursor) {
        currentCursor = desiredCursor;
        container.style.cursor = desiredCursor;
      }

      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.globalCompositeOperation = "source-over";
      ctx.globalAlpha = 1;
      ctx.clearRect(0, 0, canvas.width, canvas.height);

      for (const g of glyphs) {
        const moved = Math.hypot(g.offsetX, g.offsetY);
        if (moved > 1) {
          ctx.globalAlpha = Math.min(1, moved / 24) * 0.55;
          drawSprite(g.outline, 0, 0);
          ctx.globalAlpha = 1;
        }
      }

      if (guideAlpha > 0.005) {
        drawGuides(metrics, accent, guideAlpha * 0.6);
      }

      for (const g of glyphs) {
        if (g.shown < 0.001) continue;
        if (g.outlineAmount < 0.999) {
          ctx.globalAlpha = (1 - g.outlineAmount) * g.shown;
          drawSprite(g.fill, g.offsetX, g.offsetY);
        }
        if (g.outlineAmount > 0.001) {
          ctx.globalAlpha = g.outlineAmount * g.shown;
          drawSprite(g.outline, g.offsetX, g.offsetY);
        }
        ctx.globalAlpha = 1;
      }

      drawSelectionFrame(cfg, accent);

      const settling =
        moving ||
        introducing ||
        impulses.length > 0 ||
        (guideAlpha > 0.005 && guideAlpha < 0.995) ||
        (frame.alpha > 0.01 && frame.alpha < 0.99);

      if ((isActive || settling) && isVisible && alive) {
        rafId = requestAnimationFrame(frameTick);
      }
    };

    const wake = () => {
      if (rafId || !isVisible || !alive) return;
      lastTime = performance.now();
      rafId = requestAnimationFrame(frameTick);
    };
    wakeRef.current = wake;

    const handleResize = () => {
      sizeDirty = true;
      wake();
    };

    const updatePointer = (e: PointerEvent) => {
      const rect = container.getBoundingClientRect();
      pointer.x = e.clientX - rect.left;
      pointer.y = e.clientY - rect.top;
    };

    const onPointerMove = (e: PointerEvent) => {
      updatePointer(e);
      pointer.inside = true;
      wake();
    };

    const onPointerLeave = () => {
      if (draggingIndex >= 0) return;
      pointer.inside = false;
      wake();
    };

    const onPointerDown = (e: PointerEvent) => {
      updatePointer(e);
      pointer.inside = true;
      const cfg = configRef.current;
      const isPrimary = e.pointerType !== "mouse" || e.button === 0;
      const idx = isPrimary ? hitTestGlyph(pointer.x, pointer.y) : -1;
      press.x = pointer.x;
      press.y = pointer.y;
      press.at = performance.now();
      press.index = idx;
      if (cfg.draggable && idx >= 0 && glyphs[idx]) {
        draggingIndex = idx;
        grabOffset.x = pointer.x - glyphs[idx].offsetX;
        grabOffset.y = pointer.y - glyphs[idx].offsetY;
        container.setPointerCapture?.(e.pointerId);
      }
      wake();
    };

    const onPointerUp = (e: PointerEvent) => {
      if (draggingIndex >= 0) {
        draggingIndex = -1;
        container.releasePointerCapture?.(e.pointerId);
        const rect = container.getBoundingClientRect();
        pointer.inside =
          e.clientX >= rect.left &&
          e.clientX <= rect.right &&
          e.clientY >= rect.top &&
          e.clientY <= rect.bottom;
      }
      if (
        e.type === "pointerup" &&
        press.index >= 0 &&
        configRef.current.clickKick &&
        !reducedMotion &&
        performance.now() - press.at < 450
      ) {
        const rect = container.getBoundingClientRect();
        if (Math.hypot(e.clientX - rect.left - press.x, e.clientY - rect.top - press.y) < 6) {
          triggerKick(press.index);
        }
      }
      press.index = -1;
      wake();
    };

    container.addEventListener("pointermove", onPointerMove, { passive: true });
    container.addEventListener("pointerenter", onPointerMove, { passive: true });
    container.addEventListener("pointerdown", onPointerDown, { passive: true });
    container.addEventListener("pointerup", onPointerUp, { passive: true });
    container.addEventListener("pointercancel", onPointerUp, { passive: true });
    container.addEventListener("pointerleave", onPointerLeave, { passive: true });
    canvas.addEventListener("contextrestored", invalidateLayout);

    const resizeObserver =
      typeof ResizeObserver !== "undefined" ? new ResizeObserver(handleResize) : null;
    resizeObserver?.observe(container);
    window.addEventListener("resize", handleResize, { passive: true });

    const intersectionObserver =
      typeof IntersectionObserver !== "undefined"
        ? new IntersectionObserver((entries) => {
            const entry = entries[0];
            if (entry) {
              isVisible = entry.isIntersecting;
              wake();
            }
          })
        : null;
    intersectionObserver?.observe(container);

    const themeObserver =
      typeof MutationObserver !== "undefined" ? new MutationObserver(wake) : null;
    for (const node of [document.documentElement, document.body]) {
      if (node && themeObserver) {
        themeObserver.observe(node, {
          attributes: true,
          attributeFilter: ["class", "style", "data-theme"],
        });
      }
    }

    if (document.fonts) {
      document.fonts.ready.then(onFontsReady, onFontsReady);
    }

    handleResize();

    return () => {
      alive = false;
      cancelAnimationFrame(rafId);
      wakeRef.current = () => {};
      resizeObserver?.disconnect();
      intersectionObserver?.disconnect();
      themeObserver?.disconnect();
      window.removeEventListener("resize", handleResize);
      container.style.cursor = "";
      container.removeEventListener("pointermove", onPointerMove);
      container.removeEventListener("pointerenter", onPointerMove);
      container.removeEventListener("pointerdown", onPointerDown);
      container.removeEventListener("pointerup", onPointerUp);
      container.removeEventListener("pointercancel", onPointerUp);
      container.removeEventListener("pointerleave", onPointerLeave);
      canvas.removeEventListener("contextrestored", invalidateLayout);
    };
  }, []);

  return (
    <div
      ref={containerRef}
      className={`tech-text ${className}`.trim()}
      style={style}
      role="img"
      aria-label={text}
    >
      <canvas ref={canvasRef} className="tech-text-canvas" />
    </div>
  );
}
