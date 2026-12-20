"use client";

import { useEffect, useRef, useState, type ReactNode } from "react";
import { cn } from "@/lib/utils/cn";

export type ShaderCardVariant = "graph" | "retrieval" | "guardrail" | "evidence";

interface ShaderVariantConfig {
  outer: [number, number, number];
  mid: [number, number, number];
  core: [number, number, number];
  scale: number;
  speed: number;
  mode: number;
  hoverBorder: string;
  hoverGlow: string;
}

const VARIANT_CONFIG: Record<ShaderCardVariant, ShaderVariantConfig> = {
  graph: {
    // Electric ink-blue & cyan dendritic tendrils
    outer: [0.02, 0.32, 0.88],
    mid: [0.04, 0.56, 1.0],
    core: [0.72, 0.92, 1.0],
    scale: 3.1,
    speed: 0.95,
    mode: 0.0,
    hoverBorder: "border-[#0A84FF]/45",
    hoverGlow: "shadow-[inset_0_1px_0_rgba(255,255,255,0.14),0_20px_50px_-18px_rgba(10,132,255,0.36)]",
  },
  retrieval: {
    // Deep indigo & soft violet swirling plasma waves
    outer: [0.28, 0.16, 0.82],
    mid: [0.54, 0.38, 1.0],
    core: [0.88, 0.84, 1.0],
    scale: 2.2,
    speed: 0.82,
    mode: 1.0,
    hoverBorder: "border-[#7C6CFF]/45",
    hoverGlow: "shadow-[inset_0_1px_0_rgba(255,255,255,0.14),0_20px_50px_-18px_rgba(124,108,255,0.38)]",
  },
  guardrail: {
    // Amber-coral active defense flame with energetic tongues
    outer: [0.85, 0.22, 0.08],
    mid: [1.0, 0.56, 0.1],
    core: [1.0, 0.92, 0.62],
    scale: 4.1,
    speed: 1.24,
    mode: 2.0,
    hoverBorder: "border-[#FF9F0A]/45",
    hoverGlow: "shadow-[inset_0_1px_0_rgba(255,255,255,0.14),0_20px_50px_-18px_rgba(255,159,10,0.32)]",
  },
  evidence: {
    // Luminous emerald-mint laminar verification curtains
    outer: [0.02, 0.48, 0.28],
    mid: [0.19, 0.82, 0.35],
    core: [0.76, 0.98, 0.82],
    scale: 1.9,
    speed: 0.72,
    mode: 3.0,
    hoverBorder: "border-[#30D158]/45",
    hoverGlow: "shadow-[inset_0_1px_0_rgba(255,255,255,0.14),0_20px_50px_-18px_rgba(48,209,88,0.32)]",
  },
};

interface ShaderCardProps {
  children: ReactNode;
  variant?: ShaderCardVariant;
  className?: string;
}

const VERTEX_SHADER_SRC = `
attribute vec2 a_position;
varying vec2 v_uv;
void main() {
  v_uv = a_position * 0.5 + 0.5;
  gl_Position = vec4(a_position, 0.0, 1.0);
}
`;

