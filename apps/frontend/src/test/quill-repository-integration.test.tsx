import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import {
  HttpQuillApiClient,
  MockQuillApiClient,
  QuillApiError,
  createQuillApiClient,
  quillApi,
  resetHealthCheckCache,
} from "@/lib/api/quillClient";
import RepositoriesPage from "@/app/app/repositories/page";
import DashboardPage from "@/app/app/page";
import ConnectPage from "@/app/connect/page";
import PullRequestDetailPage from "@/app/app/pr/[id]/page";
import type { PagedResponse, RepositorySummary } from "@/types/quill";

vi.mock("next/navigation", () => ({
  usePathname: () => "/app/repositories",
  useRouter: () => ({ push: vi.fn() }),
  useParams: () => ({ id: "11111111-1111-1111-1111-111111111111" }),
}));

function samplePagedResponse(
  overrides?: Partial<PagedResponse<RepositorySummary>>
): PagedResponse<RepositorySummary> {
  return {
    items: [
      {
        id: "11111111-1111-1111-1111-111111111111",
        fullName: "acme/orders",
        owner: "acme",
        name: "orders",
        defaultBranch: "main",
        primaryLanguage: "JAVA",
        repositoryStatus: "ACTIVE",
        latestVersionId: "22222222-2222-2222-2222-222222222222",
        latestCommitSha: "abcdef1234567890",
        latestIndexStatus: "READY",
        lastIndexedAt: "2026-12-16T10:00:00Z",
        fileCount: 42,
        javaFileCount: 38,
        symbolCount: 210,
        referenceCount: 400,
        resolvedReferenceCount: 320,
        unresolvedReferenceCount: 40,
        ambiguousReferenceCount: 10,
        externalReferenceCount: 25,
        unsupportedReferenceCount: 5,
      },
    ],
    page: 0,
    size: 10,
    totalItems: 1,
    totalPages: 1,
    ...overrides,
  };
}

describe("HttpQuillApiClient, Health Check & Mode Selection", () => {
  beforeEach(() => {
    resetHealthCheckCache();
  });

  it("selects MockQuillApiClient in demo mode and HttpQuillApiClient in live mode", () => {
    const demo = createQuillApiClient({ demoMode: true });
    expect(demo).toBeInstanceOf(MockQuillApiClient);
    expect(demo.mode).toBe("demo");

    const live = createQuillApiClient({ demoMode: false, apiBaseUrl: "http://localhost:8081" });
    expect(live).toBeInstanceOf(HttpQuillApiClient);
    expect(live.mode).toBe("live");

    const misconfigured = createQuillApiClient({ demoMode: false, apiBaseUrl: "" });
    expect(misconfigured.mode).toBe("misconfigured");
  });

  it("verifies /actuator/health accurately for connected and unavailable states", async () => {
    const okClient = new HttpQuillApiClient(
      "http://localhost:8081",
      vi.fn().mockResolvedValue(new Response(JSON.stringify({ status: "UP" }), { status: 200 }))
    );
    expect(await okClient.checkBackendHealth()).toBe("connected");

    resetHealthCheckCache();
    const downClient = new HttpQuillApiClient(
      "http://localhost:8081",
      vi.fn().mockRejectedValue(new Error("ECONNREFUSED"))
    );
    expect(await downClient.checkBackendHealth()).toBe("unavailable");
  });

  it("throws CONFIG_ERROR when live mode has no API base URL and TIMEOUT_ERROR on abort", async () => {
    const client = new HttpQuillApiClient("");
    await expect(client.listRepositoriesPage()).rejects.toMatchObject({
      code: "CONFIG_ERROR",
    });

    const slowClient = new HttpQuillApiClient(
      "http://localhost:8081",
      (_input, init) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => {
            reject(new DOMException("Aborted", "AbortError"));
          });
        }),
      20
    );
    await expect(slowClient.listRepositoriesPage()).rejects.toMatchObject({
      code: "TIMEOUT_ERROR",
    });
  });

  it("fetches and validates paginated repository summaries and PR detail", async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify(samplePagedResponse()), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      })
    );
    const client = new HttpQuillApiClient("http://localhost:8081", fetchMock);
    const page = await client.listRepositoriesPage({ page: 0, size: 10, q: "orders" });
    expect(page.items[0].fullName).toBe("acme/orders");

    const notFoundClient = new HttpQuillApiClient(
      "http://localhost:8081",
      vi.fn().mockResolvedValue(new Response(JSON.stringify({ title: "Not Found" }), { status: 404 }))
    );
    expect(await notFoundClient.getPullRequestDetailLive("11111111-1111-1111-1111-111111111111")).toBeNull();
  });
});

