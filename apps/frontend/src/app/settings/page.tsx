"use client";

import { useEffect, useState } from "react";
import { AppShell } from "@/components/layout/AppShell";
import { quillApi } from "@/lib/api/quillClient";
import type { FindingSeverity, GuardrailSettings } from "@/types/quill";

interface ToggleRowProps {
  id: string;
  label: string;
  description: string;
  checked: boolean;
  onChange: (next: boolean) => void;
}

function ToggleRow({ id, label, description, checked, onChange }: ToggleRowProps) {
  return (
    <div className="flex items-center justify-between gap-4 py-4">
      <div>
        <label htmlFor={id} className="text-sm font-medium text-[#F5F5F7]">
          {label}
        </label>
        <p className="mt-0.5 text-xs text-[#A1A1A6]">{description}</p>
      </div>
      <button
        id={id}
        type="button"
        role="switch"
        aria-checked={checked}
        onClick={() => onChange(!checked)}
        className={`relative inline-flex h-6 w-11 shrink-0 items-center rounded-full transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#0A84FF] ${
          checked ? "bg-[#0A84FF]" : "bg-white/[0.12]"
        }`}
      >
        <span
          className={`inline-block h-4 w-4 transform rounded-full bg-white transition-transform ${
            checked ? "translate-x-6" : "translate-x-1"
          }`}
        />
      </button>
    </div>
  );
}

export default function SettingsPage() {
  const [settings, setSettings] = useState<GuardrailSettings | null>(null);
  const [savedNotice, setSavedNotice] = useState(false);

  useEffect(() => {
    quillApi.getGuardrailSettings().then(setSettings);
  }, []);

  const update = (patch: Partial<GuardrailSettings>) => {
    if (!settings) {
      return;
    }
    const next = { ...settings, ...patch };
    setSettings(next);
    quillApi.saveGuardrailSettings(next).then(() => {
      setSavedNotice(true);
      setTimeout(() => setSavedNotice(false), 1800);
    });
  };

  return (
    <AppShell
      title="Settings & Guardrails"
      subtitle="Local mock state only. Changes are not persisted to the Spring Boot backend in Phase 1F."
    >
      <div className="mx-auto max-w-3xl">
        {!settings ? (
          <div className="quill-glass h-72 animate-pulse rounded-[22px]" />
        ) : (
          <div className="quill-glass divide-y divide-white/[0.08] rounded-[24px] px-6 py-2">
            <div className="flex items-center justify-between gap-4 py-4">
              <div>
                <label htmlFor="severity-select" className="text-sm font-medium text-[#F5F5F7]">
                  Minimum review severity threshold
                </label>
                <p className="mt-0.5 text-xs text-[#A1A1A6]">
                  Filter findings below this severity from PR summaries.
                </p>
              </div>
              <select
                id="severity-select"
                value={settings.minimumSeverity}
                onChange={(e) => update({ minimumSeverity: e.target.value as FindingSeverity })}
                className="rounded-full bg-[#0A0A0C] px-4 py-1.5 font-mono text-xs text-[#F5F5F7] ring-1 ring-white/[0.12] focus-visible:outline-2 focus-visible:outline-[#0A84FF]"
              >
                <option value="CRITICAL">CRITICAL</option>
                <option value="HIGH">HIGH</option>
                <option value="MEDIUM">MEDIUM</option>
                <option value="LOW">LOW</option>
                <option value="INFO">INFO</option>
              </select>
            </div>

            <ToggleRow
              id="toggle-tests"
              label="Require test coverage for modified public methods"
              description="Flag public API changes with zero incoming TESTS edges."
              checked={settings.requireTestCoverageForPublicMethods}
              onChange={(v) => update({ requireTestCoverageForPublicMethods: v })}
            />
            <ToggleRow
              id="toggle-deterministic"
              label="Deterministic checks enabled"
              description="Run AST/graph signature break checks before AI reasoning."
              checked={settings.deterministicChecksEnabled}
              onChange={(v) => update({ deterministicChecksEnabled: v })}
            />
            <ToggleRow
              id="toggle-ai"
              label="AI review enabled"
              description="Generate evidence-validated regression analysis via ReasoningModelClient."
              checked={settings.aiReviewEnabled}
              onChange={(v) => update({ aiReviewEnabled: v })}
            />
            <ToggleRow
              id="toggle-fixes"
              label="Include suggested fixes"
              description="Attach remediation guidance to verified findings."
              checked={settings.includeSuggestedFixes}
              onChange={(v) => update({ includeSuggestedFixes: v })}
            />
            <ToggleRow
              id="toggle-publish"
              label="Publish GitHub review comments"
              description="Post batched inline comments to GitHub PRs (disabled by default)."
              checked={settings.publishGitHubComments}
              onChange={(v) => update({ publishGitHubComments: v })}
            />
          </div>
        )}

        {savedNotice ? (
          <p role="status" className="mt-3 font-mono text-xs text-[#30D158]">
            Updated local mock preferences (not persisted to backend).
          </p>
        ) : null}
      </div>
    </AppShell>
  );
}
