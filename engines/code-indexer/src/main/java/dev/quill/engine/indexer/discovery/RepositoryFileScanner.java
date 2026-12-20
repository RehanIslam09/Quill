package dev.quill.engine.indexer.discovery;

import dev.quill.engine.indexer.discovery.FileExclusionPolicy.ExclusionDecision;
import dev.quill.engine.indexer.discovery.FileLanguageDetector.DetectionResult;
import dev.quill.engine.indexer.git.WorkspacePathGuard;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Deterministic, security-hardened repository file scanner.
 * Never follows symbolic links, skips .git internals, avoids hashing excluded files,
 * and emits repository-relative paths sorted lexicographically.
 */
public class RepositoryFileScanner {

    private final FileLanguageDetector languageDetector;
    private final FileContentHasher contentHasher;
    private final FileExclusionConfig exclusionConfig;

    public RepositoryFileScanner() {
        this(new FileLanguageDetector(), new FileContentHasher(), FileExclusionConfig.defaults());
    }

    public RepositoryFileScanner(
            FileLanguageDetector languageDetector,
            FileContentHasher contentHasher,
            FileExclusionConfig exclusionConfig) {
        this.languageDetector = Objects.requireNonNull(languageDetector, "languageDetector must not be null");
        this.contentHasher = Objects.requireNonNull(contentHasher, "contentHasher must not be null");
        this.exclusionConfig = Objects.requireNonNull(exclusionConfig, "exclusionConfig must not be null");
    }