describe("RepositoriesPage, DashboardPage, ConnectPage & PullRequestDetailPage", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    resetHealthCheckCache();
  });

  it("renders repository listing, search, and pagination", async () => {
    const spy = vi
      .spyOn(quillApi, "listRepositoriesPage")
      .mockResolvedValueOnce(samplePagedResponse({ totalItems: 15, totalPages: 2 }))
      .mockResolvedValueOnce(
        samplePagedResponse({
          page: 1,
          totalItems: 15,
          totalPages: 2,
          items: [
            {
              ...samplePagedResponse().items[0],
              id: "33333333-3333-3333-3333-333333333333",
              fullName: "acme/billing",
              name: "billing",
            },
          ],
        })
      )
      .mockResolvedValueOnce(
        samplePagedResponse({
          items: [{ ...samplePagedResponse().items[0], fullName: "acme/search-hit" }],
        })
      );

    render(<RepositoriesPage />);

    expect(await screen.findByText("acme/orders")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: /Next/i }));
    expect(await screen.findByText("acme/billing")).toBeInTheDocument();

    const searchInput = screen.getByRole("searchbox", { name: /Search repositories/i });
    fireEvent.change(searchInput, { target: { value: "search-hit" } });
    fireEvent.submit(searchInput.closest("form")!);

    expect(await screen.findByText("acme/search-hit")).toBeInTheDocument();
    expect(spy).toHaveBeenCalledTimes(3);
  });

  it("renders empty state and error state with retry action", async () => {
    vi.spyOn(quillApi, "listRepositoriesPage")
      .mockRejectedValueOnce(new QuillApiError("NETWORK_ERROR", "Backend offline"))
      .mockResolvedValueOnce({ items: [], page: 0, size: 10, totalItems: 0, totalPages: 0 });

    render(<RepositoriesPage />);
    expect(await screen.findByRole("alert")).toHaveTextContent("Backend offline");
    fireEvent.click(screen.getByRole("button", { name: /Retry/i }));

    await waitFor(() => {
      expect(screen.getByText("No repositories connected yet")).toBeInTheDocument();
    });
  });

  it("renders DashboardPage overview with repositories and pull requests", async () => {
    vi.spyOn(quillApi, "listRepositoriesPage").mockResolvedValueOnce(samplePagedResponse());
    vi.spyOn(quillApi, "listPullRequestsPage").mockResolvedValueOnce({
      items: [],
      page: 0,
      size: 6,
      totalItems: 0,
      totalPages: 0,
    });
    render(<DashboardPage />);
    expect(await screen.findByText("acme/orders")).toBeInTheDocument();
  });

  it("shows honest GitHub App configuration required state on /connect", async () => {
    vi.spyOn(quillApi, "getGitHubStatus").mockResolvedValueOnce({
      configured: false,
      appSlug: null,
      missingConfiguration: ["GITHUB_APP_ID", "GITHUB_APP_SLUG"],
      installations: [],
    });

    render(<ConnectPage />);
    expect(await screen.findByText("GitHub App configuration required")).toBeInTheDocument();
    expect(screen.getByText(/GITHUB_APP_ID/)).toBeInTheDocument();
  });

  it("handles PullRequestDetailPage not-found and error states without hanging", async () => {
    vi.spyOn(quillApi, "getPullRequestDetailLive")
      .mockResolvedValueOnce(null)
      .mockRejectedValueOnce(new QuillApiError("HTTP_ERROR", "Invalid ID", 400, "Bad UUID"));

    const { rerender } = render(<PullRequestDetailPage />);
    expect(await screen.findByText("Pull request not found")).toBeInTheDocument();

    rerender(<PullRequestDetailPage />);
    await waitFor(() => {
      expect(screen.getByText("Pull request not found")).toBeInTheDocument();
    });
  });
});