const FRAGMENT_SHADER_SRC = `
precision mediump float;
varying vec2 v_uv;
uniform float u_time;
uniform float u_intensity;
uniform vec2 u_mouse;
uniform vec3 u_outer;
uniform vec3 u_mid;
uniform vec3 u_core;
uniform float u_scale;
uniform float u_speed;
uniform float u_mode;

float hash(vec2 p) {
  return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

float noise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(
    mix(hash(i + vec2(0.0, 0.0)), hash(i + vec2(1.0, 0.0)), u.x),
    mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x),
    u.y
  );
}

float fbm(vec2 p) {
  float value = 0.0;
  float amp = 0.52;
  for (int i = 0; i < 4; i++) {
    value += amp * noise(p);
    p = p * 2.04 + vec2(1.7, 9.2);
    amp *= 0.5;
  }
  return value;
}

void main() {
  if (u_intensity <= 0.002) {
    gl_FragColor = vec4(0.0);
    return;
  }

  vec2 uv = v_uv;
  float aspect = 1.6;
  vec2 p = vec2((uv.x - 0.5) * aspect, uv.y);
  float cursorPull = (u_mouse.x - 0.5) * 0.42;
  float drift = u_time * u_speed;

  float field = 0.0;
  if (u_mode < 0.5) {
    // 0: Graph — crisp vertical dendritic tendrils
    vec2 stretched = vec2(p.x * 1.45, p.y * 0.72);
    vec2 warp = vec2(
      fbm(stretched * u_scale + vec2(cursorPull, -drift * 0.7)),
      fbm(stretched * u_scale + vec2(4.1 - cursorPull, -drift * 1.05))
    );
    field = fbm(stretched * (u_scale * 1.1) + 1.2 * warp + vec2(0.0, -drift * 1.3));
  } else if (u_mode < 1.5) {
    // 1: Retrieval — smooth swirling dual-wave plasma
    float swirl = sin(p.x * 3.5 + drift * 0.9) * 0.16;
    vec2 q = vec2(
      fbm(p * u_scale + vec2(cursorPull + swirl, -drift * 0.65)),
      fbm(p * u_scale + vec2(5.2 - cursorPull, -drift * 0.95))
    );
    field = fbm(p * (u_scale * 1.15) + 1.55 * q + vec2(swirl, -drift * 1.15));
  } else if (u_mode < 2.5) {
    // 2: Guardrail — energetic turbulent ember licks
    vec2 q = vec2(
      fbm(p * u_scale + vec2(cursorPull * 1.2, -drift * 0.9)),
      fbm(p * u_scale + vec2(3.7 - cursorPull, -drift * 1.4))
    );
    float fine = fbm(p * (u_scale * 1.45) + 1.3 * q + vec2(0.0, -drift * 1.75));
    float crisp = pow(fine, 1.18);
    field = mix(fine, crisp, 0.55);
  } else {
    // 3: Evidence — calm laminar aurora curtains
    float curtain = sin(p.x * 4.8 - drift * 0.6 + uv.y * 1.8) * 0.18;
    vec2 q = vec2(
      fbm(vec2(p.x * 1.25, p.y * 0.55) * u_scale + vec2(cursorPull + curtain, -drift * 0.55)),
      fbm(vec2(p.x * 1.25, p.y * 0.55) * u_scale + vec2(6.3, -drift * 0.8))
    );
    field = fbm(vec2(p.x * 1.35, p.y * 0.65) * u_scale + 1.1 * q + vec2(curtain, -drift));
  }

  float heightProfile = smoothstep(0.96, 0.02, uv.y);
  float cursorProximity = exp(-pow((uv.x - u_mouse.x) * 2.1, 2.0)) * 0.25;
  float plume = clamp((field * 1.18 + 0.24 + cursorProximity) * heightProfile * 1.25 - 0.16, 0.0, 1.0);
  float core = smoothstep(0.45, 0.95, plume) * smoothstep(0.65, 0.0, uv.y);

  vec3 color = mix(u_outer, u_mid, smoothstep(0.12, 0.65, plume));
  color = mix(color, u_core, core * 0.82);

  float alpha = clamp(plume * 0.88 * u_intensity, 0.0, 0.92);
  gl_FragColor = vec4(color * alpha, alpha);
}
`;

