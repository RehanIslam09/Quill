"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { Feather, FolderGit2, GitPullRequest, LayoutDashboard, Link2, Settings } from "lucide-react";
import Dock from "@/components/Dock";
import { QuillWordmark } from "@/components/layout/QuillWordmark";
import { quillApi } from "@/lib/api/quillClient";
import { cn } from "@/lib/utils/cn";
import type { BackendConnectionState } from "@/types/quill";

const NAV_LINKS = [
  { href: "/app", label: "Dashboard", icon: LayoutDashboard },
  { href: "/app/repositories", label: "Repositories", icon: FolderGit2 },
  { href: "/app/pr", label: "Pull Requests", icon: GitPullRequest },
  { href: "/connect", label: "Connect", icon: Link2 },
  { href: "/settings", label: "Settings", icon: Settings },
];

const CONNECTION_BADGE: Record<
  BackendConnectionState,
  { label: string; dotClass: string; badgeClass: string }
> = {
  demo: {
    label: "Demo Preview",
    dotClass: "bg-[#6E6E73]",
    badgeClass: "bg-white/[0.04] text-[#A1A1A6] border-white/[0.08]",
  },
  checking: {
    label: "Checking Backend…",
    dotClass: "bg-[#6E6E73] animate-pulse",
    badgeClass: "bg-white/[0.04] text-[#A1A1A6] border-white/[0.08]",
  },
  connected: {
    label: "Live Backend",
    dotClass: "bg-[#30D158]",
    badgeClass: "bg-[#30D158]/10 text-[#30D158] border-[#30D158]/25",
  },
  unavailable: {
    label: "Backend Unavailable",
    dotClass: "bg-[#FF453A]",
    badgeClass: "bg-[#FF453A]/10 text-[#FF453A] border-[#FF453A]/25",
  },
  misconfigured: {
    label: "API URL Missing",
    dotClass: "bg-[#FF453A]",
    badgeClass: "bg-[#FF453A]/10 text-[#FF453A] border-[#FF453A]/25",
  },
};

export function AppShell({
  title,
  subtitle,
  children,
}: {
  title: string;
  subtitle?: string;
  children: React.ReactNode;
}) {
  const pathname = usePathname();
  const router = useRouter();
  const [connectionState, setConnectionState] = useState<BackendConnectionState>(() => {
    if (quillApi.mode === "demo") {
      return "demo";
    }
    if (quillApi.mode === "misconfigured") {
      return "misconfigured";
    }
    return "checking";
  });

  useEffect(() => {
    if (quillApi.mode !== "live") {
      return;
    }
    let active = true;
    quillApi.checkBackendHealth().then((state) => {
      if (active) {
        setConnectionState(state);
      }
    });
    return () => {
      active = false;
    };
  }, []);

  const badge = CONNECTION_BADGE[connectionState];

  const dockItems = NAV_LINKS.map((item) => {
    const Icon = item.icon;
    return {
      icon: <Icon className="h-4 w-4 text-[#F5F5F7]" aria-hidden="true" />,
      label: item.label,
      onClick: () => router.push(item.href),
    };
  });

  return (
    <div className="min-h-screen bg-black pb-28 text-[#F5F5F7]">
      {/* Top Bar */}
      <header className="sticky top-0 z-30 border-b border-white/[0.08] bg-black/80 backdrop-blur-xl">
        <div className="mx-auto flex max-w-7xl items-center justify-between px-4 py-3.5 sm:px-6">
          <div className="flex items-center gap-3">
            <Link
              href="/"
              aria-label="Quill home"
              className="flex items-center gap-2 text-[#F5F5F7] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
            >
              <span className="flex h-7 w-7 items-center justify-center rounded-full bg-[#0A84FF]/15 text-[#0A84FF]">
                <Feather className="h-3.5 w-3.5" aria-hidden="true" />
              </span>
              <QuillWordmark />
            </Link>
            <span className="hidden text-[#6E6E73] sm:inline">/</span>
            <span className="hidden text-xs font-medium text-[#A1A1A6] sm:inline">{title}</span>
          </div>

          <nav aria-label="Workspace navigation" className="flex items-center gap-1 md:hidden">
            {NAV_LINKS.map((item) => {
              const isActive = pathname === item.href;
              return (
                <Link
                  key={item.href}
                  href={item.href}
                  className={cn(
                    "rounded-full px-3 py-1.5 text-xs font-medium transition-colors",
                    isActive
                      ? "bg-[#0A84FF]/15 text-[#0A84FF]"
                      : "text-[#A1A1A6] hover:text-[#F5F5F7]"
                  )}
                >
                  {item.label}
                </Link>
              );
            })}
          </nav>

          <span
            data-testid="api-mode-indicator"
            className={cn(
              "inline-flex items-center gap-1.5 rounded-full border px-3 py-1 font-mono text-[11px]",
              badge.badgeClass
            )}
          >
            <span className={cn("h-1.5 w-1.5 rounded-full", badge.dotClass)} aria-hidden="true" />
            {badge.label}
          </span>
        </div>
      </header>

      <main className="mx-auto max-w-7xl px-4 pt-8 sm:px-6">
        <div className="mb-8">
          <h1 className="quill-display text-2xl text-[#F5F5F7] sm:text-3xl">{title}</h1>
          {subtitle ? <p className="mt-1.5 text-sm text-[#A1A1A6]">{subtitle}</p> : null}
        </div>
        {children}
      </main>

      {/* Floating Dock on desktop */}
      <div className="fixed inset-x-0 bottom-4 z-40 hidden justify-center md:flex">
        <Dock items={dockItems} theme="dark" panelHeight={56} baseItemSize={40} magnification={52} />
      </div>
    </div>
  );
}
