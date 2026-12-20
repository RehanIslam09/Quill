package dev.quill.engine.indexer.discovery;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.eclipse.jgit.ignore.IgnoreNode;

/**
 * Evaluates repository files against .git internals, user overrides, .gitignore,
 * vendored/build exclusions, generated artifacts, binaries, and size limits.
 */
public class FileExclusionPolicy {

    public record ExclusionDecision(
            boolean excluded,
            ExclusionReason reason,
            boolean generated,
            boolean vendored) {

        public static ExclusionDecision included() {
            return new ExclusionDecision(false, ExclusionReason.NONE, false, false);
        }
    }

    private static final Set<String> VENDORED_ROOTS = Set.of(
            "node_modules", "vendor", ".venv", "venv"
    );

    private static final Set<String> DEFAULT_EXCLUDED_DIRS = Set.of(
            "dist", "target", ".next", "__pycache__", ".gradle", "coverage"
    );

    private static final Set<String> LOCKFILES = Set.of(
            "package-lock.json", "yarn.lock", "pnpm-lock.yaml", "cargo.lock", "poetry.lock", "composer.lock"
    );

    private final FileExclusionConfig config;
    private final Map<String, IgnoreNode> gitIgnoreNodes = new HashMap<>();

    public FileExclusionPolicy(FileExclusionConfig config, Path workspaceRoot) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        registerDirectory("", workspaceRoot);
    }

    public final void registerDirectory(String normalizedDirPath, Path dirPath) {
        if (!config.respectGitIgnore() || dirPath == null) {
            return;
        }
        Path gitIgnore = dirPath.resolve(".gitignore");
        if (!Files.isRegularFile(gitIgnore, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var in = Files.newInputStream(gitIgnore, LinkOption.NOFOLLOW_LINKS)) {
            var node = new IgnoreNode();
            node.parse(in);
            gitIgnoreNodes.put(normalizedDirPath, node);
        } catch (IOException ignored) {
            // Unreadable .gitignore is safely ignored without failing traversal
        }
    }

    public boolean isExcludedDirectory(String normalizedDirPath) {
        String lower = normalizedDirPath.toLowerCase(Locale.ROOT);
        if (".git".equals(lower) || lower.startsWith(".git/")) {
            return true;
        }
        if (matchesAnyPrefix(lower, config.overrideIncludePrefixes())) {
            return false;
        }
        if (matchesAnyPrefix(lower, config.userExcludedPrefixes())) {
            return true;
        }
        if (isGitIgnored(normalizedDirPath, true)) {
            return true;
        }
        String firstSegment = firstSegment(lower);
        String lastSegment = lastSegment(lower);
        if (VENDORED_ROOTS.contains(lastSegment) || DEFAULT_EXCLUDED_DIRS.contains(lastSegment)) {
            return true;
        }
        // Exclude top-level build/ output directory unless explicitly overridden
        return "build".equals(firstSegment) && ("build".equals(lower) || lower.startsWith("build/"));
    }

    public ExclusionDecision evaluateFile(
            String relativePath,
            String fileName,
            FileCategory category,
            long sizeBytes) {
        String lowerPath = relativePath.toLowerCase(Locale.ROOT);
        String lowerName = fileName.toLowerCase(Locale.ROOT);

        if (".git".equals(lowerPath) || lowerPath.startsWith(".git/")) {
            return new ExclusionDecision(true, ExclusionReason.GIT_INTERNAL, false, false);
        }

        boolean vendored = isVendoredPath(lowerPath);
        boolean generated = isGeneratedArtifact(lowerPath, lowerName);
        boolean overridden = matchesAnyPrefix(lowerPath, config.overrideIncludePrefixes());

        if (!overridden) {
            if (matchesAnyPrefix(lowerPath, config.userExcludedPrefixes())) {
                return new ExclusionDecision(true, ExclusionReason.USER_CONFIGURED_EXCLUSION, generated, vendored);
            }
            if (isGitIgnored(relativePath, false)) {
                return new ExclusionDecision(true, ExclusionReason.GIT_IGNORED, generated, vendored);
            }
            if (vendored) {
                return new ExclusionDecision(true, ExclusionReason.VENDORED_FILE, generated, true);
            }
            if (isDefaultExcludedPath(lowerPath, lowerName)) {
                return new ExclusionDecision(true, ExclusionReason.QUILL_DEFAULT_EXCLUSION, generated, false);
            }
            if (generated) {
                return new ExclusionDecision(true, ExclusionReason.GENERATED_FILE, true, false);
            }
        }

        if (category == FileCategory.BINARY || category == FileCategory.ASSET) {
            return new ExclusionDecision(true, ExclusionReason.BINARY_FILE, generated, vendored);
        }
        if (sizeBytes > config.maxFileSizeBytes()) {
            return new ExclusionDecision(true, ExclusionReason.OVERSIZED_FILE, generated, vendored);
        }

        return new ExclusionDecision(false, ExclusionReason.NONE, generated, vendored);
    }

    private static boolean isVendoredPath(String lowerPath) {
        for (String seg : lowerPath.split("/")) {
            if (VENDORED_ROOTS.contains(seg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDefaultExcludedPath(String lowerPath, String lowerName) {
        if (LOCKFILES.contains(lowerName)) {
            return true;
        }
        String[] segments = lowerPath.split("/");
        for (int i = 0; i < segments.length - 1; i++) {
            if (DEFAULT_EXCLUDED_DIRS.contains(segments[i])) {
                return true;
            }
        }
        return "build".equals(segments[0]) && segments.length > 1;
    }

    private static boolean isGeneratedArtifact(String lowerPath, String lowerName) {
        return lowerName.endsWith(".min.js")
                || lowerName.endsWith(".min.css")
                || lowerName.endsWith(".pb.go")
                || lowerName.endsWith("_pb2.py")
                || lowerName.contains(".generated.")
                || lowerPath.startsWith("generated/")
                || lowerPath.contains("/generated-sources/");
    }

    private static boolean matchesAnyPrefix(String lowerPath, Set<String> prefixes) {
        for (String raw : prefixes) {
            String p = raw.toLowerCase(Locale.ROOT).replace('\\', '/');
            if (p.endsWith("/")) {
                p = p.substring(0, p.length() - 1);
            }
            if (lowerPath.equals(p) || lowerPath.startsWith(p + "/")) {
                return true;
            }
        }
        return false;
    }

    private static String firstSegment(String path) {
        int idx = path.indexOf('/');
        return idx < 0 ? path : path.substring(0, idx);
    }

    private static String lastSegment(String path) {
        int idx = path.lastIndexOf('/');
        return idx < 0 ? path : path.substring(idx + 1);
    }

    private boolean isGitIgnored(String relativePath, boolean isDirectory) {
        if (gitIgnoreNodes.isEmpty() || relativePath == null || relativePath.isEmpty()) {
            return false;
        }
        // Walk from deepest ancestor directory up to repository root ("")
        String dir = parentDir(relativePath);
        while (true) {
            IgnoreNode node = gitIgnoreNodes.get(dir);
            if (node != null) {
                String subPath = dir.isEmpty() ? relativePath : relativePath.substring(dir.length() + 1);
                IgnoreNode.MatchResult result = node.isIgnored(subPath, isDirectory);
                if (result == IgnoreNode.MatchResult.IGNORED) {
                    return true;
                }
                if (result == IgnoreNode.MatchResult.NOT_IGNORED) {
                    return false;
                }
            }
            if (dir.isEmpty()) {
                return false;
            }
            dir = parentDir(dir);
        }
    }

    private static String parentDir(String path) {
        int idx = path.lastIndexOf('/');
        return idx < 0 ? "" : path.substring(0, idx);
    }
}
