package dev.quill.engine.indexer.discovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepositoryFileScannerTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldHandleEmptyRepository() throws Exception {
        Path repo = tempDir.resolve("empty-repo");
        Files.createDirectories(repo);
        var scanner = new RepositoryFileScanner();

        RepositoryInventory inv = scanner.scan(UUID.randomUUID(), "a".repeat(40), repo);
        assertEquals(0, inv.totalDiscovered());
        assertEquals(0, inv.indexableCount());
        assertEquals(0, inv.excludedCount());
    }

    @Test
    void shouldScanClassifyExcludeAndHashDeterministically() throws Exception {
        Path repo = tempDir.resolve("mixed-repo");
        Files.createDirectories(repo.resolve(".git/objects"));
        Files.writeString(repo.resolve(".git/HEAD"), "ref: refs/heads/main\n");
        Files.writeString(repo.resolve(".gitignore"), "*.log\nignored-dir/\n");
        Files.createDirectories(repo.resolve("ignored-dir"));
        Files.writeString(repo.resolve("ignored-dir/skip.java"), "class Skip {}");
        Files.writeString(repo.resolve("app.log"), "debug line");

        Files.createDirectories(repo.resolve("node_modules/pkg"));
        Files.writeString(repo.resolve("node_modules/pkg/index.js"), "module.exports = 1;");
        Files.createDirectories(repo.resolve("target/classes"));
        Files.writeString(repo.resolve("target/classes/App.class"), "bytecode");
        Files.createDirectories(repo.resolve("dist"));
        Files.writeString(repo.resolve("dist/bundle.min.js"), "console.log(1)");

        Files.createDirectories(repo.resolve("src/main/java/dev/quill"));
        Files.writeString(repo.resolve("src/main/java/dev/quill/App.java"), "package dev.quill;\nclass App {}\n");
        Files.writeString(repo.resolve("src/main/java/dev/quill/file with spaces.java"), "class Spaced {}");
        Files.createDirectories(repo.resolve("proto"));
        Files.writeString(repo.resolve("proto/api.pb.go"), "// generated");
        Files.write(repo.resolve("raw.dat"), new byte[] {1, 2, 0, 4});
        Files.writeString(repo.resolve("large.txt"), "x".repeat(2048));

        var config = new FileExclusionConfig(1024L, true, Set.of("docs/legacy"), Set.of());
        Files.createDirectories(repo.resolve("docs/legacy"));
        Files.writeString(repo.resolve("docs/legacy/old.md"), "# Old");

        var scanner = new RepositoryFileScanner(new FileLanguageDetector(), new FileContentHasher(), config);
        RepositoryInventory inv1 = scanner.scan(UUID.randomUUID(), "b".repeat(40), repo);
        RepositoryInventory inv2 = scanner.scan(UUID.randomUUID(), "b".repeat(40), repo);

        // .git/, node_modules/, target/, dist/, ignored-dir/ are pruned at directory level
        assertFalse(inv1.files().stream().anyMatch(f -> f.relativePath().startsWith(".git/")));
        assertFalse(inv1.files().stream().anyMatch(f -> f.relativePath().startsWith("node_modules/")));
        assertFalse(inv1.files().stream().anyMatch(f -> f.relativePath().startsWith("target/")));
        assertFalse(inv1.files().stream().anyMatch(f -> f.relativePath().startsWith("dist/")));
        assertFalse(inv1.files().stream().anyMatch(f -> f.relativePath().startsWith("docs/legacy/")));

        var appJava = findByPath(inv1, "src/main/java/dev/quill/App.java");
        assertEquals(FileLanguage.JAVA, appJava.language());
        assertEquals(FileCategory.SOURCE_CODE, appJava.category());
        assertEquals(2, appJava.lineCount());
        assertEquals(64, appJava.contentHash().length());
        assertEquals(IndexabilityStatus.INDEXABLE, appJava.indexabilityStatus());

        // Deterministic ordering and identical hashes across runs
        assertEquals(inv1.files(), inv2.files());

        var logFile = findByPath(inv1, "app.log");
        assertEquals(ExclusionReason.GIT_IGNORED, logFile.exclusionReason());
        assertNull(logFile.contentHash());

        var generated = findByPath(inv1, "proto/api.pb.go");
        assertEquals(ExclusionReason.GENERATED_FILE, generated.exclusionReason());

        var binary = findByPath(inv1, "raw.dat");
        assertEquals(ExclusionReason.BINARY_FILE, binary.exclusionReason());

        var large = findByPath(inv1, "large.txt");
        assertEquals(ExclusionReason.OVERSIZED_FILE, large.exclusionReason());
    }

    @Test
    void shouldBlockExternalSymlinksAndSymlinkLoops() throws Exception {
        Path externalSecret = tempDir.resolve("external-secret.txt");
        Files.writeString(externalSecret, "TOP_SECRET");

        Path repo = tempDir.resolve("symlink-repo");
        Files.createDirectories(repo.resolve("src"));
        Files.writeString(repo.resolve("src/Main.java"), "class Main {}");

        try {
            Files.createSymbolicLink(repo.resolve("leak.txt"), externalSecret);
            Files.createSymbolicLink(repo.resolve("loop-dir"), repo);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException ex) {
            // Windows without Developer Mode / SeCreateSymbolicLinkPrivilege skips symlink creation cleanly
            return;
        }

        var scanner = new RepositoryFileScanner();
        RepositoryInventory inv = scanner.scan(UUID.randomUUID(), "c".repeat(40), repo);

        var leak = findByPath(inv, "leak.txt");
        assertTrue(leak.excluded());
        assertEquals(ExclusionReason.SYMLINK_OUTSIDE_WORKSPACE, leak.exclusionReason());
        assertNull(leak.contentHash());
    }

    @Test
    void shouldHashContentDeterministicallyAndStreamLargeFiles() throws Exception {
        var hasher = new FileContentHasher();
        Path f1 = tempDir.resolve("f1.java");
        Path f2 = tempDir.resolve("f2.java");
        Path f3 = tempDir.resolve("f3.java");

        Files.writeString(f1, "class A {}\n".repeat(6000));
        Files.writeString(f2, "class A {}\n".repeat(6000));
        Files.writeString(f3, "class B {}\n".repeat(6000));

        var h1 = hasher.hashFile(f1);
        var h2 = hasher.hashFile(f2);
        var h3 = hasher.hashFile(f3);

        assertEquals(h1.sha256Hex(), h2.sha256Hex());
        assertNotEquals(h1.sha256Hex(), h3.sha256Hex());
        assertEquals(6000, h1.lineCount());
        assertFalse(h1.binaryDetected());
    }

    @Test
    void shouldScanLargeRepositoryFixtureQuickly() throws Exception {
        Path repo = tempDir.resolve("large-fixture");
        Files.createDirectories(repo);
        for (int i = 0; i < 1000; i++) {
            Path pkg = repo.resolve("src/main/java/pkg" + (i % 10));
            Files.createDirectories(pkg);
            Files.writeString(pkg.resolve("Class" + i + ".java"), "package pkg;\npublic class Class" + i + " {}\n");
        }

        var scanner = new RepositoryFileScanner();
        RepositoryInventory inv = scanner.scan(UUID.randomUUID(), "d".repeat(40), repo);
        assertEquals(1000, inv.indexableCount());
        assertTrue(inv.durationMs() < 15_000L, "Expected 1000-file scan under 15s, took " + inv.durationMs() + "ms");
    }

    @Test
    void shouldPreserveUnicodePathsAndEnforceStreamingSizeLimit() throws Exception {
        Path repo = tempDir.resolve("unicode-and-limit");
        Path unicodeDir = repo.resolve("src/日本語");
        Files.createDirectories(unicodeDir);
        Path unicodeFile = unicodeDir.resolve("Café.java");
        Files.writeString(unicodeFile, "class Café {}");

        var scanner = new RepositoryFileScanner();
        RepositoryInventory inv = scanner.scan(UUID.randomUUID(), "f".repeat(40), repo);
        DiscoveredFile found = findByPath(inv, "src/日本語/Café.java");
        assertEquals(IndexabilityStatus.INDEXABLE, found.indexabilityStatus());
        assertEquals(FileLanguage.JAVA, found.language());

        var hasher = new FileContentHasher();
        var exceeded = hasher.hashFile(unicodeFile, 4L);
        assertTrue(exceeded.sizeLimitExceeded());
    }

    private static DiscoveredFile findByPath(RepositoryInventory inv, String path) {
        return inv.files().stream()
                .filter(f -> f.relativePath().equals(path))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing file: " + path));
    }
}

