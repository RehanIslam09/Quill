package dev.quill.engine.indexer.diff;

import dev.quill.engine.indexer.diff.DiffComputationException.DiffFailureKind;
import dev.quill.engine.indexer.discovery.FileLanguageDetector;
import dev.quill.engine.indexer.git.RemoteRepositoryValidator;
import dev.quill.engine.indexer.git.RepositoryIngestionException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.CanceledException;
import org.eclipse.jgit.diff.DiffAlgorithm;
import org.eclipse.jgit.diff.DiffAlgorithm.SupportedAlgorithm;
import org.eclipse.jgit.diff.DiffConfig;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffEntry.ChangeType;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.diff.RenameDetector;
import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.LargeObjectException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.errors.NoMergeBaseException;
import org.eclipse.jgit.lib.AbbreviatedObjectId;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.MutableObjectId;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.merge.RecursiveMerger;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.TreeFilter;

/**
 * Pure Java bounded Eclipse JGit three-dot ({@code merge-base -> head}) diff engine.
 *
 * <p>Uses {@link RevFilter#MERGE_BASE} and JGit {@link RecursiveMerger} in-core synthesis when
 * multiple common ancestors exist, bounded {@link TreeWalk} scanning, shared {@link ObjectReader}
 * rename detection, and strict hunk line/byte accounting without mutating working-tree HEAD.
 *
 * <p><strong>Timeout guarantee:</strong> Cooperative deadline and cancellation checks execute at
 * every controllable stage (merge-base walk, recursive ancestor merging, tree scanning, rename
 * detection via {@link ProgressMonitor}, and per-file hunk extraction). Individual synchronous
 * {@link DiffAlgorithm} {@code HISTOGRAM} invocations cannot be preempted mid-call by JGit.
 */
public class JGitDiffEngine {

    private static final int BINARY_SNIFF_BYTES = 8192;
    private static final int TREE_WALK_CHECK_INTERVAL = 64;
    private static final int MAX_RECURSIVE_MERGE_STEPS = 200;
    private static final String NO_EOF_NEWLINE_MARKER = "\\ No newline at end of file";
    private static final int NO_EOF_NEWLINE_MARKER_BYTES =
            NO_EOF_NEWLINE_MARKER.getBytes(StandardCharsets.UTF_8).length;

    private final RemoteRepositoryValidator validator;
    private final FileLanguageDetector languageDetector;

    public JGitDiffEngine(RemoteRepositoryValidator validator) {
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
        this.languageDetector = new FileLanguageDetector();
    }

