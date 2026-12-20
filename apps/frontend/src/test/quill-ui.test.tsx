import { describe, expect, it, vi } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import { createQuillApiClient } from "@/lib/api/quillClient";
import { ProductDeckShowcase } from "@/components/landing/ProductDeckShowcase";
import LandingPage from "@/app/page";
import SettingsPage from "@/app/settings/page";

vi.mock("next/navigation", () => ({
  usePathname: () => "/settings",
  useRouter: () => ({ push: vi.fn() }),
}));

describe("Quill Frontend API & Components", () => {
  it("loads typed mock repositories and PR #418 detail", async () => {
    const mockApi = createQuillApiClient({ demoMode: true });
    const repos = await mockApi.listRepositories();
    expect(repos.length).toBeGreaterThanOrEqual(3);
    expect(repos[0].fullName).toBe("acme-commerce/orders-core");

    const detail = await mockApi.getPullRequestDetail("pr-418");
    expect(detail).not.toBeNull();
    expect(detail?.pullRequest.title).toContain("OrderService.checkout()");
    expect(detail?.nodes.some((n) => n.symbolName === "OrderService.checkout()")).toBe(true);
    expect(detail?.findings.length).toBeGreaterThan(0);
  });

  it("switches ProductDeckShowcase tabs and fix stages cleanly", async () => {
    render(<ProductDeckShowcase />);
    expect(screen.getByText("OrderService.java")).toBeInTheDocument();
    expect(screen.getByText("What is broken")).toBeInTheDocument();
    expect(screen.getByText("How Quill fixes it")).toBeInTheDocument();

    expect(screen.getByRole("button", { name: /Pause stage animation/i })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: /Pause stage animation/i }));
    expect(screen.getByRole("button", { name: /Play stage animation/i })).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: /Quill Fix/i }));
    expect(await screen.findByText("Contract preserved")).toBeInTheDocument();
    expect(screen.getByText("Patch ready to apply")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("tab", { name: /2\. Dependency graph/i }));
    expect(screen.getByText("2-Hop Blast Radius")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("tab", { name: /3\. Evidence-backed review/i }));
    expect(screen.getByText("Deterministic + AI Findings")).toBeInTheDocument();
  });

  it("renders LandingPage without removed mock telemetry pill or PR #418 demo CTA", () => {
    render(<LandingPage />);
    expect(screen.queryByText(/Phase 1F UI Preview/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/Now in private beta/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/Beyond the Git Diff/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/Illustrative Demo Benchmarks/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/Open PR #418 Demo/i)).not.toBeInTheDocument();
    expect(screen.getByLabelText(/Diff-only reviewers miss broken callers three modules away\./i)).toBeInTheDocument();
    expect(screen.getByText(/Verify across your whole repository\./i)).toBeInTheDocument();
    expect(screen.getByText(/The safest place to review AI-written code\./i)).toBeInTheDocument();
    expect(screen.getByText(/Verify intent, not just syntax\./i)).toBeInTheDocument();
    expect(screen.getByText(/Self-driving codebase assurance\./i)).toBeInTheDocument();
    expect(screen.getByText(/A platform you can build on/i)).toBeInTheDocument();
    expect(screen.getByText(/Built for the future\./i)).toBeInTheDocument();
    expect(screen.getByText(/Ready for your codebase\./i)).toBeInTheDocument();
    expect(screen.getAllByRole("link", { name: /Open Workspace/i }).length).toBeGreaterThanOrEqual(1);
    expect(screen.getByRole("link", { name: /Get early access/i })).toBeInTheDocument();
    expect(screen.getByRole("img", { name: "Quill" })).toBeInTheDocument();
  });

  it("renders Settings switches with accessible roles", async () => {
    render(<SettingsPage />);
    const toggle = await screen.findByRole("switch", {
      name: /Deterministic checks enabled/i,
    });
    expect(toggle).toHaveAttribute("aria-checked", "true");
    fireEvent.click(toggle);
    expect(toggle).toHaveAttribute("aria-checked", "false");
  });
});
