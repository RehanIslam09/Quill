import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import RepositoryExplorerPage from "@/app/app/repositories/[id]/page";
import {
  HttpQuillApiClient,
  MockQuillApiClient,
  QuillApiError,
  quillApi,
  resetHealthCheckCache,
} from "@/lib/api/quillClient";
import type {
  PagedResponse,
  RepositoryDetail,
  RepositoryFile,
  RepositoryFileDetail,
  RepositoryVersionSummary,
  SymbolDependencies,
  SymbolDetail,
  SymbolReference,
  SymbolReferenceSummary,
  SymbolSummary,
} from "@/types/quill";

const REPO_ID = "405f3790-af8f-493c-864d-56b6de83d734";
const VER_1_ID = "11111111-1111-1111-1111-111111111111";
const VER_2_ID = "7fe5d859-7d35-4b02-ac1a-4850f2e981bd";
const FILE_MAIN_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
const FILE_TEST_ID = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
const SYM_CLASS_ID = "cccccccc-cccc-cccc-cccc-cccccccccccc";
const SYM_SOLVE_STR_ID = "dddddddd-dddd-dddd-dddd-dddddddddddd";
const SYM_SOLVE_ARR_ID = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee";
const SYM_HELPER_ID = "ffffffff-ffff-ffff-ffff-ffffffffffff";

let mockRouteId = REPO_ID;

vi.mock("next/navigation", () => ({
  usePathname: () => `/app/repositories/${mockRouteId}`,
  useRouter: () => ({ push: vi.fn() }),
  useParams: () => ({ id: mockRouteId }),
}));

function sampleRepoDetail(overrides?: Partial<RepositoryDetail>): RepositoryDetail {
  return {
    id: REPO_ID,
    owner: "RehanIslam09",
    name: "SST-Java---Assignment",
    fullName: "RehanIslam09/SST-Java---Assignment",
    isPrivate: true,
    defaultBranch: "main",
    primaryLanguage: "JAVA",
    repositoryStatus: "ACTIVE",
    latestIndexStatus: "READY",
    latestVersionId: VER_2_ID,
    latestCommitSha: "53d8293d2b0beba48cae6df252619ed3dae685c4",
    lastIndexedAt: "2026-12-21T10:00:00Z",
    fileCount: 4,
    javaFileCount: 4,
    symbolCount: 13,
    referenceCount: 212,
    resolvedReferenceCount: 4,
    unresolvedReferenceCount: 133,
    ambiguousReferenceCount: 0,
    externalReferenceCount: 75,
    unsupportedReferenceCount: 0,
    edgeCount: 4,
    ...overrides,
  };
}

function sampleVersions(): RepositoryVersionSummary[] {
  return [
    {
      id: VER_2_ID,
      repositoryId: REPO_ID,
      commitSha: "53d8293d2b0beba48cae6df252619ed3dae685c4",
      indexStatus: "READY",
      createdAt: "2026-12-21T09:58:00Z",
      indexedAt: "2026-12-21T10:00:00Z",
      fileCount: 4,
      javaFileCount: 4,
      symbolCount: 13,
      referenceCount: 212,
      edgeCount: 4,
      latestJob: {
        id: "99999999-9999-9999-9999-999999999999",
        jobType: "INDEX_REPOSITORY",
        status: "COMPLETED",
        attemptCount: 1,
        maxAttempts: 3,
        errorMessage: null,
        startedAt: "2026-12-21T09:58:02Z",
        completedAt: "2026-12-21T10:00:00Z",
        createdAt: "2026-12-21T09:58:00Z",
      },
    },
    {
      id: VER_1_ID,
      repositoryId: REPO_ID,
      commitSha: "1111111111111111111111111111111111111111",
      indexStatus: "READY",
      createdAt: "2026-12-20T09:00:00Z",
      indexedAt: "2026-12-20T09:01:00Z",
      fileCount: 2,
      javaFileCount: 2,
      symbolCount: 5,
      referenceCount: 18,
      edgeCount: 1,
      latestJob: null,
    },
  ];
}