    public ThreeDotDiffResult computeThreeDotDiff(
            Path repositoryDirectory,
            String baseCommitSha,
            String headCommitSha,
            DiffLimits limits,
            BooleanSupplier cancellationCheck) {
        Objects.requireNonNull(repositoryDirectory, "repositoryDirectory must not be null");
        Objects.requireNonNull(limits, "limits must not be null");
        BooleanSupplier cancel = cancellationCheck != null ? cancellationCheck : () -> false;

        String baseSha = validateSha(baseCommitSha, "base");
        String headSha = validateSha(headCommitSha, "head");

        long startNs = System.nanoTime();
        Instant deadline = Instant.now().plus(limits.maxProcessingDuration());
        ProgressMonitor monitor = new DeadlineProgressMonitor(cancel, deadline);

        try (Git git = Git.open(repositoryDirectory.toFile())) {
            Repository repo = git.getRepository();
            try (RevWalk revWalk = new RevWalk(repo);
                    ObjectReader baseReader = repo.newObjectReader()) {
                checkActive(cancel, deadline);

                RevCommit baseCommit = parseCommit(revWalk, baseSha, "base");
                RevCommit headCommit = parseCommit(revWalk, headSha, "head");
                RevTree headTree = revWalk.parseTree(headCommit.getTree());

                MergeBaseResolution mergeBase = resolveMergeBase(
                        repo, revWalk, baseCommit, headCommit, baseSha, headSha, monitor, cancel, deadline);
                try {
                    ObjectReader activeReader = mergeBase.virtualBaseReader() != null
                            ? mergeBase.virtualBaseReader()
                            : baseReader;

                    checkActive(cancel, deadline);
                    BoundedScanResult rawScan = scanRawDiffEntriesBounded(
                            activeReader, mergeBase.tree(), headTree, limits, cancel, deadline);

                    boolean partial = rawScan.overflowed();
                    String truncationReason = partial ? "MAX_RAW_DIFF_ENTRIES_EXCEEDED" : null;

                    long renameStartNs = System.nanoTime();
                    List<DiffEntry> entries;
                    if (rawScan.overflowed()) {
                        // Do not run RenameDetector on incomplete raw candidate sets.
                        entries = new ArrayList<>(rawScan.entries());
                    } else {
                        List<DiffEntry> renameCandidates = new ArrayList<>();
                        List<DiffEntry> directTypeChanges = new ArrayList<>();
                        for (DiffEntry rawEntry : rawScan.entries()) {
                            if (hasModeTypeChanged(rawEntry.getOldMode(), rawEntry.getNewMode())) {
                                directTypeChanges.add(rawEntry);
                            } else {
                                renameCandidates.add(rawEntry);
                            }
                        }
                        DiffConfig diffConfig = repo.getConfig().get(DiffConfig.KEY);
                        RenameDetector renameDetector = new RenameDetector(activeReader, diffConfig);
                        renameDetector.setBigFileThreshold(limits.maxBlobBytesForDiff());
                        renameDetector.setSkipContentRenamesForBinaryFiles(true);
                        renameDetector.setRenameLimit(limits.renameLimit());
                        renameDetector.addAll(renameCandidates);
                        try {
                            entries = new ArrayList<>(renameDetector.compute(activeReader, monitor));
                        } catch (CanceledException ex) {
                            throw buildInterruptException(cancel, deadline, ex);
                        }
                        entries.addAll(directTypeChanges);
                        if (renameDetector.isOverRenameLimit()) {
                            partial = true;
                            truncationReason = firstNonNull(truncationReason, "RENAME_LIMIT_EXCEEDED");
                        }
                    }
                    long renameMillis = (System.nanoTime() - renameStartNs) / 1_000_000L;

                    entries.sort(Comparator
                            .comparing((DiffEntry e) -> canonicalPath(e))
                            .thenComparing(e -> e.getChangeType().name()));

                    int totalDiscovered = entries.size();
                    List<DiffFileChange> fileChanges = new ArrayList<>();
                    int totalAdditions = 0;
                    int totalDeletions = 0;
                    int totalHunks = 0;
                    long totalPatchBytes = 0L;
                    int binaryCount = 0;
                    int unsupportedCount = 0;

                    for (int i = 0; i < entries.size(); i++) {
                        checkActive(cancel, deadline);
                        if (i >= limits.maxChangedFiles()) {
                            partial = true;
                            truncationReason = firstNonNull(truncationReason, "MAX_FILES_EXCEEDED");
                            break;
                        }

                        long remainingTotalPatchBudget = Math.max(0L, limits.maxTotalDiffBytes() - totalPatchBytes);
                        FileDiffOutcome outcome = processEntry(
                                i, entries.get(i), activeReader, limits, remainingTotalPatchBudget);
                        DiffFileChange fileChange = outcome.fileChange();
                        fileChanges.add(fileChange);

                        totalAdditions += fileChange.additions();
                        totalDeletions += fileChange.deletions();
                        totalHunks += fileChange.hunks().size();
                        totalPatchBytes += fileChange.patchBytes();
                        if (fileChange.binary()) {
                            binaryCount++;
                        }
                        if (fileChange.unsupported()) {
                            unsupportedCount++;
                        }
                        if (outcome.truncated()) {
                            partial = true;
                            truncationReason = firstNonNull(truncationReason, outcome.truncationReason());
                        }
                    }

                    long durationMillis = (System.nanoTime() - startNs) / 1_000_000L;
                    return new ThreeDotDiffResult(
                            baseSha,
                            headSha,
                            mergeBase.mergeBaseSha(),
                            mergeBase.count(),
                            mergeBase.strategy(),
                            ThreeDotDiffResult.ALGORITHM_VERSION,
                            partial,
                            truncationReason,
                            totalDiscovered,
                            fileChanges.size(),
                            totalAdditions,
                            totalDeletions,
                            totalHunks,
                            totalPatchBytes,
                            binaryCount,
                            unsupportedCount,
                            durationMillis,
                            renameMillis,
                            fileChanges);
                } finally {
                    if (mergeBase.virtualResolver() != null) {
                        mergeBase.virtualResolver().close();
                    }
                }
            }
        } catch (DiffComputationException ex) {
            throw ex;
        } catch (MissingObjectException ex) {
            throw new DiffComputationException(
                    DiffFailureKind.REVISION_NOT_FOUND,
                    "Missing Git object while computing three-dot diff",
                    ex);
        } catch (IncorrectObjectTypeException | LargeObjectException ex) {
            throw new DiffComputationException(
                    DiffFailureKind.CORRUPT_OBJECT,
                    "Invalid or oversized Git object structure while computing diff",
                    ex);
        } catch (IOException ex) {
            throw new DiffComputationException(
                    DiffFailureKind.IO_ERROR,
                    "I/O failure while computing three-dot diff",
                    ex);
        }
    }

    private String validateSha(String sha, String label) {
        try {
            return validator.validateCommitSha(sha);
        } catch (RepositoryIngestionException ex) {
            throw new DiffComputationException(
                    DiffFailureKind.INVALID_REVISION,
                    "Invalid " + label + " commit SHA format",
                    ex);
        }
    }

    private RevCommit parseCommit(RevWalk revWalk, String sha, String label) throws IOException {
        try {
            return revWalk.parseCommit(ObjectId.fromString(sha));
        } catch (MissingObjectException ex) {
            throw new DiffComputationException(
                    DiffFailureKind.REVISION_NOT_FOUND,
                    "Missing " + label + " commit in repository: " + sha,
                    ex);
        } catch (IncorrectObjectTypeException ex) {
            throw new DiffComputationException(
                    DiffFailureKind.INVALID_REVISION,
                    "Object is not a commit for " + label + ": " + sha,
                    ex);
        }
    }

