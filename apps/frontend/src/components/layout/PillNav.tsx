"use client";

import Link from "next/link";
import { Feather } from "lucide-react";
import { QuillWordmark } from "@/components/layout/QuillWordmark";

export function PillNav() {
  return (
    <header className="fixed inset-x-0 top-5 z-50 flex justify-center px-4">
      <nav
        aria-label="Primary navigation"
        className="quill-glass flex w-full max-w-3xl items-center justify-between rounded-full px-4 py-2"
      >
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

        <div className="hidden items-center gap-6 text-xs font-medium text-[#A1A1A6] sm:flex">
          <a
            href="#architecture"
            className="transition-colors duration-150 hover:text-[#F5F5F7] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
          >
            How it works
          </a>
          <Link
            href="/app"
            className="transition-colors duration-150 hover:text-[#F5F5F7] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
          >
            Dashboard
          </Link>
          <Link
            href="/connect"
            className="transition-colors duration-150 hover:text-[#F5F5F7] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
          >
            Connect
          </Link>
        </div>

        <div className="flex items-center gap-3">
          <Link
            href="/app"
            className="text-xs font-medium text-[#A1A1A6] transition-colors duration-150 hover:text-[#F5F5F7] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
          >
            Sign in
          </Link>
          <Link
            href="/connect"
            className="rounded-full border border-white/[0.16] bg-white/[0.04] px-3.5 py-1.5 text-xs font-medium text-[#F5F5F7] transition-colors duration-150 hover:border-white/[0.28] hover:bg-white/[0.09] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF]"
          >
            Get early access
          </Link>
        </div>
      </nav>
    </header>
  );
}
