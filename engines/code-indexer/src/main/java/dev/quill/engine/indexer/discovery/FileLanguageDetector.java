package dev.quill.engine.indexer.discovery;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic extension- and filename-based language and category detector.
 * Distinguishes programming languages from configuration, build, infrastructure, and documentation.
 */
public class FileLanguageDetector {

    public record DetectionResult(FileLanguage language, FileCategory category, String extension) {
    }

    private static final Map<String, FileLanguage> EXTENSION_TO_LANGUAGE = Map.ofEntries(
            Map.entry("java", FileLanguage.JAVA),
            Map.entry("js", FileLanguage.JAVASCRIPT),
            Map.entry("mjs", FileLanguage.JAVASCRIPT),
            Map.entry("cjs", FileLanguage.JAVASCRIPT),
            Map.entry("ts", FileLanguage.TYPESCRIPT),
            Map.entry("mts", FileLanguage.TYPESCRIPT),
            Map.entry("cts", FileLanguage.TYPESCRIPT),
            Map.entry("jsx", FileLanguage.JSX),
            Map.entry("tsx", FileLanguage.TSX),
            Map.entry("py", FileLanguage.PYTHON),
            Map.entry("go", FileLanguage.GO),
            Map.entry("rs", FileLanguage.RUST),
            Map.entry("c", FileLanguage.C),
            Map.entry("h", FileLanguage.C),
            Map.entry("cpp", FileLanguage.CPP),
            Map.entry("cc", FileLanguage.CPP),
            Map.entry("cxx", FileLanguage.CPP),
            Map.entry("hpp", FileLanguage.CPP),
            Map.entry("cs", FileLanguage.CSHARP),
            Map.entry("kt", FileLanguage.KOTLIN),
            Map.entry("kts", FileLanguage.KOTLIN),
            Map.entry("swift", FileLanguage.SWIFT),
            Map.entry("rb", FileLanguage.RUBY),
            Map.entry("php", FileLanguage.PHP),
            Map.entry("scala", FileLanguage.SCALA),
            Map.entry("sql", FileLanguage.SQL),
            Map.entry("html", FileLanguage.HTML),
            Map.entry("htm", FileLanguage.HTML),
            Map.entry("css", FileLanguage.CSS),
            Map.entry("scss", FileLanguage.SCSS),
            Map.entry("json", FileLanguage.JSON),
            Map.entry("yaml", FileLanguage.YAML),
            Map.entry("yml", FileLanguage.YAML),
            Map.entry("xml", FileLanguage.XML),
            Map.entry("md", FileLanguage.MARKDOWN),
            Map.entry("markdown", FileLanguage.MARKDOWN),
            Map.entry("sh", FileLanguage.SHELL),
            Map.entry("bash", FileLanguage.SHELL),
            Map.entry("zsh", FileLanguage.SHELL),
            Map.entry("gradle", FileLanguage.GRADLE),
            Map.entry("tf", FileLanguage.TERRAFORM),
            Map.entry("tfvars", FileLanguage.TERRAFORM),
            Map.entry("proto", FileLanguage.PROTOBUF),
            Map.entry("properties", FileLanguage.PROPERTIES),
            Map.entry("toml", FileLanguage.TOML),
            Map.entry("txt", FileLanguage.TEXT)
    );

    private static final Set<FileLanguage> CODE_LANGUAGES = Set.of(
            FileLanguage.JAVA, FileLanguage.JAVASCRIPT, FileLanguage.TYPESCRIPT,
            FileLanguage.JSX, FileLanguage.TSX, FileLanguage.PYTHON, FileLanguage.GO,
            FileLanguage.RUST, FileLanguage.C, FileLanguage.CPP, FileLanguage.CSHARP,
            FileLanguage.KOTLIN, FileLanguage.SWIFT, FileLanguage.RUBY, FileLanguage.PHP,
            FileLanguage.SCALA, FileLanguage.SQL, FileLanguage.PROTOBUF, FileLanguage.SHELL
    );