    private MergeBaseResolution resolveMergeBase(
            Repository repo,
            RevWalk revWalk,
            RevCommit baseCommit,
            RevCommit headCommit,
            String baseSha,
            String headSha,
            ProgressMonitor monitor,
            BooleanSupplier cancel,
            Instant deadline) throws IOException {
        if (baseSha.equals(headSha)) {
            RevTree tree = revWalk.parseTree(baseCommit.getTree());
            return new MergeBaseResolution(
                    baseCommit.getId().name(), tree, 1, MergeBaseStrategy.IDENTICAL_COMMIT, null);
        }
        revWalk.reset();
        revWalk.setRevFilter(RevFilter.MERGE_BASE);
        revWalk.markStart(baseCommit);
        revWalk.markStart(headCommit);

        List<RevCommit> mergeBases = new ArrayList<>();
        RevCommit next;
        while ((next = revWalk.next()) != null) {
            checkActive(cancel, deadline);
            mergeBases.add(next);
        }
        if (mergeBases.isEmpty()) {
            throw new DiffComputationException(
                    DiffFailureKind.NO_MERGE_BASE,
                    "No merge base exists between base " + baseSha + " and head " + headSha);
        }
        if (mergeBases.size() == 1) {
            RevCommit single = mergeBases.get(0);
            RevTree tree = revWalk.parseTree(single.getTree());
            return new MergeBaseResolution(
                    single.getId().name(), tree, 1, MergeBaseStrategy.SINGLE_LCA, null);
        }

        // Multiple LCAs (criss-cross history): synthesize recursive virtual merge base cleanly.
        BoundedRecursiveMergeBaseResolver resolver = new BoundedRecursiveMergeBaseResolver(
                repo, monitor, cancel, deadline, MAX_RECURSIVE_MERGE_STEPS);
        try {
            RevCommit virtualBase = resolver.resolveVirtualBase(baseCommit.getId(), headCommit.getId());
            if (virtualBase == null) {
                throw new DiffComputationException(
                        DiffFailureKind.NO_MERGE_BASE,
                        "No virtual merge base resolved between " + baseSha + " and " + headSha);
            }
            if (!resolver.ancestorContentConflicts().isEmpty()) {
                throw new DiffComputationException(
                        DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED,
                        "Conflicting common ancestors prevent deterministic virtual merge base synthesis");
            }
            RevTree virtualTree = resolver.parseVirtualTree(virtualBase.getTree());
            return new MergeBaseResolution(
                    virtualBase.getId().name(),
                    virtualTree,
                    mergeBases.size(),
                    MergeBaseStrategy.RECURSIVE_VIRTUAL_BASE,
                    resolver);
        } catch (NoMergeBaseException ex) {
            resolver.close();
            throw new DiffComputationException(
                    DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED,
                    "Recursive virtual merge-base synthesis failed (" + ex.getReason() + ")",
                    ex);
        } catch (RuntimeException | IOException ex) {
            resolver.close();
            throw ex;
        }
    }

    private BoundedScanResult scanRawDiffEntriesBounded(
            ObjectReader reader,
            RevTree mergeBaseTree,
            RevTree headTree,
            DiffLimits limits,
            BooleanSupplier cancel,
            Instant deadline) throws IOException {
        if (mergeBaseTree.getId().equals(headTree.getId())) {
            return new BoundedScanResult(List.of(), false);
        }
        int maxRawEntries = limits.maxRawDiffEntries();
        List<DiffEntry> entries = new ArrayList<>();
        boolean overflowed = false;
        MutableObjectId idBuf = new MutableObjectId();

        try (TreeWalk treeWalk = new TreeWalk(reader)) {
            treeWalk.setRecursive(true);
            treeWalk.addTree(mergeBaseTree);
            treeWalk.addTree(headTree);
            treeWalk.setFilter(TreeFilter.ANY_DIFF);

            int seen = 0;
            while (treeWalk.next()) {
                if ((seen++ & (TREE_WALK_CHECK_INTERVAL - 1)) == 0) {
                    checkActive(cancel, deadline);
                }
                if (entries.size() >= maxRawEntries) {
                    overflowed = true;
                    break;
                }
                BoundedDiffEntry entry = buildRawEntry(treeWalk, idBuf);
                if (entry != null) {
                    entries.add(entry);
                }
            }
        }
        return new BoundedScanResult(entries, overflowed);
    }

    private static BoundedDiffEntry buildRawEntry(TreeWalk treeWalk, MutableObjectId idBuf) {
        treeWalk.getObjectId(idBuf, 0);
        AbbreviatedObjectId oldId = AbbreviatedObjectId.fromObjectId(idBuf);
        treeWalk.getObjectId(idBuf, 1);
        AbbreviatedObjectId newId = AbbreviatedObjectId.fromObjectId(idBuf);

        FileMode oldMode = treeWalk.getFileMode(0);
        FileMode newMode = treeWalk.getFileMode(1);
        String path = treeWalk.getPathString();

        if (FileMode.MISSING.equals(oldMode)) {
            return new BoundedDiffEntry(DiffEntry.DEV_NULL, path, oldMode, newMode, ChangeType.ADD, oldId, newId);
        }
        if (FileMode.MISSING.equals(newMode)) {
            return new BoundedDiffEntry(path, DiffEntry.DEV_NULL, oldMode, newMode, ChangeType.DELETE, oldId, newId);
        }
        if (!oldId.equals(newId) || !Objects.equals(oldMode, newMode)) {
            return new BoundedDiffEntry(path, path, oldMode, newMode, ChangeType.MODIFY, oldId, newId);
        }
        return null;
    }

