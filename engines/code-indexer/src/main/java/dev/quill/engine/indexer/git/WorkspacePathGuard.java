package dev.quill.engine.indexer.git;

import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/**
 * Enforces strict filesystem containment within the configured workspace root
 * and provides safe, symlink-aware recursive deletion.
 */
public class WorkspacePathGuard {

    private final Path normalizedRoot;

    public WorkspacePathGuard(Path workspaceRoot) {
        Objects.requireNonNull(workspaceRoot, "workspaceRoot must not be null");
        this.normalizedRoot = workspaceRoot.toAbsolutePath().normalize();
    }

    public Path getNormalizedRoot() {
        return normalizedRoot;
    }

    public Path resolveContainedPath(String... segments) {
        Path candidate = normalizedRoot;
        for (String segment : segments) {
            if (segment == null || segment.isBlank() || segment.contains("..")
                    || segment.contains("/") || segment.contains("\\")) {
                throw new RepositoryIngestionException(
                        FailureKind.PATH_SECURITY_VIOLATION,
                        "Unsafe workspace path segment");
            }
            candidate = candidate.resolve(segment).normalize();
        }
        assertStrictlyInsideRoot(candidate);
        return candidate;
    }

    public void assertStrictlyInsideRoot(Path target) {
        Path normalizedTarget = target.toAbsolutePath().normalize();
        if (normalizedTarget.equals(normalizedRoot) || !normalizedTarget.startsWith(normalizedRoot)) {
            throw new RepositoryIngestionException(
                    FailureKind.PATH_SECURITY_VIOLATION,
                    "Target path escapes managed workspace root");
        }
    }

    public void deleteRecursivelyWithinRoot(Path target) throws IOException {
        assertStrictlyInsideRoot(target);
        Path normalizedTarget = target.toAbsolutePath().normalize();
        if (!Files.exists(normalizedTarget) && !Files.isSymbolicLink(normalizedTarget)) {
            return;
        }
        if (Files.isSymbolicLink(normalizedTarget)) {
            Files.deleteIfExists(normalizedTarget);
            return;
        }
        Files.walkFileTree(normalizedTarget, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                assertStrictlyInsideRoot(dir);
                if (Files.isSymbolicLink(dir)) {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                assertStrictlyInsideRoot(file);
                clearReadOnlyIfNeeded(file);
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                assertStrictlyInsideRoot(dir);
                clearReadOnlyIfNeeded(dir);
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void clearReadOnlyIfNeeded(Path path) {
        try {
            var dos = Files.getFileAttributeView(path, java.nio.file.attribute.DosFileAttributeView.class);
            if (dos != null) {
                dos.setReadOnly(false);
            }
        } catch (IOException ignored) {
            // Best-effort for Windows read-only .git pack files
        }
    }
}