export function ShaderCard({ children, variant = "graph", className }: ShaderCardProps) {
  const cardRef = useRef<HTMLDivElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const hoveredRef = useRef(false);
  const pointerRef = useRef({ x: 0.5, y: 0.7 });
  const variantRef = useRef(VARIANT_CONFIG[variant]);
  const [isHovered, setIsHovered] = useState(false);

  useEffect(() => {
    variantRef.current = VARIANT_CONFIG[variant];
  }, [variant]);

  useEffect(() => {
    if (typeof window === "undefined") {
      return undefined;
    }

    const canvas = canvasRef.current;
    const card = cardRef.current;
    if (!canvas || !card) {
      return undefined;
    }

    let gl: WebGLRenderingContext | null = null;
    try {
      gl = canvas.getContext("webgl", {
        alpha: true,
        antialias: true,
        premultipliedAlpha: true,
      });
    } catch {
      return undefined;
    }
    if (!gl) {
      return undefined;
    }

    const compileShader = (type: number, source: string): WebGLShader | null => {
      if (!gl) return null;
      const shader = gl.createShader(type);
      if (!shader) return null;
      gl.shaderSource(shader, source);
      gl.compileShader(shader);
      if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
        gl.deleteShader(shader);
        return null;
      }
      return shader;
    };

    const vs = compileShader(gl.VERTEX_SHADER, VERTEX_SHADER_SRC);
    const fs = compileShader(gl.FRAGMENT_SHADER, FRAGMENT_SHADER_SRC);
    if (!vs || !fs) {
      if (vs) gl.deleteShader(vs);
      if (fs) gl.deleteShader(fs);
      return undefined;
    }

    const program = gl.createProgram();
    if (!program) {
      gl.deleteShader(vs);
      gl.deleteShader(fs);
      return undefined;
    }
    gl.attachShader(program, vs);
    gl.attachShader(program, fs);
    gl.linkProgram(program);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
      gl.deleteProgram(program);
      gl.deleteShader(vs);
      gl.deleteShader(fs);
      return undefined;
    }

    const buffer = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(
      gl.ARRAY_BUFFER,
      new Float32Array([-1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1]),
      gl.STATIC_DRAW
    );

    const posLoc = gl.getAttribLocation(program, "a_position");
    const timeLoc = gl.getUniformLocation(program, "u_time");
    const intensityLoc = gl.getUniformLocation(program, "u_intensity");
    const mouseLoc = gl.getUniformLocation(program, "u_mouse");
    const outerLoc = gl.getUniformLocation(program, "u_outer");
    const midLoc = gl.getUniformLocation(program, "u_mid");
    const coreLoc = gl.getUniformLocation(program, "u_core");
    const scaleLoc = gl.getUniformLocation(program, "u_scale");
    const speedLoc = gl.getUniformLocation(program, "u_speed");
    const modeLoc = gl.getUniformLocation(program, "u_mode");

    const reducedMotion = Boolean(
      window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches
    );

    let rafId = 0;
    let alive = true;
    let intensity = 0;
    let smoothMouseX = 0.5;
    let smoothMouseY = 0.7;
    let lastTime = performance.now();
    const startTime = lastTime;

    const resize = () => {
      if (!gl || !canvas || !card) return;
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const w = Math.max(1, card.clientWidth);
      const h = Math.max(1, card.clientHeight);
      const pw = Math.round(w * dpr);
      const ph = Math.round(h * dpr);
      if (canvas.width !== pw || canvas.height !== ph) {
        canvas.width = pw;
        canvas.height = ph;
      }
      gl.viewport(0, 0, canvas.width, canvas.height);
    };

    const renderFrame = (now: number) => {
      rafId = 0;
      if (!alive || !gl) return;

      const dt = Math.min(0.05, Math.max(0.001, (now - lastTime) / 1000));
      lastTime = now;

      const targetIntensity = hoveredRef.current ? 1 : 0;
      const rate = hoveredRef.current ? 6.5 : 4.2;
      intensity += (targetIntensity - intensity) * (1 - Math.exp(-dt * rate));

      smoothMouseX += (pointerRef.current.x - smoothMouseX) * (1 - Math.exp(-dt * 8));
      smoothMouseY += (pointerRef.current.y - smoothMouseY) * (1 - Math.exp(-dt * 8));

      gl.clearColor(0, 0, 0, 0);
      gl.clear(gl.COLOR_BUFFER_BIT);

      if (intensity > 0.003) {
        const cfg = variantRef.current;
        gl.useProgram(program);
        gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
        gl.enableVertexAttribArray(posLoc);
        gl.vertexAttribPointer(posLoc, 2, gl.FLOAT, false, 0, 0);

        const elapsed = reducedMotion ? 1.4 : (now - startTime) / 1000;
        gl.uniform1f(timeLoc, elapsed);
        gl.uniform1f(intensityLoc, intensity);
        gl.uniform2f(mouseLoc, smoothMouseX, smoothMouseY);
        gl.uniform3fv(outerLoc, cfg.outer);
        gl.uniform3fv(midLoc, cfg.mid);
        gl.uniform3fv(coreLoc, cfg.core);
        gl.uniform1f(scaleLoc, cfg.scale);
        gl.uniform1f(speedLoc, cfg.speed);
        gl.uniform1f(modeLoc, cfg.mode);
        gl.drawArrays(gl.TRIANGLES, 0, 6);
      }

      if (hoveredRef.current || intensity > 0.005) {
        rafId = requestAnimationFrame(renderFrame);
      }
    };

    const wake = () => {
      if (!rafId && alive) {
        lastTime = performance.now();
        rafId = requestAnimationFrame(renderFrame);
      }
    };

    const onEnter = (e: PointerEvent) => {
      hoveredRef.current = true;
      const rect = card.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0) {
        pointerRef.current.x = (e.clientX - rect.left) / rect.width;
        pointerRef.current.y = 1 - (e.clientY - rect.top) / rect.height;
      }
      wake();
    };

    const onMove = (e: PointerEvent) => {
      const rect = card.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0) {
        pointerRef.current.x = Math.min(1, Math.max(0, (e.clientX - rect.left) / rect.width));
        pointerRef.current.y = Math.min(1, Math.max(0, 1 - (e.clientY - rect.top) / rect.height));
      }
      wake();
    };

    const onLeave = () => {
      hoveredRef.current = false;
      wake();
    };

    resize();
    const ro = typeof ResizeObserver !== "undefined" ? new ResizeObserver(resize) : null;
    ro?.observe(card);
    card.addEventListener("pointerenter", onEnter, { passive: true });
    card.addEventListener("pointermove", onMove, { passive: true });
    card.addEventListener("pointerleave", onLeave, { passive: true });

    return () => {
      alive = false;
      cancelAnimationFrame(rafId);
      ro?.disconnect();
      card.removeEventListener("pointerenter", onEnter);
      card.removeEventListener("pointermove", onMove);
      card.removeEventListener("pointerleave", onLeave);
      gl?.deleteBuffer(buffer);
      gl?.deleteProgram(program);
      gl?.deleteShader(vs);
      gl?.deleteShader(fs);
    };
  }, []);

  const cfg = VARIANT_CONFIG[variant];

  return (
    <div
      ref={cardRef}
      onMouseEnter={() => setIsHovered(true)}
      onMouseLeave={() => setIsHovered(false)}
      className={cn(
        "relative overflow-hidden rounded-[22px] border border-white/[0.1] bg-[#0B0B0F] p-6 transition-all duration-300",
        isHovered
          ? cn(cfg.hoverBorder, cfg.hoverGlow)
          : "shadow-[inset_0_1px_0_rgba(255,255,255,0.06)]",
        className
      )}
    >
      {/* Rising luminous flame shader (activates on cursor hover) */}
      <canvas
        ref={canvasRef}
        aria-hidden="true"
        className="pointer-events-none absolute inset-0 h-full w-full"
      />

      {/* Subtle readability mask at top of card */}
      <div
        aria-hidden="true"
        className={cn(
          "pointer-events-none absolute inset-0 transition-opacity duration-300",
          isHovered ? "opacity-100" : "opacity-0"
        )}
        style={{
          background:
            "linear-gradient(to bottom, rgba(11,11,15,0.72) 0%, rgba(11,11,15,0.28) 55%, rgba(11,11,15,0.08) 100%)",
        }}
      />

      <div className="relative z-10">{children}</div>
    </div>
  );
}
