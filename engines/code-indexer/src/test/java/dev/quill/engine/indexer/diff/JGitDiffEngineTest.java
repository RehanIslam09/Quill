package dev.quill.engine.indexer.diff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.diff.DiffComputationException.DiffFailureKind;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JGitDiffEngineTest {

    @TempDir
    Path tempDir;

    private final JGitDiffEngine engine = new JGitDiffEngine(new RemoteRepositoryValidator(true));

    @Test
    void shouldComputeThreeDotDiffIgnoringUnrelatedTargetBranchCommits() throws Exception {
        Path repoDir = tempDir.resolve("three-dot");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            Files.writeString(repoDir.resolve("Shared.java"), "class Shared { int a = 1; }\n");
            git.add().addFilepattern(".").call();
            String ancestorSha = git.commit().setMessage("ancestor").call().getId().name();

            git.checkout().setCreateBranch(true).setName("pr-branch").setStartPoint(ancestorSha).call();
            Files.writeString(repoDir.resolve("Feature.java"), "public class Feature { int x = 42; }\n");
            git.add().addFilepattern("Feature.java").call();
            String headSha = git.commit().setMessage("pr commit").call().getId().name();

            git.checkout().setName("master").call();
            Files.writeString(repoDir.resolve("UnrelatedBaseOnly.java"), "class UnrelatedBaseOnly {}\n");
            Files.writeString(repoDir.resolve("Shared.java"), "class Shared { int a = 999; }\n");
            git.add().addFilepattern(".").call();
            String advancedBaseSha = git.commit().setMessage("unrelated base advance").call().getId().name();

            ThreeDotDiffResult result = engine.computeThreeDotDiff(
                    repoDir, advancedBaseSha, headSha, DiffLimits.defaults(), () -> false);

            assertEquals(ancestorSha, result.mergeBaseSha());
            assertEquals(1, result.mergeBaseCount());
            assertEquals(MergeBaseStrategy.SINGLE_LCA, result.mergeBaseStrategy());
            assertEquals(advancedBaseSha, result.baseSha());
            assertEquals(headSha, result.headSha());
            assertFalse(result.partial());
            assertEquals(1, result.files().size());
            assertEquals("Feature.java", result.files().get(0).filePath());
            assertEquals(DiffFileChangeType.ADDED, result.files().get(0).changeType());
        }
    }

    @Test
    void shouldClassifyCoreTypesAndAssertExactMultiHunkHeadersAndPatchExcerpts() throws Exception {
        Path repoDir = tempDir.resolve("core-types");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            Files.writeString(repoDir.resolve("ToModify.java"),
                    "line1\nline2\nline3\nline4\nline5\nline6\nline7\nline8\nline9\nline10\n");
            Files.writeString(repoDir.resolve("ToDelete.java"), "class ToDelete {}\n");
            Files.writeString(repoDir.resolve("PureRename.java"),
                    "alpha\nbeta\ngamma\ndelta\nepsilon\nzeta\neta\n");
            Files.writeString(repoDir.resolve("ModifiedRename.java"),
                    "one\ntwo\nthree\nfour\nfive\nsix\nseven\neight\nnine\nten\n");
            git.add().addFilepattern(".").call();
            String baseSha = git.commit().setMessage("base").call().getId().name();

            Files.writeString(repoDir.resolve("Added.java"), "class Added {\n  int a = 1;\n}\n");
            Files.writeString(repoDir.resolve("ToModify.java"),
                    "line1-changed\nline2\nline3\nline4\nline5\nline6\nline7\nline8\nline9\nline10-changed\n");
            Files.delete(repoDir.resolve("ToDelete.java"));
            Files.move(repoDir.resolve("PureRename.java"), repoDir.resolve("MovedPure.java"));
            Files.delete(repoDir.resolve("ModifiedRename.java"));
            Files.writeString(repoDir.resolve("MovedModified.java"),
                    "one\ntwo\nthree\nfour-edited\nfive\nsix\nseven\neight\nnine\nten\n");

            git.rm().addFilepattern("ToDelete.java").addFilepattern("PureRename.java")
                    .addFilepattern("ModifiedRename.java").call();
            git.add().addFilepattern(".").call();
            String headSha = git.commit().setMessage("head").call().getId().name();

            ThreeDotDiffResult result = engine.computeThreeDotDiff(
                    repoDir, baseSha, headSha, DiffLimits.defaults(), () -> false);

            assertFalse(result.partial());
            assertEquals(5, result.files().size());

            var byPath = result.files().stream()
                    .collect(Collectors.toMap(DiffFileChange::filePath, f -> f));

            DiffFileChange added = byPath.get("Added.java");
            assertEquals(DiffFileChangeType.ADDED, added.changeType());
            assertEquals("JAVA", added.language());
            assertEquals(3, added.additions());
            assertEquals(0, added.deletions());
            assertEquals(1, added.hunks().size());
            assertEquals("@@ -0,0 +1,3 @@", added.hunks().get(0).hunkHeader());
            assertEquals("+class Added {\n+  int a = 1;\n+}", added.hunks().get(0).patchExcerpt());

            DiffFileChange deleted = byPath.get("ToDelete.java");
            assertEquals(DiffFileChangeType.DELETED, deleted.changeType());
            assertEquals("@@ -1,1 +0,0 @@", deleted.hunks().get(0).hunkHeader());
            assertEquals("-class ToDelete {}", deleted.hunks().get(0).patchExcerpt());

            DiffFileChange modified = byPath.get("ToModify.java");
            assertEquals(DiffFileChangeType.MODIFIED, modified.changeType());
            assertEquals(2, modified.hunks().size());
            assertEquals("@@ -1,4 +1,4 @@", modified.hunks().get(0).hunkHeader());
            assertEquals("-line1\n+line1-changed\n line2\n line3\n line4",
                    modified.hunks().get(0).patchExcerpt());
            assertEquals("@@ -7,4 +7,4 @@", modified.hunks().get(1).hunkHeader());
            assertEquals(" line7\n line8\n line9\n-line10\n+line10-changed",
                    modified.hunks().get(1).patchExcerpt());

            DiffFileChange pureRename = byPath.get("MovedPure.java");
            assertEquals(DiffFileChangeType.RENAMED, pureRename.changeType());
            assertEquals("PureRename.java", pureRename.previousPath());
            assertEquals(100, pureRename.renameScore());
            assertTrue(pureRename.hunks().isEmpty());

            DiffFileChange modRename = byPath.get("MovedModified.java");
            assertEquals(DiffFileChangeType.RENAMED, modRename.changeType());
            assertEquals("ModifiedRename.java", modRename.previousPath());
            assertEquals(1, modRename.hunks().size());
            assertEquals("@@ -1,7 +1,7 @@", modRename.hunks().get(0).hunkHeader());
            assertEquals(" one\n two\n three\n-four\n+four-edited\n five\n six\n seven",
                    modRename.hunks().get(0).patchExcerpt());
        }
    }

    @Test
    void shouldHandleBinaryFileRenameLargeBinaryTypeChangedSymlinkTransitionsAndSpecialModes() throws Exception {
        Path repoDir = tempDir.resolve("special-cases");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            Repository repo = git.getRepository();
            Files.createDirectories(repoDir.resolve("café"));
            Files.writeString(repoDir.resolve("NoEof.txt"), "hello", StandardCharsets.UTF_8);
            Files.write(repoDir.resolve("LineEndings.txt"), "a\nb\n".getBytes(StandardCharsets.UTF_8));
            Files.write(repoDir.resolve("script.sh"), "#!/bin/sh\necho hi\n".getBytes(StandardCharsets.UTF_8));
            Files.write(repoDir.resolve("OldBin.dat"),
                    new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07});
            Files.writeString(repoDir.resolve("FileToSymlink.txt"), "plain content\n");
            git.add().addFilepattern(".").call();

            // Seed a symlink entry in base commit via DirCache so symlink->file is also tested OS-independently
            String commit1 = git.commit().setMessage("base1").call().getId().name();
            ObjectId linkTargetId;
            ObjectId fileToLinkBlobId;
            try (ObjectInserter oi = repo.newObjectInserter()) {
                linkTargetId = oi.insert(Constants.OBJ_BLOB, "link-target".getBytes(StandardCharsets.UTF_8));
                fileToLinkBlobId = oi.insert(Constants.OBJ_BLOB, "plain content\n".getBytes(StandardCharsets.UTF_8));
                var treeRev = git.getRepository().parseCommit(ObjectId.fromString(commit1)).getTree();
                try (var baseReader = repo.newObjectReader()) {
                    DirCache dcBase = DirCache.read(baseReader, treeRev);
                    DirCacheBuilder bBase = dcBase.builder();
                    for (int i = 0; i < dcBase.getEntryCount(); i++) {
                        bBase.add(dcBase.getEntry(i));
                    }
                    addEntry(bBase, "SymlinkToFile.txt", FileMode.SYMLINK, linkTargetId);
                    bBase.finish();
                    ObjectId baseTreeId = dcBase.writeTree(oi);
                    CommitBuilder baseCb = new CommitBuilder();
                    baseCb.setTreeId(baseTreeId);
                    baseCb.setParentId(ObjectId.fromString(commit1));
                    var ident = new PersonIdent("dev", "dev@quill.dev");
                    baseCb.setAuthor(ident);
                    baseCb.setCommitter(ident);
                    baseCb.setMessage("base-with-symlink");
                    String baseSha = oi.insert(baseCb).name();

                    // Keep everything in baseSha while changing special test files in headSha
                    DirCache dc = DirCache.newInCore();
                    DirCacheBuilder builder = dc.builder();
                    ObjectId noEofNewId = oi.insert(Constants.OBJ_BLOB, "hello-world".getBytes(StandardCharsets.UTF_8));
                    ObjectId crlfId = oi.insert(Constants.OBJ_BLOB, "a\r\nb\r\n".getBytes(StandardCharsets.UTF_8));
                    ObjectId scriptId = oi.insert(
                            Constants.OBJ_BLOB, "#!/bin/sh\necho hi\n".getBytes(StandardCharsets.UTF_8));
                    ObjectId emptyId = oi.insert(Constants.OBJ_BLOB, new byte[0]);
                    byte[] largeBin = new byte[512];
                    largeBin[0] = 0x00;
                    largeBin[1] = 0x7f;
                    ObjectId binId = oi.insert(Constants.OBJ_BLOB, largeBin);
                    ObjectId renamedBinId = oi.insert(
                            Constants.OBJ_BLOB, new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07});
                    ObjectId unicodeId = oi.insert(Constants.OBJ_BLOB, "class Résumé {}\n".getBytes(StandardCharsets.UTF_8));
                    ObjectId newLinkId = oi.insert(Constants.OBJ_BLOB, "../new-target".getBytes(StandardCharsets.UTF_8));

                    addEntry(builder, "Empty.txt", FileMode.REGULAR_FILE, emptyId);
                    addEntry(builder, "FileToSymlink.txt", FileMode.SYMLINK, newLinkId);
                    addEntry(builder, "LineEndings.txt", FileMode.REGULAR_FILE, crlfId);
                    addEntry(builder, "NewBin.dat", FileMode.REGULAR_FILE, renamedBinId);
                    addEntry(builder, "NoEof.txt", FileMode.REGULAR_FILE, noEofNewId);
                    addEntry(builder, "SymlinkToFile.txt", FileMode.REGULAR_FILE, fileToLinkBlobId);
                    addEntry(builder, "bin.dat", FileMode.REGULAR_FILE, binId);
                    addEntry(builder, "café/Résumé_日本語.java", FileMode.REGULAR_FILE, unicodeId);
                    addEntry(builder, "link-file", FileMode.SYMLINK, newLinkId);
                    addEntry(builder, "script.sh", FileMode.EXECUTABLE_FILE, scriptId);
                    addEntry(builder, "submod", FileMode.GITLINK, ObjectId.fromString("1".repeat(40)));
                    builder.finish();

                    ObjectId treeId = dc.writeTree(oi);
                    CommitBuilder cb = new CommitBuilder();
                    cb.setTreeId(treeId);
                    cb.setParentId(ObjectId.fromString(baseSha));
                    cb.setAuthor(ident);
                    cb.setCommitter(ident);
                    cb.setMessage("head-special");
                    String headSha = oi.insert(cb).name();
                    oi.flush();

                    DiffLimits customLimits = new DiffLimits(
                            500, 2_000, 5_000_000L, 128, 65_536, 50, 500, 100, 3, Duration.ofSeconds(10), 100);
                    ThreeDotDiffResult result = engine.computeThreeDotDiff(
                            repoDir, baseSha, headSha, customLimits, () -> false);

                    var byPath = result.files().stream()
                            .collect(Collectors.toMap(DiffFileChange::filePath, f -> f));

                    assertFalse(result.partial());

                    DiffFileChange bin = byPath.get("bin.dat");
                    assertEquals(DiffFileChangeType.BINARY, bin.changeType());
                    assertTrue(bin.binary());
                    assertTrue(bin.hunks().isEmpty());

                    DiffFileChange binRename = byPath.get("NewBin.dat");
                    assertEquals(DiffFileChangeType.RENAMED, binRename.changeType());
                    assertEquals("OldBin.dat", binRename.previousPath());
                    assertTrue(binRename.binary());
                    assertTrue(binRename.hunks().isEmpty());

                    DiffFileChange fileToLink = byPath.get("FileToSymlink.txt");
                    assertEquals(DiffFileChangeType.TYPE_CHANGED, fileToLink.changeType());
                    assertEquals("100644", fileToLink.oldFileMode());
                    assertEquals("120000", fileToLink.newFileMode());
                    assertTrue(fileToLink.unsupported());
                    assertEquals("SYMLINK_ENTRY", fileToLink.unsupportedReason());

                    DiffFileChange linkToFile = byPath.get("SymlinkToFile.txt");
                    assertEquals(DiffFileChangeType.TYPE_CHANGED, linkToFile.changeType());
                    assertEquals("120000", linkToFile.oldFileMode());
                    assertEquals("100644", linkToFile.newFileMode());
                    assertTrue(linkToFile.unsupported());
                    assertEquals("SYMLINK_ENTRY", linkToFile.unsupportedReason());

                    DiffFileChange empty = byPath.get("Empty.txt");
                    assertEquals(DiffFileChangeType.ADDED, empty.changeType());
                    assertEquals(0, empty.additions());
                    assertTrue(empty.hunks().isEmpty());

                    DiffFileChange modeOnly = byPath.get("script.sh");
                    assertEquals(DiffFileChangeType.MODE_CHANGED, modeOnly.changeType());
                    assertEquals("100644", modeOnly.oldFileMode());
                    assertEquals("100755", modeOnly.newFileMode());
                    assertTrue(modeOnly.hunks().isEmpty());

                    DiffFileChange link = byPath.get("link-file");
                    assertEquals(DiffFileChangeType.UNSUPPORTED, link.changeType());
                    assertTrue(link.unsupported());
                    assertEquals("SYMLINK_ENTRY", link.unsupportedReason());

                    DiffFileChange submod = byPath.get("submod");
                    assertEquals(DiffFileChangeType.UNSUPPORTED, submod.changeType());
                    assertTrue(submod.unsupported());
                    assertEquals("SUBMODULE_ENTRY", submod.unsupportedReason());

                    DiffFileChange unicode = byPath.get("café/Résumé_日本語.java");
                    assertEquals(DiffFileChangeType.ADDED, unicode.changeType());
                    assertEquals(1, unicode.additions());

                    DiffFileChange crlf = byPath.get("LineEndings.txt");
                    assertEquals(DiffFileChangeType.MODIFIED, crlf.changeType());
                    assertEquals(2, crlf.additions());
                    assertEquals(2, crlf.deletions());

                    DiffFileChange noEof = byPath.get("NoEof.txt");
                    assertEquals(1, noEof.hunks().size());
                    assertTrue(noEof.hunks().get(0).oldMissingNewlineAtEof());
                    assertTrue(noEof.hunks().get(0).newMissingNewlineAtEof());
                    assertTrue(noEof.hunks().get(0).patchExcerpt().contains("\\ No newline at end of file"));
                }
            }
        }
    }

    @Test
    void shouldEnforceEofMarkerBudgetsRawScanLimitRenameLimitAndBlobSizeLimits() throws Exception {
        Path repoDir = tempDir.resolve("limits");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            Files.writeString(repoDir.resolve("NoEof.txt"), "short-line", StandardCharsets.UTF_8);
            Files.writeString(repoDir.resolve("Big.java"), "a\n");
            Files.writeString(repoDir.resolve("Ren1.txt"), "rename content one\nline two\nline three\n");
            Files.writeString(repoDir.resolve("Ren2.txt"), "rename content two\nline two\nline three\n");
            git.add().addFilepattern(".").call();
            String baseSha = git.commit().setMessage("base").call().getId().name();

            String manyLines = IntStream.range(0, 50)
                    .mapToObj(i -> "int v" + i + " = " + i + ";")
                    .collect(Collectors.joining("\n")) + "\n";
            Files.writeString(repoDir.resolve("NoEof.txt"), "edited-short", StandardCharsets.UTF_8);
            Files.writeString(repoDir.resolve("Big.java"), manyLines);
            Files.writeString(repoDir.resolve("Extra1.java"), "class Extra1 {}\n");
            Files.writeString(repoDir.resolve("Extra2.java"), "class Extra2 {}\n");
            Files.move(repoDir.resolve("Ren1.txt"), repoDir.resolve("MovedRen1.txt"));
            Files.writeString(repoDir.resolve("MovedRen1.txt"), "rename content one\nline two-mod\nline three\n");
            Files.move(repoDir.resolve("Ren2.txt"), repoDir.resolve("MovedRen2.txt"));
            Files.writeString(repoDir.resolve("MovedRen2.txt"), "rename content two\nline two-mod\nline three\n");
            git.rm().addFilepattern("Ren1.txt").addFilepattern("Ren2.txt").call();
            git.add().addFilepattern(".").call();
            String headSha = git.commit().setMessage("head").call().getId().name();

            // 1. Tight byte/line budget on NoEof.txt: EOF marker must NEVER exceed maxPerFilePatchBytes or maxLines
            DiffLimits tightEofLimits = new DiffLimits(
                    500, 2_000, 5_000_000L, 1_048_576, 20, 50, 2, 100, 3, Duration.ofSeconds(10), 100);
            ThreeDotDiffResult eofCapped = engine.computeThreeDotDiff(
                    repoDir, baseSha, headSha, tightEofLimits, () -> false);
            DiffFileChange noEofChange = eofCapped.files().stream()
                    .filter(f -> "NoEof.txt".equals(f.filePath()))
                    .findFirst()
                    .orElseThrow();
            assertTrue(eofCapped.partial());
            assertTrue(noEofChange.hunksTruncated());
            assertTrue(noEofChange.patchBytes() <= 20);
            for (DiffHunk h : noEofChange.hunks()) {
                assertTrue(h.patchBytes() <= 20);
                assertTrue(h.patchExcerpt().split("\n", -1).length <= 2);
                assertTrue(h.oldMissingNewlineAtEof());
                assertTrue(h.truncated());
            }

            // 2. Oversized blob detection
            DiffLimits smallBlobLimits = new DiffLimits(
                    500, 2_000, 5_000_000L, 64, 65_536, 50, 500, 100, 3, Duration.ofSeconds(10), 100);
            ThreeDotDiffResult oversizedRes = engine.computeThreeDotDiff(
                    repoDir, baseSha, headSha, smallBlobLimits, () -> false);
            assertTrue(oversizedRes.partial());
            assertEquals("OVERSIZED_BLOB", oversizedRes.truncationReason());
            assertTrue(oversizedRes.unsupportedFileCount() >= 1);

            // 3. Max raw diff entries cap bounds scanning BEFORE RenameDetector
            DiffLimits tinyRawLimit = new DiffLimits(
                    2, 3, 5_000_000L, 1_048_576, 65_536, 50, 500, 100, 3, Duration.ofSeconds(10), 100);
            ThreeDotDiffResult rawCapRes = engine.computeThreeDotDiff(
                    repoDir, baseSha, headSha, tinyRawLimit, () -> false);
            assertTrue(rawCapRes.partial());
            assertEquals("MAX_RAW_DIFF_ENTRIES_EXCEEDED", rawCapRes.truncationReason());
            assertTrue(rawCapRes.filesChangedCount() <= 2);

            // 4. Rename limit exceeded
            DiffLimits tightRename = new DiffLimits(
                    500, 2_000, 5_000_000L, 1_048_576, 65_536, 50, 500, 1, 3, Duration.ofSeconds(10), 100);
            ThreeDotDiffResult renameCapRes = engine.computeThreeDotDiff(
                    repoDir, baseSha, headSha, tightRename, () -> false);
            assertTrue(renameCapRes.partial());
            assertEquals("RENAME_LIMIT_EXCEEDED", renameCapRes.truncationReason());

            // 5. Max changed files cap (with raw limit large enough to allow full scan)
            DiffLimits maxOneFile = new DiffLimits(
                    1, 2_000, 5_000_000L, 1_048_576, 65_536, 50, 500, 100, 3, Duration.ofSeconds(10), 100);
            ThreeDotDiffResult maxFilesRes = engine.computeThreeDotDiff(
                    repoDir, baseSha, headSha, maxOneFile, () -> false);
            assertTrue(maxFilesRes.partial());
            assertEquals("MAX_FILES_EXCEEDED", maxFilesRes.truncationReason());
            assertEquals(1, maxFilesRes.filesChangedCount());
        }
    }

    @Test
    void shouldResolveCrissCrossMergeBasesRecursivelyAndFailExplicitlyOnConflictsOrMissingAncestry()
            throws Exception {
        Path repoDir = tempDir.resolve("ancestry");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            Repository repo = git.getRepository();
            Files.writeString(repoDir.resolve("Root.java"), "class Root {}\n");
            Files.writeString(repoDir.resolve("SharedBase.java"), "class SharedBase { int v = 0; }\n");
            git.add().addFilepattern(".").call();
            String rootSha = git.commit().setMessage("root").call().getId().name();

            // Clean criss-cross ancestry: C1 adds A.java, C2 adds B.java.
            // Both M1 (base) and M2 (head) merge C1+C2; M1 also adds TargetOnly.java; M2 adds HeadOnly.java.
            git.checkout().setCreateBranch(true).setName("b1").setStartPoint(rootSha).call();
            Files.writeString(repoDir.resolve("A.java"), "class A {}\n");
            git.add().addFilepattern("A.java").call();
            String c1 = git.commit().setMessage("c1").call().getId().name();

            git.checkout().setCreateBranch(true).setName("b2").setStartPoint(rootSha).call();
            Files.writeString(repoDir.resolve("B.java"), "class B {}\n");
            git.add().addFilepattern("B.java").call();
            String c2 = git.commit().setMessage("c2").call().getId().name();

            git.checkout().setName("b1").call();
            MergeResult mergeB1 = git.merge().include(ObjectId.fromString(c2)).call();
            assertTrue(mergeB1.getMergeStatus().isSuccessful());
            Files.writeString(repoDir.resolve("TargetOnly.java"), "class TargetOnly {}\n");
            git.add().addFilepattern("TargetOnly.java").call();
            String m1Base = git.commit().setMessage("m1-target-only").call().getId().name();

            git.checkout().setName("b2").call();
            MergeResult mergeB2 = git.merge().include(ObjectId.fromString(c1)).call();
            assertTrue(mergeB2.getMergeStatus().isSuccessful());
            Files.writeString(repoDir.resolve("HeadOnly.java"), "class HeadOnly {}\n");
            git.add().addFilepattern("HeadOnly.java").call();
            String m2Head = git.commit().setMessage("m2-head-only").call().getId().name();

            // 1. Identical SHAs -> empty IDENTICAL_COMMIT change set
            ThreeDotDiffResult identical = engine.computeThreeDotDiff(
                    repoDir, rootSha, rootSha, DiffLimits.defaults(), () -> false);
            assertEquals(rootSha, identical.mergeBaseSha());
            assertEquals(MergeBaseStrategy.IDENTICAL_COMMIT, identical.mergeBaseStrategy());
            assertTrue(identical.files().isEmpty());
            assertFalse(identical.partial());

            // 2. Clean criss-cross -> RECURSIVE_VIRTUAL_BASE: ONLY HeadOnly.java reported!
            //    Neither A.java, B.java (ancestor changes already in base), nor TargetOnly.java leaks!
            ThreeDotDiffResult crissCross = engine.computeThreeDotDiff(
                    repoDir, m1Base, m2Head, DiffLimits.defaults(), () -> false);
            assertEquals(MergeBaseStrategy.RECURSIVE_VIRTUAL_BASE, crissCross.mergeBaseStrategy());
            assertTrue(crissCross.mergeBaseCount() >= 2);
            assertEquals(1, crissCross.files().size());
            assertEquals("HeadOnly.java", crissCross.files().get(0).filePath());
            assertEquals(DiffFileChangeType.ADDED, crissCross.files().get(0).changeType());

            // 3. Conflicting common ancestors -> explicit CRISS_CROSS_MERGE_BASE_FAILED
            git.checkout().setCreateBranch(true).setName("cb1").setStartPoint(rootSha).call();
            Files.writeString(repoDir.resolve("Conflict.java"), "class Conflict { int x = 1; }\n");
            git.add().addFilepattern("Conflict.java").call();
            String cc1 = git.commit().setMessage("cc1").call().getId().name();

            git.checkout().setCreateBranch(true).setName("cb2").setStartPoint(rootSha).call();
            Files.writeString(repoDir.resolve("Conflict.java"), "class Conflict { int x = 2; }\n");
            git.add().addFilepattern("Conflict.java").call();
            String cc2 = git.commit().setMessage("cc2").call().getId().name();

            git.checkout().setName("cb1").call();
            // Force resolved tree merging cc1 + cc2 so both ancestors are parents
            String resolvedBase = createTwoParentResolvedCommit(
                    repo, cc1, cc2, "Conflict.java", "class Conflict { int x = 12; }\n", "cm1");
            String resolvedHead = createTwoParentResolvedCommit(
                    repo, cc2, cc1, "Conflict.java", "class Conflict { int x = 12; }\n", "cm2");

            DiffComputationException exCrissConflict = assertThrows(
                    DiffComputationException.class,
                    () -> engine.computeThreeDotDiff(
                            repoDir, resolvedBase, resolvedHead, DiffLimits.defaults(), () -> false));
            assertEquals(DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED, exCrissConflict.getFailureKind());
            assertFalse(exCrissConflict.isRetryable());

            // 4. Cancellation during recursive merge-base synthesis -> CANCELLED
            AtomicInteger checks = new AtomicInteger(0);
            DiffComputationException exCancelDuringSynthesis = assertThrows(
                    DiffComputationException.class,
                    () -> engine.computeThreeDotDiff(
                            repoDir, m1Base, m2Head, DiffLimits.defaults(),
                            () -> checks.incrementAndGet() >= 3));
            assertEquals(DiffFailureKind.CANCELLED, exCancelDuringSynthesis.getFailureKind());

            // 5. Missing commits -> REVISION_NOT_FOUND
            String missingSha = "0".repeat(40);
            DiffComputationException exMissingBase = assertThrows(
                    DiffComputationException.class,
                    () -> engine.computeThreeDotDiff(
                            repoDir, missingSha, rootSha, DiffLimits.defaults(), () -> false));
            assertEquals(DiffFailureKind.REVISION_NOT_FOUND, exMissingBase.getFailureKind());

            // 6. Orphan commit with zero merge base -> NO_MERGE_BASE
            try (ObjectInserter oi = repo.newObjectInserter()) {
                ObjectId orphanBlob = oi.insert(Constants.OBJ_BLOB, "orphan\n".getBytes(StandardCharsets.UTF_8));
                DirCache dc = DirCache.newInCore();
                DirCacheBuilder builder = dc.builder();
                addEntry(builder, "Orphan.txt", FileMode.REGULAR_FILE, orphanBlob);
                builder.finish();
                ObjectId orphanTree = dc.writeTree(oi);
                CommitBuilder cb = new CommitBuilder();
                cb.setTreeId(orphanTree);
                var ident = new PersonIdent("dev", "dev@quill.dev");
                cb.setAuthor(ident);
                cb.setCommitter(ident);
                cb.setMessage("orphan");
                String orphanSha = oi.insert(cb).name();
                oi.flush();

                DiffComputationException exNoBase = assertThrows(
                        DiffComputationException.class,
                        () -> engine.computeThreeDotDiff(
                                repoDir, rootSha, orphanSha, DiffLimits.defaults(), () -> false));
                assertEquals(DiffFailureKind.NO_MERGE_BASE, exNoBase.getFailureKind());
            }

            // 7. Immediate cancellation -> CANCELLED
            AtomicBoolean cancelled = new AtomicBoolean(true);
            DiffComputationException exCancelled = assertThrows(
                    DiffComputationException.class,
                    () -> engine.computeThreeDotDiff(
                            repoDir, rootSha, m2Head, DiffLimits.defaults(), cancelled::get));
            assertEquals(DiffFailureKind.CANCELLED, exCancelled.getFailureKind());
        }
    }

    private static String createTwoParentResolvedCommit(
            Repository repo,
            String parentOneSha,
            String parentTwoSha,
            String fileName,
            String content,
            String message) throws Exception {
        try (ObjectInserter oi = repo.newObjectInserter()) {
            ObjectId blobId = oi.insert(Constants.OBJ_BLOB, content.getBytes(StandardCharsets.UTF_8));
            DirCache dc = DirCache.newInCore();
            DirCacheBuilder builder = dc.builder();
            addEntry(builder, fileName, FileMode.REGULAR_FILE, blobId);
            builder.finish();
            ObjectId treeId = dc.writeTree(oi);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(treeId);
            cb.setParentIds(ObjectId.fromString(parentOneSha), ObjectId.fromString(parentTwoSha));
            var ident = new PersonIdent("dev", "dev@quill.dev");
            cb.setAuthor(ident);
            cb.setCommitter(ident);
            cb.setMessage(message);
            String sha = oi.insert(cb).name();
            oi.flush();
            return sha;
        }
    }

    private static void addEntry(DirCacheBuilder builder, String path, FileMode mode, ObjectId objectId) {
        DirCacheEntry entry = new DirCacheEntry(path);
        entry.setFileMode(mode);
        entry.setObjectId(objectId);
        builder.add(entry);
    }
}