    private static final Set<String> KNOWN_BINARY_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "webp", "ico", "bmp", "tiff",
            "pdf", "zip", "gz", "tar", "jar", "war", "ear", "class",
            "exe", "dll", "so", "dylib", "woff", "woff2", "ttf", "otf",
            "mp3", "mp4", "mov", "avi", "bin", "dat", "sqlite", "db"
    );

    private static final Set<String> ASSET_EXTENSIONS = Set.of(
            "svg", "png", "jpg", "jpeg", "gif", "webp", "ico", "woff", "woff2", "ttf"
    );

    public DetectionResult detect(String relativePath, String fileName) {
        String lowerPath = relativePath.toLowerCase(Locale.ROOT);
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        String ext = extractExtension(lowerName);

        // Special filenames (including extensionless)
        if ("pom.xml".equals(lowerName)) {
            return new DetectionResult(FileLanguage.MAVEN_XML, FileCategory.BUILD_CONFIGURATION, ext);
        }
        if ("build.gradle".equals(lowerName) || "build.gradle.kts".equals(lowerName)
                || "settings.gradle".equals(lowerName) || "settings.gradle.kts".equals(lowerName)) {
            return new DetectionResult(FileLanguage.GRADLE, FileCategory.BUILD_CONFIGURATION, ext);
        }
        if ("makefile".equals(lowerName) || "gnumakefile".equals(lowerName)) {
            return new DetectionResult(FileLanguage.SHELL, FileCategory.BUILD_CONFIGURATION, ext);
        }
        if ("jenkinsfile".equals(lowerName)) {
            return new DetectionResult(FileLanguage.TEXT, FileCategory.INFRASTRUCTURE, ext);
        }
        if ("dockerfile".equals(lowerName) || lowerName.startsWith("dockerfile.")) {
            return new DetectionResult(FileLanguage.DOCKERFILE, FileCategory.INFRASTRUCTURE, ext);
        }
        if ("license".equals(lowerName) || lowerName.startsWith("license.")
                || "copying".equals(lowerName)) {
            return new DetectionResult(FileLanguage.TEXT, FileCategory.DOCUMENTATION, ext);
        }
        if ("readme".equals(lowerName) || lowerName.startsWith("readme.")) {
            FileLanguage lang = "md".equals(ext) || "markdown".equals(ext)
                    ? FileLanguage.MARKDOWN
                    : FileLanguage.TEXT;
            return new DetectionResult(lang, FileCategory.DOCUMENTATION, ext);
        }
        if (".gitignore".equals(lowerName) || ".dockerignore".equals(lowerName)
                || ".editorconfig".equals(lowerName)) {
            return new DetectionResult(FileLanguage.PROPERTIES, FileCategory.CONFIGURATION, ext);
        }

        if (KNOWN_BINARY_EXTENSIONS.contains(ext)) {
            FileCategory cat = ASSET_EXTENSIONS.contains(ext) ? FileCategory.ASSET : FileCategory.BINARY;
            return new DetectionResult(FileLanguage.BINARY, cat, ext);
        }

        FileLanguage language = EXTENSION_TO_LANGUAGE.getOrDefault(ext, FileLanguage.UNKNOWN);
        FileCategory category = classifyCategory(lowerPath, fileName, lowerName, ext, language);
        return new DetectionResult(language, category, ext);
    }

    private static FileCategory classifyCategory(
            String lowerPath, String originalName, String lowerName, String ext, FileLanguage language) {
        if (language == FileLanguage.TERRAFORM || language == FileLanguage.DOCKERFILE) {
            return FileCategory.INFRASTRUCTURE;
        }
        if (language == FileLanguage.MARKDOWN) {
            return FileCategory.DOCUMENTATION;
        }
        if (language == FileLanguage.GRADLE || language == FileLanguage.MAVEN_XML) {
            return FileCategory.BUILD_CONFIGURATION;
        }
        if (language == FileLanguage.JSON || language == FileLanguage.YAML || language == FileLanguage.XML
                || language == FileLanguage.TOML || language == FileLanguage.PROPERTIES) {
            return FileCategory.CONFIGURATION;
        }
        if (language == FileLanguage.HTML || language == FileLanguage.CSS || language == FileLanguage.SCSS) {
            return FileCategory.SOURCE_CODE;
        }
        if (CODE_LANGUAGES.contains(language)) {
            return isTestPath(lowerPath, originalName, lowerName, ext)
                    ? FileCategory.TEST_CODE
                    : FileCategory.SOURCE_CODE;
        }
        return FileCategory.UNKNOWN;
    }

    static boolean isTestPath(String lowerPath, String originalName, String lowerName, String ext) {
        if (lowerPath.contains("/src/test/") || lowerPath.startsWith("src/test/")
                || lowerPath.contains("/__tests__/") || lowerPath.startsWith("tests/")
                || lowerPath.contains("/tests/")) {
            return true;
        }
        if ("java".equals(ext) || "kt".equals(ext)) {
            return lowerName.endsWith("test." + ext) || lowerName.endsWith("tests." + ext)
                    || originalName.endsWith("IT." + ext);
        }
        if ("py".equals(ext)) {
            return lowerName.startsWith("test_") || lowerName.endsWith("_test.py");
        }
        if ("go".equals(ext)) {
            return lowerName.endsWith("_test.go");
        }
        return lowerName.contains(".test.") || lowerName.contains(".spec.");
    }

    static String extractExtension(String lowerName) {
        int dot = lowerName.lastIndexOf('.');
        if (dot <= 0 || dot == lowerName.length() - 1) {
            return "";
        }
        return lowerName.substring(dot + 1);
    }
}