    private FileDiffOutcome processEntry(
            int fileIndex,
            DiffEntry entry,
            ObjectReader reader,
            DiffLimits limits,
            long remainingTotalPatchBudget) throws IOException {
        String rawOldPath = DiffEntry.DEV_NULL.equals(entry.getOldPath())
                ? null : normalizeSafePath(entry.getOldPath());
        String rawNewPath = DiffEntry.DEV_NULL.equals(entry.getNewPath())
                ? null : normalizeSafePath(entry.getNewPath());
        String filePath = rawNewPath != null ? rawNewPath : rawOldPath;
        String previousPath = (entry.getChangeType() == ChangeType.RENAME
                || entry.getChangeType() == ChangeType.COPY) ? rawOldPath : null;

        FileMode oldMode = entry.getOldMode();
        FileMode newMode = entry.getNewMode();
        String oldModeStr = formatMode(oldMode);
        String newModeStr = formatMode(newMode);
        String oldBlobSha = toNullableBlobSha(oldMode, entry.getOldId().toObjectId());
        String newBlobSha = toNullableBlobSha(newMode, entry.getNewId().toObjectId());
        Integer renameScore = (entry.getChangeType() == ChangeType.RENAME
                || entry.getChangeType() == ChangeType.COPY) ? entry.getScore() : null;
        String detectedLanguage = detectLanguageName(filePath);

        // 1. Handle file-mode type transitions (including regular-file <-> symlink via TYPE_MASK)
        //    and special non-regular entries (submodules, symlinks, trees) explicitly.
        boolean typeChanged = hasModeTypeChanged(oldMode, newMode);
        String specialReason = detectSpecialUnsupportedReason(oldMode, newMode);
        if (typeChanged || specialReason != null) {
            DiffFileChangeType changeType = typeChanged
                    ? DiffFileChangeType.TYPE_CHANGED
                    : DiffFileChangeType.UNSUPPORTED;
            return new FileDiffOutcome(
                    new DiffFileChange(
                            fileIndex, filePath, previousPath, changeType, detectedLanguage,
                            oldModeStr, newModeStr, oldBlobSha, newBlobSha, renameScore,
                            false, true, specialReason, 0, 0, 0, false, List.of()),
                    false,
                    null);
        }

        // 2. Pure mode change without content modification (e.g., 100644 <-> 100755)
        if (entry.getChangeType() == ChangeType.MODIFY
                && Objects.equals(oldBlobSha, newBlobSha)
                && !Objects.equals(oldMode, newMode)) {
            return new FileDiffOutcome(
                    new DiffFileChange(
                            fileIndex, filePath, null, DiffFileChangeType.MODE_CHANGED, detectedLanguage,
                            oldModeStr, newModeStr, oldBlobSha, newBlobSha, null,
                            false, false, null, 0, 0, 0, false, List.of()),
                    false,
                    null);
        }

        ObjectLoader oldLoader = openBlobLoader(reader, oldMode, oldBlobSha);
        ObjectLoader newLoader = openBlobLoader(reader, newMode, newBlobSha);

        // Validate object types are blobs
        if ((oldLoader != null && oldLoader.getType() != Constants.OBJ_BLOB)
                || (newLoader != null && newLoader.getType() != Constants.OBJ_BLOB)) {
            return new FileDiffOutcome(
                    new DiffFileChange(
                            fileIndex, filePath, previousPath, DiffFileChangeType.UNSUPPORTED, detectedLanguage,
                            oldModeStr, newModeStr, oldBlobSha, newBlobSha, renameScore,
                            false, true, "NON_BLOB_OBJECT", 0, 0, 0, false, List.of()),
                    false,
                    null);
        }

        // 3. Binary detection via bounded 8 KiB prefix streaming
        boolean binary = isBinaryPrefix(oldLoader) || isBinaryPrefix(newLoader);
        if (binary) {
            DiffFileChangeType changeType = switch (entry.getChangeType()) {
                case RENAME -> DiffFileChangeType.RENAMED;
                case COPY -> DiffFileChangeType.COPIED;
                default -> DiffFileChangeType.BINARY;
            };
            return new FileDiffOutcome(
                    new DiffFileChange(
                            fileIndex, filePath, previousPath, changeType, detectedLanguage,
                            oldModeStr, newModeStr, oldBlobSha, newBlobSha, renameScore,
                            true, false, null, 0, 0, 0, false, List.of()),
                    false,
                    null);
        }

        // 4. Reject oversized text blobs before full allocation
        if ((oldLoader != null && oldLoader.getSize() > limits.maxBlobBytesForDiff())
                || (newLoader != null && newLoader.getSize() > limits.maxBlobBytesForDiff())) {
            return new FileDiffOutcome(
                    new DiffFileChange(
                            fileIndex, filePath, previousPath, DiffFileChangeType.UNSUPPORTED, detectedLanguage,
                            oldModeStr, newModeStr, oldBlobSha, newBlobSha, renameScore,
                            false, true, "OVERSIZED_BLOB", 0, 0, 0, true, List.of()),
                    true,
                    "OVERSIZED_BLOB");
        }

        RawText oldText = oldLoader == null
                ? RawText.EMPTY_TEXT
                : new RawText(oldLoader.getBytes(limits.maxBlobBytesForDiff()));
        RawText newText = newLoader == null
                ? RawText.EMPTY_TEXT
                : new RawText(newLoader.getBytes(limits.maxBlobBytesForDiff()));

        EditList edits = DiffAlgorithm.getAlgorithm(SupportedAlgorithm.HISTOGRAM)
                .diff(RawTextComparator.DEFAULT, oldText, newText);

        HunkExtractionResult hunkResult = extractBoundedHunks(
                filePath, oldText, newText, edits, limits, remainingTotalPatchBudget);

        DiffFileChangeType changeType = switch (entry.getChangeType()) {
            case ADD -> DiffFileChangeType.ADDED;
            case DELETE -> DiffFileChangeType.DELETED;
            case RENAME -> DiffFileChangeType.RENAMED;
            case COPY -> DiffFileChangeType.COPIED;
            case MODIFY -> DiffFileChangeType.MODIFIED;
        };

        return new FileDiffOutcome(
                new DiffFileChange(
                        fileIndex,
                        filePath,
                        previousPath,
                        changeType,
                        detectedLanguage,
                        oldModeStr,
                        newModeStr,
                        oldBlobSha,
                        newBlobSha,
                        renameScore,
                        false,
                        false,
                        null,
                        hunkResult.additions(),
                        hunkResult.deletions(),
                        hunkResult.totalPatchBytes(),
                        hunkResult.hunksTruncated(),
                        hunkResult.hunks()),
                hunkResult.hunksTruncated(),
                hunkResult.truncationReason());
    }