function sampleFiles(versionId: string = VER_2_ID): PagedResponse<RepositoryFile> {
  return {
    items: [
      {
        id: FILE_MAIN_ID,
        repositoryVersionId: versionId,
        filePath: "src/Main.java",
        previousPath: null,
        language: "JAVA",
        contentHash: "hash-main",
        lineCount: 383,
        isTest: false,
        createdAt: "2026-12-21T10:00:00Z",
        symbolCount: 7,
        referenceCount: 120,
      },
      {
        id: FILE_TEST_ID,
        repositoryVersionId: versionId,
        filePath: "src/MainTest.java",
        previousPath: null,
        language: "JAVA",
        contentHash: "hash-test",
        lineCount: 40,
        isTest: true,
        createdAt: "2026-12-21T10:00:00Z",
        symbolCount: 1,
        referenceCount: 5,
      },
    ],
    page: 0,
    size: 25,
    totalItems: 2,
    totalPages: 1,
  };
}

function sampleFileDetail(): RepositoryFileDetail {
  return {
    file: sampleFiles().items[0],
    referenceStatusCounts: { RESOLVED: 4, EXTERNAL: 30, UNRESOLVED: 86 },
    symbols: sampleSymbols().items,
  };
}

function sampleSymbols(versionId: string = VER_2_ID): PagedResponse<SymbolSummary> {
  return {
    items: [
      {
        id: SYM_SOLVE_STR_ID,
        repositoryVersionId: versionId,
        fileId: FILE_MAIN_ID,
        filePath: "src/Main.java",
        parentSymbolId: SYM_CLASS_ID,
        parentQualifiedName: "Main",
        symbolKey: "quill-java-sym-v1:METHOD:Main#solve(String)",
        qualifiedName: "Main.solve",
        simpleName: "solve",
        canonicalSignature: "solve(java.lang.String)",
        kind: "METHOD",
        visibility: "PUBLIC",
        modifiers: ["public", "static"],
        span: { startLine: 196, endLine: 222, startByte: 100, endByte: 420, startColumn: null, endColumn: null },
        isTest: false,
        extractionStatus: "PARSED",
      },
      {
        id: SYM_SOLVE_ARR_ID,
        repositoryVersionId: versionId,
        fileId: FILE_MAIN_ID,
        filePath: "src/Main.java",
        parentSymbolId: SYM_CLASS_ID,
        parentQualifiedName: "Main",
        symbolKey: "quill-java-sym-v1:METHOD:Main#solve(int[],int,int)",
        qualifiedName: "Main.solve",
        simpleName: "solve",
        canonicalSignature: "solve(int[],int,int)",
        kind: "METHOD",
        visibility: "PUBLIC",
        modifiers: ["public", "static"],
        span: { startLine: 236, endLine: 288, startByte: 500, endByte: 1200, startColumn: null, endColumn: null },
        isTest: false,
        extractionStatus: "PARSED",
      },
      {
        id: SYM_HELPER_ID,
        repositoryVersionId: versionId,
        fileId: FILE_MAIN_ID,
        filePath: "src/Main.java",
        parentSymbolId: SYM_CLASS_ID,
        parentQualifiedName: "Main",
        symbolKey: "quill-java-sym-v1:METHOD:Main#incrementArray(int)",
        qualifiedName: "Main.incrementArray",
        simpleName: "incrementArray",
        canonicalSignature: "incrementArray(int)",
        kind: "METHOD",
        visibility: "PUBLIC",
        modifiers: ["public", "static"],
        span: { startLine: 294, endLine: 328, startByte: 1300, endByte: 1800, startColumn: null, endColumn: null },
        isTest: false,
        extractionStatus: "PARSED",
      },
    ],
    page: 0,
    size: 25,
    totalItems: 3,
    totalPages: 1,
  };
}

