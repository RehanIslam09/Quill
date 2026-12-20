package dev.quill.engine.indexer.discovery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FileLanguageDetectorTest {

    private final FileLanguageDetector detector = new FileLanguageDetector();

    @Test
    void shouldDetectSupportedProgrammingAndConfigLanguages() {
        assertDetected("src/main/java/App.java", "App.java", FileLanguage.JAVA, FileCategory.SOURCE_CODE);
        assertDetected("src/test/java/AppTest.java", "AppTest.java", FileLanguage.JAVA, FileCategory.TEST_CODE);
        assertDetected("web/index.ts", "index.ts", FileLanguage.TYPESCRIPT, FileCategory.SOURCE_CODE);
        assertDetected("web/App.tsx", "App.tsx", FileLanguage.TSX, FileCategory.SOURCE_CODE);
        assertDetected("web/App.jsx", "App.jsx", FileLanguage.JSX, FileCategory.SOURCE_CODE);
        assertDetected("web/main.js", "main.js", FileLanguage.JAVASCRIPT, FileCategory.SOURCE_CODE);
        assertDetected("ml/train.py", "train.py", FileLanguage.PYTHON, FileCategory.SOURCE_CODE);
        assertDetected("ml/test_train.py", "test_train.py", FileLanguage.PYTHON, FileCategory.TEST_CODE);
        assertDetected("svc/main.go", "main.go", FileLanguage.GO, FileCategory.SOURCE_CODE);
        assertDetected("svc/main_test.go", "main_test.go", FileLanguage.GO, FileCategory.TEST_CODE);
        assertDetected("core/lib.rs", "lib.rs", FileLanguage.RUST, FileCategory.SOURCE_CODE);
        assertDetected("native/a.c", "a.c", FileLanguage.C, FileCategory.SOURCE_CODE);
        assertDetected("native/a.cpp", "a.cpp", FileLanguage.CPP, FileCategory.SOURCE_CODE);
        assertDetected("dotnet/Program.cs", "Program.cs", FileLanguage.CSHARP, FileCategory.SOURCE_CODE);
        assertDetected("kt/Main.kt", "Main.kt", FileLanguage.KOTLIN, FileCategory.SOURCE_CODE);
        assertDetected("ios/App.swift", "App.swift", FileLanguage.SWIFT, FileCategory.SOURCE_CODE);
        assertDetected("rb/app.rb", "app.rb", FileLanguage.RUBY, FileCategory.SOURCE_CODE);
        assertDetected("php/index.php", "index.php", FileLanguage.PHP, FileCategory.SOURCE_CODE);
        assertDetected("scala/Main.scala", "Main.scala", FileLanguage.SCALA, FileCategory.SOURCE_CODE);
        assertDetected("db/V1.sql", "V1.sql", FileLanguage.SQL, FileCategory.SOURCE_CODE);
        assertDetected("ui/index.html", "index.html", FileLanguage.HTML, FileCategory.SOURCE_CODE);
        assertDetected("ui/style.css", "style.css", FileLanguage.CSS, FileCategory.SOURCE_CODE);
        assertDetected("ui/theme.scss", "theme.scss", FileLanguage.SCSS, FileCategory.SOURCE_CODE);
        assertDetected("cfg/app.json", "app.json", FileLanguage.JSON, FileCategory.CONFIGURATION);
        assertDetected("cfg/app.yml", "app.yml", FileLanguage.YAML, FileCategory.CONFIGURATION);
        assertDetected("cfg/log.xml", "log.xml", FileLanguage.XML, FileCategory.CONFIGURATION);
        assertDetected("docs/GUIDE.md", "GUIDE.md", FileLanguage.MARKDOWN, FileCategory.DOCUMENTATION);
        assertDetected("scripts/run.sh", "run.sh", FileLanguage.SHELL, FileCategory.SOURCE_CODE);
        assertDetected("infra/main.tf", "main.tf", FileLanguage.TERRAFORM, FileCategory.INFRASTRUCTURE);
        assertDetected("proto/api.proto", "api.proto", FileLanguage.PROTOBUF, FileCategory.SOURCE_CODE);
    }

    @Test
    void shouldDetectSpecialFilenamesAndUnknownTypes() {
        assertDetected("pom.xml", "pom.xml", FileLanguage.MAVEN_XML, FileCategory.BUILD_CONFIGURATION);
        assertDetected("build.gradle.kts", "build.gradle.kts", FileLanguage.GRADLE, FileCategory.BUILD_CONFIGURATION);
        assertDetected("Dockerfile", "Dockerfile", FileLanguage.DOCKERFILE, FileCategory.INFRASTRUCTURE);
        assertDetected("Makefile", "Makefile", FileLanguage.SHELL, FileCategory.BUILD_CONFIGURATION);
        assertDetected("Jenkinsfile", "Jenkinsfile", FileLanguage.TEXT, FileCategory.INFRASTRUCTURE);
        assertDetected("LICENSE", "LICENSE", FileLanguage.TEXT, FileCategory.DOCUMENTATION);
        assertDetected("README", "README", FileLanguage.TEXT, FileCategory.DOCUMENTATION);
        assertDetected(".gitignore", ".gitignore", FileLanguage.PROPERTIES, FileCategory.CONFIGURATION);
        assertDetected(".dockerignore", ".dockerignore", FileLanguage.PROPERTIES, FileCategory.CONFIGURATION);
        assertDetected(".editorconfig", ".editorconfig", FileLanguage.PROPERTIES, FileCategory.CONFIGURATION);
        assertDetected("assets/logo.png", "logo.png", FileLanguage.BINARY, FileCategory.ASSET);
        assertDetected("weird/data.xyz", "data.xyz", FileLanguage.UNKNOWN, FileCategory.UNKNOWN);
    }

    @Test
    void shouldNotOverClassifySourceFilesEndingInItAsTestCode() {
        assertDetected("src/main/java/dev/quill/Audit.java", "Audit.java", FileLanguage.JAVA, FileCategory.SOURCE_CODE);
        assertDetected("src/main/java/dev/quill/Commit.java", "Commit.java", FileLanguage.JAVA, FileCategory.SOURCE_CODE);
        assertDetected("src/main/java/dev/quill/Unit.java", "Unit.java", FileLanguage.JAVA, FileCategory.SOURCE_CODE);
        assertDetected("src/main/java/dev/quill/WorkerExecutionIT.java", "WorkerExecutionIT.java",
                FileLanguage.JAVA, FileCategory.TEST_CODE);
    }

    private void assertDetected(String path, String name, FileLanguage expectedLang, FileCategory expectedCat) {
        var result = detector.detect(path, name);
        assertEquals(expectedLang, result.language(), "Language mismatch for " + path);
        assertEquals(expectedCat, result.category(), "Category mismatch for " + path);
    }
}