    public RepositoryInventory scan(UUID repositoryId, String commitSha, Path workspaceDirectory) throws IOException {
        Objects.requireNonNull(repositoryId, "repositoryId must not be null");
        Objects.requireNonNull(workspaceDirectory, "workspaceDirectory must not be null");

        long startNanos = System.nanoTime();
        Path normalizedRoot = workspaceDirectory.toAbsolutePath().normalize();
        var pathGuard = new WorkspacePathGuard(normalizedRoot);
        var exclusionPolicy = new FileExclusionPolicy(exclusionConfig, normalizedRoot);

        List<DiscoveredFile> discovered = new ArrayList<>();

        if (Files.isDirectory(normalizedRoot)) {
            Files.walkFileTree(
                    normalizedRoot,
                    EnumSet.noneOf(FileVisitOption.class),
                    Integer.MAX_VALUE,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            if (dir.equals(normalizedRoot)) {
                                return FileVisitResult.CONTINUE;
                            }
                            pathGuard.assertStrictlyInsideRoot(dir);
                            if (Files.isSymbolicLink(dir)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            String relDir = toNormalizedRelative(normalizedRoot, dir);
                            if (exclusionPolicy.isExcludedDirectory(relDir)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            exclusionPolicy.registerDirectory(relDir, dir);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            pathGuard.assertStrictlyInsideRoot(file);
                            String relPath = toNormalizedRelative(normalizedRoot, file);
                            String fileName = file.getFileName().toString();

                            if (Files.isSymbolicLink(file) || attrs.isSymbolicLink()) {
                                discovered.add(new DiscoveredFile(
                                        relPath, fileName, "", FileLanguage.UNKNOWN, FileCategory.UNKNOWN,
                                        0L, null, 0, false, false, false, true,
                                        ExclusionReason.SYMLINK_OUTSIDE_WORKSPACE,
                                        IndexabilityStatus.EXCLUDED));
                                return FileVisitResult.CONTINUE;
                            }

                            if (!attrs.isRegularFile()) {
                                return FileVisitResult.CONTINUE;
                            }

                            DetectionResult detected = languageDetector.detect(relPath, fileName);
                            long size = attrs.size();
                            ExclusionDecision decision = exclusionPolicy.evaluateFile(
                                    relPath, fileName, detected.category(), size);

                            if (decision.excluded()) {
                                discovered.add(new DiscoveredFile(
                                        relPath, fileName, detected.extension(),
                                        detected.language(), detected.category(),
                                        size, null, 0,
                                        detected.category() == FileCategory.BINARY
                                                || detected.category() == FileCategory.ASSET,
                                        decision.generated(), decision.vendored(),
                                        true, decision.reason(), IndexabilityStatus.EXCLUDED));
                                return FileVisitResult.CONTINUE;
                            }

                            if (!Files.isReadable(file)) {
                                discovered.add(new DiscoveredFile(
                                        relPath, fileName, detected.extension(),
                                        detected.language(), detected.category(),
                                        size, null, 0, false,
                                        decision.generated(), decision.vendored(),
                                        true, ExclusionReason.UNREADABLE_FILE,
                                        IndexabilityStatus.SKIPPED_UNREADABLE));
                                return FileVisitResult.CONTINUE;
                            }

                            try {
                                var stats = contentHasher.hashFile(file, exclusionConfig.maxFileSizeBytes());
                                if (stats.sizeLimitExceeded()) {
                                    discovered.add(new DiscoveredFile(
                                            relPath, fileName, detected.extension(),
                                            detected.language(), detected.category(),
                                            stats.bytesRead(), null, 0, false,
                                            decision.generated(), decision.vendored(),
                                            true, ExclusionReason.OVERSIZED_FILE,
                                            IndexabilityStatus.EXCLUDED));
                                } else if (stats.bytesRead() != size) {
                                    discovered.add(new DiscoveredFile(
                                            relPath, fileName, detected.extension(),
                                            detected.language(), detected.category(),
                                            stats.bytesRead(), null, 0, false,
                                            decision.generated(), decision.vendored(),
                                            true, ExclusionReason.UNREADABLE_FILE,
                                            IndexabilityStatus.SKIPPED_UNREADABLE));
                                } else if (stats.binaryDetected()) {
                                    discovered.add(new DiscoveredFile(
                                            relPath, fileName, detected.extension(),
                                            FileLanguage.BINARY, FileCategory.BINARY,
                                            size, null, 0, true,
                                            decision.generated(), decision.vendored(),
                                            true, ExclusionReason.BINARY_FILE, IndexabilityStatus.EXCLUDED));
                                } else {
                                    discovered.add(new DiscoveredFile(
                                            relPath, fileName, detected.extension(),
                                            detected.language(), detected.category(),
                                            size, stats.sha256Hex(), stats.lineCount(), false,
                                            decision.generated(), decision.vendored(),
                                            false, ExclusionReason.NONE, IndexabilityStatus.INDEXABLE));
                                }
                            } catch (IOException ex) {
                                discovered.add(new DiscoveredFile(
                                        relPath, fileName, detected.extension(),
                                        detected.language(), detected.category(),
                                        size, null, 0, false,
                                        decision.generated(), decision.vendored(),
                                        true, ExclusionReason.UNREADABLE_FILE,
                                        IndexabilityStatus.SKIPPED_UNREADABLE));
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            if (!file.equals(normalizedRoot)) {
                                String relPath = toNormalizedRelative(normalizedRoot, file);
                                String fileName = file.getFileName() == null ? relPath : file.getFileName().toString();
                                discovered.add(new DiscoveredFile(
                                        relPath, fileName, "", FileLanguage.UNKNOWN, FileCategory.UNKNOWN,
                                        0L, null, 0, false, false, false, true,
                                        ExclusionReason.UNREADABLE_FILE,
                                        IndexabilityStatus.SKIPPED_UNREADABLE));
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        }

        discovered.sort(Comparator.comparing(DiscoveredFile::relativePath));
        int indexable = (int) discovered.stream()
                .filter(f -> f.indexabilityStatus() == IndexabilityStatus.INDEXABLE)
                .count();
        int excluded = discovered.size() - indexable;
        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;

        return new RepositoryInventory(
                repositoryId, commitSha, discovered, discovered.size(), indexable, excluded, durationMs);
    }

    private static String toNormalizedRelative(Path root, Path target) {
        return root.relativize(target).toString().replace('\\', '/');
    }
}