function sampleSymbolDetail(id: string = SYM_SOLVE_STR_ID): SymbolDetail {
  return {
    id,
    repositoryVersionId: VER_2_ID,
    fileId: FILE_MAIN_ID,
    filePath: "src/Main.java",
    parentSymbolId: SYM_CLASS_ID,
    parentSymbolKey: "quill-java-sym-v1:CLASS:Main",
    parentQualifiedName: "Main",
    symbolKey:
      id === SYM_HELPER_ID
        ? "quill-java-sym-v1:METHOD:Main#incrementArray(int)"
        : "quill-java-sym-v1:METHOD:Main#solve(String)",
    identityVersion: "quill-java-sym-v1",
    scipSymbol: null,
    qualifiedName: id === SYM_HELPER_ID ? "Main.incrementArray" : "Main.solve",
    simpleName: id === SYM_HELPER_ID ? "incrementArray" : "solve",
    canonicalSignature: id === SYM_HELPER_ID ? "incrementArray(int)" : "solve(java.lang.String)",
    signature:
      id === SYM_HELPER_ID
        ? "public static void incrementArray(int scale)"
        : "public static String solve(String input)",
    kind: "METHOD",
    visibility: "PUBLIC",
    resolutionSource: "TREE_SITTER",
    returnType: id === SYM_HELPER_ID ? "void" : "String",
    modifiers: ["public", "static"],
    annotations: ["@Override"],
    typeParameters: ["T"],
    extendsTypes: [],
    implementsTypes: [],
    throwsTypes: ["IllegalArgumentException"],
    span: { startLine: 196, endLine: 222, startByte: 100, endByte: 420, startColumn: null, endColumn: null },
    isTest: false,
    extractionStatus: "PARSED",
    createdAt: "2026-12-21T10:00:00Z",
  };
}

function sampleRefSummary(symbolId: string = SYM_SOLVE_STR_ID): SymbolReferenceSummary {
  return {
    repositoryVersionId: VER_2_ID,
    symbolId,
    outgoing: {
      total: 5,
      byResolutionStatus: {
        RESOLVED: 1,
        UNRESOLVED: 1,
        AMBIGUOUS: 1,
        EXTERNAL: 1,
        UNSUPPORTED: 1,
      },
      byReferenceKind: { CALL: 4, TYPE_REF: 1 },
      byResolutionMethod: { MEMBER_LOOKUP: 2, JAVA_LANG: 1, NONE: 2 },
    },
    incoming: {
      total: 1,
      byResolutionStatus: { RESOLVED: 1 },
      byReferenceKind: { CALL: 1 },
      byResolutionMethod: { MEMBER_LOOKUP: 1 },
    },
  };
}

