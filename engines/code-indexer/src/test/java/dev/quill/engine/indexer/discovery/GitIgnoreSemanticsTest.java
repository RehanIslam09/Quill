package dev.quill.engine.indexer.discovery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies .gitignore semantics including wildcards, negation, nested .gitignore files,
 * directory exclusions, explicit re-inclusion, root-anchored vs nested patterns, and comments.
 */
class GitIgnoreSemanticsTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldHonorWildcardsNegationNestedGitIgnoreRootAnchorsAndComments() throws Exception {
        Path repo = tempDir.resolve("gitignore-repo");
        Files.createDirectories(repo);

        Files.writeString(repo.resolve(".gitignore"), """
                # Comment line

                *.log
                !important.log
                temp-*.txt
                **/*.tmp
                logs/
                dir/*
                !dir/keep.txt
                /root-only.txt
                a/**/b.txt
                *.CASE
                """);

        Files.writeString(repo.resolve("debug.log"), "ignored");
        Files.writeString(repo.resolve("important.log"), "re-included");
        Files.writeString(repo.resolve("temp-123.txt"), "ignored");
        Files.writeString(repo.resolve("root-only.txt"), "ignored at root");
        Files.writeString(repo.resolve("logs-keep.txt"), "not a directory match");
        Files.writeString(repo.resolve("upper.CASE"), "case sensitive match");
        Files.writeString(repo.resolve("lower.case"), "not matched by *.CASE");

        Files.createDirectories(repo.resolve("logs"));
        Files.writeString(repo.resolve("logs/app.txt"), "pruned dir");

        Files.createDirectories(repo.resolve("dir"));
        Files.writeString(repo.resolve("dir/drop.txt"), "ignored");
        Files.writeString(repo.resolve("dir/keep.txt"), "re-included in dir");

        Files.createDirectories(repo.resolve("sub/nested"));
        Files.writeString(repo.resolve("sub/root-only.txt"), "not at root, kept");
        Files.writeString(repo.resolve("sub/nested/cache.tmp"), "globstar tmp ignored");

        Files.createDirectories(repo.resolve("a/x/y"));
        Files.writeString(repo.resolve("a/x/y/b.txt"), "nested globstar ignored");

        // Nested .gitignore
        Files.createDirectories(repo.resolve("module"));
        Files.writeString(repo.resolve("module/.gitignore"), """
                # Nested rules
                *.local
                !keep.local
                """);
        Files.writeString(repo.resolve("module/secret.local"), "ignored by nested");
        Files.writeString(repo.resolve("module/keep.local"), "re-included by nested");
        Files.writeString(repo.resolve("root.local"), "not in module, kept");

        var scanner = new RepositoryFileScanner();
        RepositoryInventory inv = scanner.scan(UUID.randomUUID(), "e".repeat(40), repo);

        assertExcluded(inv, "debug.log", ExclusionReason.GIT_IGNORED);
        assertIndexable(inv, "important.log");
        assertExcluded(inv, "temp-123.txt", ExclusionReason.GIT_IGNORED);
        assertExcluded(inv, "root-only.txt", ExclusionReason.GIT_IGNORED);
        assertIndexable(inv, "logs-keep.txt");
        assertExcluded(inv, "upper.CASE", ExclusionReason.GIT_IGNORED);
        assertIndexable(inv, "lower.case");

        assertExcluded(inv, "dir/drop.txt", ExclusionReason.GIT_IGNORED);
        assertIndexable(inv, "dir/keep.txt");
        assertIndexable(inv, "sub/root-only.txt");
        assertExcluded(inv, "sub/nested/cache.tmp", ExclusionReason.GIT_IGNORED);
        assertExcluded(inv, "a/x/y/b.txt", ExclusionReason.GIT_IGNORED);

        assertExcluded(inv, "module/secret.local", ExclusionReason.GIT_IGNORED);
        assertIndexable(inv, "module/keep.local");
        assertIndexable(inv, "root.local");
    }

    private static void assertIndexable(RepositoryInventory inv, String path) {
        DiscoveredFile file = find(inv, path);
        assertEquals(IndexabilityStatus.INDEXABLE, file.indexabilityStatus(), "Expected INDEXABLE: " + path);
    }

    private static void assertExcluded(RepositoryInventory inv, String path, ExclusionReason reason) {
        DiscoveredFile file = find(inv, path);
        assertEquals(IndexabilityStatus.EXCLUDED, file.indexabilityStatus(), "Expected EXCLUDED: " + path);
        assertEquals(reason, file.exclusionReason(), "Unexpected reason for: " + path);
    }

    private static DiscoveredFile find(RepositoryInventory inv, String path) {
        return inv.files().stream()
                .filter(f -> f.relativePath().equals(path))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing path in inventory: " + path));
    }
}