    private static HunkExtractionResult extractBoundedHunks(
            String filePath,
            RawText oldText,
            RawText newText,
            EditList edits,
            DiffLimits limits,
            long remainingTotalPatchBudget) {
        int totalAdditions = 0;
        int totalDeletions = 0;
        List<Edit> nonEmptyEdits = new ArrayList<>();
        for (Edit edit : edits) {
            if (edit.getType() != Edit.Type.EMPTY) {
                nonEmptyEdits.add(edit);
                totalDeletions += edit.getLengthA();
                totalAdditions += edit.getLengthB();
            }
        }
        if (nonEmptyEdits.isEmpty()) {
            return new HunkExtractionResult(List.of(), totalAdditions, totalDeletions, 0, false, null);
        }

        boolean oldMissingEof = oldText.size() > 0 && oldText.isMissingNewlineAtEnd();
        boolean newMissingEof = newText.size() > 0 && newText.isMissingNewlineAtEnd();

        List<DiffHunk> hunks = new ArrayList<>();
        boolean truncated = false;
        String truncationReason = null;
        int filePatchBytes = 0;
        int context = limits.contextLines();

        int idx = 0;
        int hunkIndex = 0;
        while (idx < nonEmptyEdits.size()) {
            if (hunkIndex >= limits.maxHunksPerFile()) {
                truncated = true;
                truncationReason = firstNonNull(truncationReason, "MAX_HUNKS_PER_FILE");
                break;
            }
            if (filePatchBytes >= limits.maxPerFilePatchBytes()) {
                truncated = true;
                truncationReason = firstNonNull(truncationReason, "MAX_FILE_PATCH_BYTES");
                break;
            }
            if (filePatchBytes >= remainingTotalPatchBudget) {
                truncated = true;
                truncationReason = firstNonNull(truncationReason, "MAX_TOTAL_DIFF_BYTES");
                break;
            }

            int groupStart = idx;
            int groupEnd = idx;
            while (groupEnd + 1 < nonEmptyEdits.size()) {
                Edit curr = nonEmptyEdits.get(groupEnd);
                Edit next = nonEmptyEdits.get(groupEnd + 1);
                boolean closeInOld = (next.getBeginA() - curr.getEndA()) <= (2 * context);
                boolean closeInNew = (next.getBeginB() - curr.getEndB()) <= (2 * context);
                if (!closeInOld && !closeInNew) {
                    break;
                }
                groupEnd++;
            }

            Edit first = nonEmptyEdits.get(groupStart);
            Edit last = nonEmptyEdits.get(groupEnd);

            int ctxStartA = Math.max(0, first.getBeginA() - context);
            int ctxEndA = Math.min(oldText.size(), last.getEndA() + context);
            int ctxStartB = Math.max(0, first.getBeginB() - context);
            int ctxEndB = Math.min(newText.size(), last.getEndB() + context);

            int oldLineCount = ctxEndA - ctxStartA;
            int oldStartLine = oldLineCount == 0 ? ctxStartA : ctxStartA + 1;
            int newLineCount = ctxEndB - ctxStartB;
            int newStartLine = newLineCount == 0 ? ctxStartB : ctxStartB + 1;

            String hunkHeader = String.format("@@ -%d,%d +%d,%d @@",
                    oldStartLine, oldLineCount, newStartLine, newLineCount);

            HunkBodyResult bodyResult = renderHunkBody(
                    nonEmptyEdits, groupStart, groupEnd,
                    oldText, newText,
                    ctxStartA, ctxEndA, ctxStartB, ctxEndB,
                    oldMissingEof, newMissingEof,
                    limits,
                    Math.min(
                            limits.maxPerFilePatchBytes() - filePatchBytes,
                            (int) Math.min(Integer.MAX_VALUE, remainingTotalPatchBudget - filePatchBytes)));

            if (bodyResult.truncated()) {
                truncated = true;
                truncationReason = firstNonNull(truncationReason, bodyResult.truncationReason());
            }

            String patchExcerpt = bodyResult.excerpt();
            int patchBytes = patchExcerpt.getBytes(StandardCharsets.UTF_8).length;
            filePatchBytes += patchBytes;

            String hunkKey = sha256Hex(filePath + ":" + oldStartLine + ":" + oldLineCount
                    + ":" + newStartLine + ":" + newLineCount + ":" + patchExcerpt);

            hunks.add(new DiffHunk(
                    hunkIndex++,
                    hunkKey,
                    oldStartLine,
                    oldLineCount,
                    newStartLine,
                    newLineCount,
                    hunkHeader,
                    patchExcerpt,
                    patchBytes,
                    bodyResult.oldEofNotice(),
                    bodyResult.newEofNotice(),
                    bodyResult.truncated(),
                    bodyResult.truncationReason()));

            idx = groupEnd + 1;
        }

        return new HunkExtractionResult(
                hunks, totalAdditions, totalDeletions, filePatchBytes, truncated, truncationReason);
    }