function sampleReferences(): PagedResponse<SymbolReference> {
  const baseEndpoint = {
    id: SYM_SOLVE_STR_ID,
    symbolKey: "quill-java-sym-v1:METHOD:Main#solve(String)",
    qualifiedName: "Main.solve",
    simpleName: "solve",
    canonicalSignature: "solve(java.lang.String)",
    kind: "METHOD",
    fileId: FILE_MAIN_ID,
    filePath: "src/Main.java",
    startLine: 196,
    endLine: 222,
  };
  const helperEndpoint = {
    id: SYM_HELPER_ID,
    symbolKey: "quill-java-sym-v1:METHOD:Main#incrementArray(int)",
    qualifiedName: "Main.incrementArray",
    simpleName: "incrementArray",
    canonicalSignature: "incrementArray(int)",
    kind: "METHOD",
    fileId: FILE_MAIN_ID,
    filePath: "src/Main.java",
    startLine: 294,
    endLine: 328,
  };
  return {
    items: [
      {
        id: "r1",
        repositoryVersionId: VER_2_ID,
        direction: "OUTGOING",
        referenceKey: "rk-1",
        referenceKind: "CALL",
        resolutionStatus: "RESOLVED",
        resolutionMethod: "MEMBER_LOOKUP",
        attributionStatus: "ATTRIBUTED",
        provenance: "TREE_SITTER",
        sourceFileId: FILE_MAIN_ID,
        sourceFilePath: "src/Main.java",
        sourceSymbol: baseEndpoint,
        targetSymbol: helperEndpoint,
        qualifier: null,
        candidateTargetName: "incrementArray",
        arity: 1,
        candidateTargetSymbolKeys: [],
        externalFqn: null,
        diagnosticCode: null,
        span: { startLine: 205, endLine: 205, startByte: 150, endByte: 170, startColumn: 8, endColumn: 28 },
        createdAt: "2026-12-21T10:00:00Z",
      },
      {
        id: "r2",
        repositoryVersionId: VER_2_ID,
        direction: "OUTGOING",
        referenceKey: "rk-2",
        referenceKind: "CALL",
        resolutionStatus: "UNRESOLVED",
        resolutionMethod: "NONE",
        attributionStatus: "ATTRIBUTED",
        provenance: "TREE_SITTER",
        sourceFileId: FILE_MAIN_ID,
        sourceFilePath: "src/Main.java",
        sourceSymbol: baseEndpoint,
        targetSymbol: null,
        qualifier: "out",
        candidateTargetName: "println",
        arity: 1,
        candidateTargetSymbolKeys: [],
        externalFqn: null,
        diagnosticCode: "UNKNOWN_RECEIVER_TYPE",
        span: { startLine: 210, endLine: 210, startByte: 190, endByte: 212, startColumn: 19, endColumn: 41 },
        createdAt: "2026-12-21T10:00:00Z",
      },
      {
        id: "r3",
        repositoryVersionId: VER_2_ID,
        direction: "OUTGOING",
        referenceKey: "rk-3",
        referenceKind: "CALL",
        resolutionStatus: "AMBIGUOUS",
        resolutionMethod: "MEMBER_LOOKUP",
        attributionStatus: "ATTRIBUTED",
        provenance: "TREE_SITTER",
        sourceFileId: FILE_MAIN_ID,
        sourceFilePath: "src/Main.java",
        sourceSymbol: baseEndpoint,
        targetSymbol: null,
        qualifier: null,
        candidateTargetName: "helper",
        arity: 1,
        candidateTargetSymbolKeys: ["k-amb-1", "k-amb-2"],
        externalFqn: null,
        diagnosticCode: "MULTIPLE_OVERLOADS",
        span: { startLine: 212, endLine: 212, startByte: 220, endByte: 235, startColumn: 8, endColumn: 23 },
        createdAt: "2026-12-21T10:00:00Z",
      },
      {
        id: "r4",
        repositoryVersionId: VER_2_ID,
        direction: "OUTGOING",
        referenceKey: "rk-4",
        referenceKind: "TYPE_REF",
        resolutionStatus: "EXTERNAL",
        resolutionMethod: "JAVA_LANG",
        attributionStatus: "ATTRIBUTED",
        provenance: "TREE_SITTER",
        sourceFileId: FILE_MAIN_ID,
        sourceFilePath: "src/Main.java",
        sourceSymbol: baseEndpoint,
        targetSymbol: null,
        qualifier: null,
        candidateTargetName: "String",
        arity: null,
        candidateTargetSymbolKeys: [],
        externalFqn: "java.lang.String",
        diagnosticCode: null,
        span: { startLine: 196, endLine: 196, startByte: 114, endByte: 120, startColumn: 18, endColumn: 24 },
        createdAt: "2026-12-21T10:00:00Z",
      },
      {
        id: "r5",
        repositoryVersionId: VER_2_ID,
        direction: "OUTGOING",
        referenceKey: "rk-5",
        referenceKind: "METHOD_REF",
        resolutionStatus: "UNSUPPORTED",
        resolutionMethod: "NONE",
        attributionStatus: "ATTRIBUTED",
        provenance: "TREE_SITTER",
        sourceFileId: FILE_MAIN_ID,
        sourceFilePath: "src/Main.java",
        sourceSymbol: baseEndpoint,
        targetSymbol: null,
        qualifier: "Main",
        candidateTargetName: "solve",
        arity: null,
        candidateTargetSymbolKeys: [],
        externalFqn: null,
        diagnosticCode: "METHOD_REF_UNSUPPORTED",
        span: { startLine: 215, endLine: 215, startByte: 240, endByte: 251, startColumn: 8, endColumn: 19 },
        createdAt: "2026-12-21T10:00:00Z",
      },
    ],
    page: 0,
    size: 20,
    totalItems: 5,
    totalPages: 1,
  };
}

function sampleDependencies(withEdges: boolean): SymbolDependencies {
  const focus = {
    id: SYM_SOLVE_STR_ID,
    symbolKey: "quill-java-sym-v1:METHOD:Main#solve(String)",
    qualifiedName: "Main.solve",
    simpleName: "solve",
    canonicalSignature: "solve(java.lang.String)",
    kind: "METHOD",
    fileId: FILE_MAIN_ID,
    filePath: "src/Main.java",
    startLine: 196,
    endLine: 222,
  };
  const target = {
    id: SYM_HELPER_ID,
    symbolKey: "quill-java-sym-v1:METHOD:Main#incrementArray(int)",
    qualifiedName: "Main.incrementArray",
    simpleName: "incrementArray",
    canonicalSignature: "incrementArray(int)",
    kind: "METHOD",
    fileId: FILE_MAIN_ID,
    filePath: "src/Main.java",
    startLine: 294,
    endLine: 328,
  };
  return {
    repositoryVersionId: VER_2_ID,
    symbolId: SYM_SOLVE_STR_ID,
    focusSymbol: focus,
    limitPerDirection: 100,
    outgoingTruncated: false,
    incomingTruncated: false,
    outgoing: withEdges
      ? [
          {
            id: "edge-1",
            edgeType: "CALLS",
            provenance: "TREE_SITTER",
            confidence: 0.85,
            weight: 1.0,
            sourceSymbol: focus,
            targetSymbol: target,
            evidenceSpans: [
              {
                referenceId: "r1",
                referenceKind: "CALL",
                resolutionMethod: "MEMBER_LOOKUP",
                sourceFilePath: "src/Main.java",
                startLine: 205,
                endLine: 205,
                startColumn: 8,
                endColumn: 28,
                candidateTargetName: "incrementArray",
              },
            ],
          },
        ]
      : [],
    incoming: [],
  };
}