    private static HunkBodyResult renderHunkBody(
            List<Edit> edits,
            int groupStart,
            int groupEnd,
            RawText oldText,
            RawText newText,
            int ctxStartA,
            int ctxEndA,
            int ctxStartB,
            int ctxEndB,
            boolean oldMissingEof,
            boolean newMissingEof,
            DiffLimits limits,
            int maxPatchBytesForThisHunk) {
        HunkBudgetState state = new HunkBudgetState(limits.maxLinesPerHunk(), maxPatchBytesForThisHunk);
        int curA = ctxStartA;
        int curB = ctxStartB;

        for (int e = groupStart; e <= groupEnd; e++) {
            Edit edit = edits.get(e);
            while (curA < edit.getBeginA() && curB < edit.getBeginB()) {
                boolean oldEofHere = oldMissingEof && curA == oldText.size() - 1;
                boolean newEofHere = newMissingEof && curB == newText.size() - 1;
                if (!appendDiffLineWithOptionalEof(
                        state, " " + cleanDisplayLine(oldText.getString(curA)), oldEofHere || newEofHere,
                        oldEofHere, newEofHere)) {
                    return state.toResult(true);
                }
                curA++;
                curB++;
            }

            for (int delIdx = edit.getBeginA(); delIdx < edit.getEndA(); delIdx++) {
                boolean oldEofHere = oldMissingEof && delIdx == oldText.size() - 1;
                if (!appendDiffLineWithOptionalEof(
                        state, "-" + cleanDisplayLine(oldText.getString(delIdx)), oldEofHere,
                        oldEofHere, false)) {
                    return state.toResult(true);
                }
            }

            for (int addIdx = edit.getBeginB(); addIdx < edit.getEndB(); addIdx++) {
                boolean newEofHere = newMissingEof && addIdx == newText.size() - 1;
                if (!appendDiffLineWithOptionalEof(
                        state, "+" + cleanDisplayLine(newText.getString(addIdx)), newEofHere,
                        false, newEofHere)) {
                    return state.toResult(true);
                }
            }

            curA = edit.getEndA();
            curB = edit.getEndB();
        }

        while (curA < ctxEndA && curB < ctxEndB) {
            boolean oldEofHere = oldMissingEof && curA == oldText.size() - 1;
            boolean newEofHere = newMissingEof && curB == newText.size() - 1;
            if (!appendDiffLineWithOptionalEof(
                    state, " " + cleanDisplayLine(oldText.getString(curA)), oldEofHere || newEofHere,
                    oldEofHere, newEofHere)) {
                return state.toResult(true);
            }
            curA++;
            curB++;
        }

        return state.toResult(false);
    }

    private static boolean appendDiffLineWithOptionalEof(
            HunkBudgetState state,
            String line,
            boolean emitEofMarker,
            boolean oldEofReached,
            boolean newEofReached) {
        if (!state.tryAppendLine(line)) {
            return false;
        }
        if (emitEofMarker) {
            if (oldEofReached) {
                state.oldEofNotice = true;
            }
            if (newEofReached) {
                state.newEofNotice = true;
            }
            if (!state.tryAppendLine(NO_EOF_NEWLINE_MARKER)) {
                return false;
            }
        }
        return true;
    }

    private static int byteLengthWithNewline(String line, boolean prependNewline) {
        int raw = line.equals(NO_EOF_NEWLINE_MARKER)
                ? NO_EOF_NEWLINE_MARKER_BYTES
                : line.getBytes(StandardCharsets.UTF_8).length;
        return raw + (prependNewline ? 1 : 0);
    }

    private static String cleanDisplayLine(String line) {
        if (line != null && !line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
            return line.substring(0, line.length() - 1);
        }
        return line == null ? "" : line;
    }