describe("Phase 3A.2 Explorer API Client & Schemas", () => {
  beforeEach(() => {
    resetHealthCheckCache();
  });

  it("parses all 9 explorer endpoints, serializes filters, handles 404 null and schema errors", async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.endsWith(`/api/v1/repositories/${REPO_ID}`)) {
        return new Response(JSON.stringify(sampleRepoDetail()), { status: 200 });
      }
      if (url.includes("/versions?")) {
        return new Response(
          JSON.stringify({
            items: sampleVersions(),
            page: 0,
            size: 20,
            totalItems: 2,
            totalPages: 1,
          }),
          { status: 200 }
        );
      }
      if (url.includes("/files?")) {
        return new Response(JSON.stringify(sampleFiles()), { status: 200 });
      }
      if (url.includes(`/files/${FILE_MAIN_ID}`)) {
        return new Response(JSON.stringify(sampleFileDetail()), { status: 200 });
      }
      if (url.includes("/symbols?")) {
        return new Response(JSON.stringify(sampleSymbols()), { status: 200 });
      }
      if (url.endsWith(`/symbols/${SYM_SOLVE_STR_ID}`)) {
        return new Response(JSON.stringify(sampleSymbolDetail()), { status: 200 });
      }
      if (url.includes("/references/summary")) {
        return new Response(JSON.stringify(sampleRefSummary()), { status: 200 });
      }
      if (url.includes("/references?")) {
        return new Response(JSON.stringify(sampleReferences()), { status: 200 });
      }
      if (url.includes("/dependencies")) {
        return new Response(JSON.stringify(sampleDependencies(true)), { status: 200 });
      }
      return new Response(JSON.stringify({ title: "Not Found" }), { status: 404 });
    });

    const client = new HttpQuillApiClient("http://localhost:8081", fetchMock);

    const detail = await client.getRepositoryDetail(REPO_ID);
    expect(detail?.fullName).toBe("RehanIslam09/SST-Java---Assignment");
    expect(detail?.isPrivate).toBe(true);

    const versions = await client.listRepositoryVersions(REPO_ID, { page: 0, size: 20 });
    expect(versions.items).toHaveLength(2);

    const files = await client.listRepositoryFiles(REPO_ID, VER_2_ID, {
      page: 0,
      size: 25,
      language: "JAVA",
      category: "SOURCE",
      pathPrefix: "src/",
    });
    expect(files.items[0].filePath).toBe("src/Main.java");
    expect(fetchMock).toHaveBeenCalledWith(
      expect.stringContaining("language=JAVA&category=SOURCE&pathPrefix=src%2F"),
      expect.any(Object)
    );

    const fileDetail = await client.getRepositoryFileDetail(REPO_ID, VER_2_ID, FILE_MAIN_ID);
    expect(fileDetail?.symbols).toHaveLength(3);

    const symbols = await client.listVersionSymbols(REPO_ID, VER_2_ID, {
      fileId: FILE_MAIN_ID,
      kind: "METHOD",
      q: "solve",
    });
    expect(symbols.items[0].canonicalSignature).toBe("solve(java.lang.String)");
    expect(symbols.items[1].canonicalSignature).toBe("solve(int[],int,int)");

    const symDetail = await client.getSymbolDetail(REPO_ID, VER_2_ID, SYM_SOLVE_STR_ID);
    expect(symDetail?.throwsTypes).toEqual(["IllegalArgumentException"]);

    const summary = await client.getSymbolReferenceSummary(REPO_ID, VER_2_ID, SYM_SOLVE_STR_ID);
    expect(summary.outgoing.byResolutionStatus.UNRESOLVED).toBe(1);

    const refs = await client.listSymbolReferences(REPO_ID, VER_2_ID, SYM_SOLVE_STR_ID, {
      direction: "OUTGOING",
      status: "UNRESOLVED",
    });
    expect(refs.items[1].diagnosticCode).toBe("UNKNOWN_RECEIVER_TYPE");

    const deps = await client.getSymbolDependencies(REPO_ID, VER_2_ID, SYM_SOLVE_STR_ID, {
      direction: "OUTGOING",
      edgeType: "CALLS",
      limit: 50,
    });
    expect(deps.outgoing[0].provenance).toBe("TREE_SITTER");

    // 404 returns null cleanly on detail endpoints
    expect(await client.getRepositoryDetail("99999999-1111-1111-1111-111111111111")).toBeNull();

    // Schema mismatch raises VALIDATION_ERROR cleanly
    const badClient = new HttpQuillApiClient(
      "http://localhost:8081",
      vi.fn().mockResolvedValue(new Response(JSON.stringify({ id: "x", fileCount: -5 }), { status: 200 }))
    );
    await expect(badClient.getRepositoryDetail(REPO_ID)).rejects.toMatchObject({
      code: "VALIDATION_ERROR",
    });
  });

  it("maintains MockQuillApiClient / live schema parity including empty repos", async () => {
    const mockClient = new MockQuillApiClient();
    const repo = await mockClient.getRepositoryDetail("repo-orders");
    expect(repo?.latestVersionId).toBe("repo-orders-v2");

    const versions = await mockClient.listRepositoryVersions("repo-orders");
    expect(versions.items).toHaveLength(2);

    const files = await mockClient.listRepositoryFiles("repo-orders", "repo-orders-v2", {
      category: "TEST",
    });
    expect(files.items.every((f) => f.isTest)).toBe(true);

    const deps = await mockClient.getSymbolDependencies(
      "repo-orders",
      "repo-orders-v2",
      "sym-checkout-req",
      { direction: "OUTGOING", edgeType: "CALLS", limit: 1 }
    );
    expect(deps.outgoing).toHaveLength(1);

    const emptyRepo = await mockClient.getRepositoryDetail("repo-inventory");
    expect(emptyRepo?.latestVersionId).toBeNull();
  });
});