    private static boolean hasModeTypeChanged(FileMode oldMode, FileMode newMode) {
        if (FileMode.MISSING.equals(oldMode) || FileMode.MISSING.equals(newMode)) {
            return false;
        }
        return (oldMode.getBits() & FileMode.TYPE_MASK) != (newMode.getBits() & FileMode.TYPE_MASK);
    }

    private static String detectSpecialUnsupportedReason(FileMode oldMode, FileMode newMode) {
        if (FileMode.GITLINK.equals(oldMode) || FileMode.GITLINK.equals(newMode)) {
            return "SUBMODULE_ENTRY";
        }
        if (FileMode.SYMLINK.equals(oldMode) || FileMode.SYMLINK.equals(newMode)) {
            return "SYMLINK_ENTRY";
        }
        if (FileMode.TREE.equals(oldMode) || FileMode.TREE.equals(newMode)) {
            return "TREE_ENTRY";
        }
        return null;
    }

    private static ObjectLoader openBlobLoader(
            ObjectReader reader,
            FileMode mode,
            String blobSha) throws IOException {
        if (blobSha == null || FileMode.MISSING.equals(mode)) {
            return null;
        }
        return reader.open(ObjectId.fromString(blobSha));
    }

    private static boolean isBinaryPrefix(ObjectLoader loader) throws IOException {
        if (loader == null) {
            return false;
        }
        byte[] buf = new byte[BINARY_SNIFF_BYTES];
        int totalRead = 0;
        try (InputStream in = loader.openStream()) {
            while (totalRead < buf.length) {
                int n = in.read(buf, totalRead, buf.length - totalRead);
                if (n < 0) {
                    break;
                }
                totalRead += n;
            }
        }
        return totalRead > 0 && RawText.isBinary(buf, totalRead, false);
    }

    private static String toNullableBlobSha(FileMode mode, ObjectId id) {
        if (FileMode.MISSING.equals(mode) || id == null || ObjectId.zeroId().equals(id)) {
            return null;
        }
        return id.name();
    }

    private static String formatMode(FileMode mode) {
        if (mode == null || FileMode.MISSING.equals(mode)) {
            return null;
        }
        return Integer.toOctalString(mode.getBits());
    }

    private String detectLanguageName(String filePath) {
        int slash = filePath.lastIndexOf('/');
        String fileName = slash >= 0 ? filePath.substring(slash + 1) : filePath;
        var detection = languageDetector.detect(filePath, fileName);
        return detection.language().name();
    }

    private static String canonicalPath(DiffEntry entry) {
        String p = !DiffEntry.DEV_NULL.equals(entry.getNewPath()) ? entry.getNewPath() : entry.getOldPath();
        return p == null ? "" : p;
    }

    private static String normalizeSafePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            throw new DiffComputationException(
                    DiffFailureKind.CORRUPT_OBJECT, "Empty path in Git diff entry");
        }
        String normalized = rawPath.replace('\\', '/');
        if (normalized.indexOf('\0') >= 0 || normalized.startsWith("/")) {
            throw new DiffComputationException(
                    DiffFailureKind.CORRUPT_OBJECT, "Unsafe path in Git diff entry");
        }
        String[] segments = normalized.split("/");
        for (String segment : segments) {
            if ("..".equals(segment)) {
                throw new DiffComputationException(
                        DiffFailureKind.CORRUPT_OBJECT, "Path traversal segment in Git diff entry");
            }
        }
        return normalized;
    }

    private static void checkActive(BooleanSupplier cancel, Instant deadline) {
        if (cancel.getAsBoolean()) {
            throw new DiffComputationException(
                    DiffFailureKind.CANCELLED, "Diff computation cancelled due to lost ownership");
        }
        if (Instant.now().isAfter(deadline)) {
            throw new DiffComputationException(
                    DiffFailureKind.TIMEOUT, "Diff computation exceeded maximum processing duration");
        }
    }

    private static DiffComputationException buildInterruptException(
            BooleanSupplier cancel,
            Instant deadline,
            CanceledException cause) {
        if (cancel.getAsBoolean()) {
            return new DiffComputationException(
                    DiffFailureKind.CANCELLED, "Diff computation cancelled", cause);
        }
        if (Instant.now().isAfter(deadline)) {
            return new DiffComputationException(
                    DiffFailureKind.TIMEOUT, "Diff computation timed out", cause);
        }
        return new DiffComputationException(
                DiffFailureKind.CANCELLED, "Diff computation interrupted", cause);
    }

    private static String firstNonNull(String existing, String candidate) {
        return existing != null ? existing : candidate;
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static final class BoundedDiffEntry extends DiffEntry {
        private BoundedDiffEntry(
                String oldPath,
                String newPath,
                FileMode oldMode,
                FileMode newMode,
                ChangeType changeType,
                AbbreviatedObjectId oldId,
                AbbreviatedObjectId newId) {
            this.oldPath = oldPath;
            this.newPath = newPath;
            this.oldMode = oldMode;
            this.newMode = newMode;
            this.changeType = changeType;
            this.oldId = oldId;
            this.newId = newId;
        }
    }

    private static final class BoundedRecursiveMergeBaseResolver extends RecursiveMerger implements AutoCloseable {

        private final BooleanSupplier cancel;
        private final Instant deadline;
        private final int maxRecursiveMergeSteps;
        private int recursiveMergeSteps;
        private final List<String> ancestorContentConflicts = new ArrayList<>();

        private BoundedRecursiveMergeBaseResolver(
                Repository db,
                ProgressMonitor monitor,
                BooleanSupplier cancel,
                Instant deadline,
                int maxRecursiveMergeSteps) {
            super(db, true);
            setProgressMonitor(monitor);
            this.cancel = cancel;
            this.deadline = deadline;
            this.maxRecursiveMergeSteps = maxRecursiveMergeSteps;
        }

        private RevCommit resolveVirtualBase(ObjectId baseCommitId, ObjectId headCommitId) throws IOException {
            RevCommit base = walk.parseCommit(baseCommitId);
            RevCommit head = walk.parseCommit(headCommitId);
            return getBaseCommit(base, head);
        }

        private RevTree parseVirtualTree(ObjectId treeId) throws IOException {
            return walk.parseTree(treeId);
        }

        private ObjectReader virtualReader() {
            return reader;
        }

        private List<String> ancestorContentConflicts() {
            return ancestorContentConflicts;
        }

        @Override
        protected boolean mergeTrees(
                AbstractTreeIterator baseTree,
                RevTree headTree,
                RevTree mergeTree,
                boolean ignoreConflicts) throws IOException {
            checkActive(cancel, deadline);
            if (++recursiveMergeSteps > maxRecursiveMergeSteps) {
                throw new DiffComputationException(
                        DiffFailureKind.CRISS_CROSS_MERGE_BASE_FAILED,
                        "Exceeded recursive merge-base synthesis step limit");
            }
            // Do not accept conflict-marker blobs inside a virtual merge base: pass ignoreConflicts = false
            // so conflicting common ancestors fail explicitly instead of producing bogus diff hunks.
            boolean ok = super.mergeTrees(baseTree, headTree, mergeTree, false);
            if (!unmergedPaths.isEmpty()) {
                ancestorContentConflicts.addAll(unmergedPaths);
            }
            if (mergeResults != null) {
                for (var resultEntry : mergeResults.entrySet()) {
                    if (resultEntry.getValue() != null && resultEntry.getValue().containsConflicts()) {
                        ancestorContentConflicts.add(resultEntry.getKey());
                    }
                }
            }
            return ok;
        }

        @Override
        public void close() {
            try {
                walk.close();
            } finally {
                try {
                    reader.close();
                } finally {
                    getObjectInserter().close();
                }
            }
        }
    }

    private static final class HunkBudgetState {
        private final StringBuilder sb = new StringBuilder();
        private final int maxLines;
        private final int maxBytes;
        private int lines;
        private int bytes;
        private String truncationReason;
        private boolean oldEofNotice;
        private boolean newEofNotice;

        private HunkBudgetState(int maxLines, int maxBytes) {
            this.maxLines = maxLines;
            this.maxBytes = maxBytes;
        }

        private boolean tryAppendLine(String line) {
            int nextBytes = bytes + byteLengthWithNewline(line, sb.length() > 0);
            if (lines >= maxLines) {
                truncationReason = "MAX_LINES_PER_HUNK";
                return false;
            }
            if (nextBytes > maxBytes) {
                truncationReason = "MAX_PATCH_BYTES";
                return false;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line);
            bytes = nextBytes;
            lines++;
            return true;
        }

        private HunkBodyResult toResult(boolean truncated) {
            return new HunkBodyResult(
                    sb.toString(),
                    truncated,
                    truncated ? truncationReason : null,
                    oldEofNotice,
                    newEofNotice);
        }
    }

    private record MergeBaseResolution(
            String mergeBaseSha,
            RevTree tree,
            int count,
            MergeBaseStrategy strategy,
            BoundedRecursiveMergeBaseResolver virtualResolver) {

        private ObjectReader virtualBaseReader() {
            return virtualResolver != null ? virtualResolver.virtualReader() : null;
        }
    }

    private record BoundedScanResult(List<DiffEntry> entries, boolean overflowed) {
    }

    private record FileDiffOutcome(DiffFileChange fileChange, boolean truncated, String truncationReason) {
    }

    private record HunkExtractionResult(
            List<DiffHunk> hunks,
            int additions,
            int deletions,
            int totalPatchBytes,
            boolean hunksTruncated,
            String truncationReason) {
    }

    private record HunkBodyResult(
            String excerpt,
            boolean truncated,
            String truncationReason,
            boolean oldEofNotice,
            boolean newEofNotice) {
    }

    private static final class DeadlineProgressMonitor implements ProgressMonitor {
        private final BooleanSupplier cancel;
        private final Instant deadline;

        private DeadlineProgressMonitor(BooleanSupplier cancel, Instant deadline) {
            this.cancel = cancel;
            this.deadline = deadline;
        }

        @Override
        public void start(int totalTasks) {
        }

        @Override
        public void beginTask(String title, int totalWork) {
        }

        @Override
        public void update(int completed) {
        }

        @Override
        public void endTask() {
        }

        @Override
        public boolean isCancelled() {
            return cancel.getAsBoolean() || Instant.now().isAfter(deadline);
        }

        @Override
        public void showDuration(boolean enabled) {
        }
    }
}