describe("Phase 3A.2 Repository Explorer Route & Components", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    mockRouteId = REPO_ID;
  });

  it("renders missing repository, error with retry, and no-indexed-version states", async () => {
    const detailSpy = vi
      .spyOn(quillApi, "getRepositoryDetail")
      .mockResolvedValueOnce(null)
      .mockRejectedValueOnce(new QuillApiError("NETWORK_ERROR", "Backend offline"))
      .mockResolvedValueOnce(
        sampleRepoDetail({
          latestVersionId: null,
          latestCommitSha: null,
          latestIndexStatus: "PENDING",
          fileCount: 0,
          symbolCount: 0,
          referenceCount: 0,
          edgeCount: 0,
        })
      );
    vi.spyOn(quillApi, "listRepositoryVersions").mockResolvedValue({
      items: [],
      page: 0,
      size: 50,
      totalItems: 0,
      totalPages: 0,
    });

    const { unmount } = render(<RepositoryExplorerPage />);
    expect(await screen.findByText("Repository not found")).toBeInTheDocument();
    unmount();

    mockRouteId = REPO_ID;
    render(<RepositoryExplorerPage />);
    expect(await screen.findByRole("alert")).toHaveTextContent("Backend offline");

    fireEvent.click(screen.getByRole("button", { name: /Retry/i }));
    expect(await screen.findByText("No indexed versions yet")).toBeInTheDocument();
    expect(detailSpy).toHaveBeenCalledTimes(3);
  });

  it("explores files, overloaded symbols, detail, all reference statuses, and dependency edges", async () => {
    vi.spyOn(quillApi, "getRepositoryDetail").mockResolvedValue(sampleRepoDetail());
    vi.spyOn(quillApi, "listRepositoryVersions").mockResolvedValue({
      items: sampleVersions(),
      page: 0,
      size: 50,
      totalItems: 2,
      totalPages: 1,
    });
    vi.spyOn(quillApi, "listRepositoryFiles").mockResolvedValue(sampleFiles());
    vi.spyOn(quillApi, "getRepositoryFileDetail").mockResolvedValue(sampleFileDetail());
    vi.spyOn(quillApi, "listVersionSymbols").mockResolvedValue(sampleSymbols());
    vi.spyOn(quillApi, "getSymbolDetail").mockImplementation(async (_r, _v, symId) =>
      sampleSymbolDetail(symId)
    );
    vi.spyOn(quillApi, "getSymbolReferenceSummary").mockImplementation(async (_r, _v, symId) =>
      sampleRefSummary(symId)
    );
    vi.spyOn(quillApi, "listSymbolReferences").mockResolvedValue(sampleReferences());
    vi.spyOn(quillApi, "getSymbolDependencies").mockImplementation(async (_r, _v, symId) =>
      symId === SYM_HELPER_ID ? sampleDependencies(false) : sampleDependencies(true)
    );

    render(<RepositoryExplorerPage />);

    // Overview & initial lists
    expect(
      await screen.findByRole("heading", { level: 1, name: "RehanIslam09/SST-Java---Assignment" })
    ).toBeInTheDocument();
    const mainFileButton = await screen.findByRole("button", { name: /src\/Main\.java.*383 lines/i });
    expect(mainFileButton).toBeInTheDocument();
    expect(await screen.findByText("solve(java.lang.String)")).toBeInTheDocument();
    expect(screen.getByText("solve(int[],int,int)")).toBeInTheDocument();

    // Select a file -> honest metadata-only source preview notice appears
    fireEvent.click(mainFileButton);
    expect(await screen.findByText(/Source preview unavailable/i)).toBeInTheDocument();

    // Select overloaded symbol solve(java.lang.String)
    const solveStrButton = await screen.findByRole("button", {
      name: /METHOD\s*solve\(java\.lang\.String\)/i,
    });
    fireEvent.click(solveStrButton);

    expect(
      await screen.findByText("quill-java-sym-v1:METHOD:Main#solve(String)")
    ).toBeInTheDocument();
    expect(screen.getByText("IllegalArgumentException")).toBeInTheDocument();

    // Unresolved, ambiguous, external, unsupported, and resolved references all shown
    expect(screen.getAllByText("UNRESOLVED").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText(/UNKNOWN_RECEIVER_TYPE/)).toBeInTheDocument();
    expect(screen.getAllByText("AMBIGUOUS").length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText("EXTERNAL").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText(/External: java\.lang\.String/)).toBeInTheDocument();
    expect(screen.getAllByText("UNSUPPORTED").length).toBeGreaterThanOrEqual(1);

    // Real dependency edge rendered with provenance & evidence span
    expect(screen.getAllByText(/TREE_SITTER/).length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText(/src\/Main\.java:205:8–205:28/)).toBeInTheDocument();

    // Click neighbor symbol incrementArray -> loads empty dependency state honestly
    const neighborButtons = screen.getAllByRole("button", { name: /incrementArray\(int\)/i });
    fireEvent.click(neighborButtons[0]);
    expect(
      await screen.findByText("No persisted 1-hop dependency edges for this symbol")
    ).toBeInTheDocument();
  });

  it("drops stale responses from an earlier version when switching versions rapidly", async () => {
    vi.spyOn(quillApi, "getRepositoryDetail").mockResolvedValue(sampleRepoDetail());
    vi.spyOn(quillApi, "listRepositoryVersions").mockResolvedValue({
      items: sampleVersions(),
      page: 0,
      size: 50,
      totalItems: 2,
      totalPages: 1,
    });

    let resolveVer2Files!: (value: PagedResponse<RepositoryFile>) => void;
    const ver2FilesPromise = new Promise<PagedResponse<RepositoryFile>>((resolve) => {
      resolveVer2Files = resolve;
    });

    vi.spyOn(quillApi, "listRepositoryFiles").mockImplementation(async (_r, versionId) => {
      if (versionId === VER_2_ID) {
        return ver2FilesPromise;
      }
      return {
        items: [
          {
            ...sampleFiles(VER_1_ID).items[0],
            filePath: "src/OldVersionOnly.java",
          },
        ],
        page: 0,
        size: 25,
        totalItems: 1,
        totalPages: 1,
      };
    });

    vi.spyOn(quillApi, "listVersionSymbols").mockImplementation(async (_r, versionId) =>
      versionId === VER_1_ID ? sampleSymbols(VER_1_ID) : { items: [], page: 0, size: 25, totalItems: 0, totalPages: 0 }
    );

    render(<RepositoryExplorerPage />);

    const versionSelect = await screen.findByLabelText("Repository version");
    // Switch immediately from VER_2_ID -> VER_1_ID before VER_2_ID files resolve
    fireEvent.change(versionSelect, { target: { value: VER_1_ID } });
    expect(await screen.findByText("src/OldVersionOnly.java")).toBeInTheDocument();

    // Now resolve slow VER_2_ID response; stale data must NOT overwrite VER_1_ID UI
    resolveVer2Files(sampleFiles(VER_2_ID));
    await waitFor(() => {
      expect(screen.getByText("src/OldVersionOnly.java")).toBeInTheDocument();
      expect(screen.queryByText("src/MainTest.java")).not.toBeInTheDocument();
    });
  });
});
