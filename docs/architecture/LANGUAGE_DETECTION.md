# Language Detection & File Classification (Phase 2B)

## 1. Design Principles

`FileLanguageDetector` (`dev.quill.engine.indexer.discovery.FileLanguageDetector`) provides deterministic, LLM-free classification of repository files into two orthogonal dimensions:

1. **`FileLanguage`**: The syntactic format or programming language of the file.
2. **`FileCategory`**: The semantic role the file plays in a repository.

Separating language from category ensures that configuration files (e.g., `pom.xml` vs. general `XML`), documentation (`README.md`), and test sources (`UserServiceTest.java`) are not conflated with production source code.

## 2. Supported Languages (`FileLanguage`)

| Category Group | Languages |
|---|---|
| **JVM & Systems** | `JAVA`, `KOTLIN`, `SCALA`, `C`, `CPP`, `CSHARP`, `RUST`, `GO`, `SWIFT` |
| **Dynamic & Web** | `JAVASCRIPT`, `TYPESCRIPT`, `JSX`, `TSX`, `PYTHON`, `RUBY`, `PHP` |
| **Data & Query** | `SQL` |
| **Markup & Style** | `HTML`, `CSS`, `SCSS`, `MARKDOWN` |
| **Config & Build** | `JSON`, `YAML`, `XML`, `MAVEN_XML`, `GRADLE`, `TOML`, `PROPERTIES`, `INI` |
| **Infra & Schema** | `SHELL`, `DOCKERFILE`, `TERRAFORM`, `PROTOBUF`, `MAKEFILE`, `GITIGNORE` |
| **Fallback** | `UNKNOWN` |

## 3. File Categories (`FileCategory`)

- `SOURCE_CODE` — Production application/library source code
- `TEST_CODE` — Test suites and test helpers
- `CONFIGURATION` — Application/tool configuration (`.yml`, `.json`, `.properties`, `.gitignore`, `.editorconfig`, etc.)
- `DOCUMENTATION` — Markdown, `README`, `LICENSE`, `CHANGELOG`, `.txt`, `.rst`, `.adoc`
- `BUILD_CONFIGURATION` — `pom.xml`, `build.gradle`, `build.gradle.kts`, `settings.gradle`, `Makefile`, `Jenkinsfile`, `package.json`
- `INFRASTRUCTURE` — `Dockerfile`, `*.tf`, `*.tfvars`, `*.sh`, `*.bash`, `*.zsh`
- `ASSET` — Non-binary static web assets (e.g., `.svg`) or excluded media assets
- `BINARY` — Compiled artifacts, archives, images, fonts, or files containing NUL bytes
- `UNKNOWN` — Unrecognized text or extensionless files

## 4. Resolution Order

1. **Exact / Special Filename Match** (case-insensitive on filename):
   - `pom.xml` -> `MAVEN_XML` / `BUILD_CONFIGURATION`
   - `build.gradle`, `build.gradle.kts`, `settings.gradle`, `settings.gradle.kts` -> `GRADLE` / `BUILD_CONFIGURATION`
   - `Dockerfile`, `Dockerfile.*`, `*.dockerfile` -> `DOCKERFILE` / `INFRASTRUCTURE`
   - `Makefile`, `GNUmakefile` -> `MAKEFILE` / `BUILD_CONFIGURATION`
   - `Jenkinsfile` -> `GRADLE` or build script classification (`BUILD_CONFIGURATION`)
   - `LICENSE`, `LICENSE.*`, `README`, `README.*`, `CHANGELOG`, `CHANGELOG.*` -> `DOCUMENTATION`
   - `.gitignore`, `.dockerignore`, `.editorconfig` -> `CONFIGURATION`
2. **Extension Match** (longest/final dot extension, normalized to lowercase):
   - Maps `.java`, `.kt`, `.ts`, `.tsx`, `.jsx`, `.js`, `.mjs`, `.cjs`, `.py`, `.go`, `.rs`, `.c`, `.h`, `.cpp`, `.hpp`, `.cc`, `.cs`, `.swift`, `.rb`, `.php`, `.scala`, `.sql`, `.html`, `.css`, `.scss`, `.json`, `.yaml`, `.yml`, `.xml`, `.md`, `.sh`, `.tf`, `.proto`, etc.
3. **Test Code Heuristics**:
   - Files detected as `SOURCE_CODE` whose normalized repository-relative path matches standard test conventions (e.g., `/src/test/`, `__tests__/`, `tests/`, `*Test.java`, `*Tests.java`, `*.test.ts`, `*.spec.ts`, `test_*.py`, `*_test.go`) are promoted to `FileCategory.TEST_CODE` and persisted with `files.is_test = true`.
4. **Binary Override**:
   - Known binary extensions (`.class`, `.jar`, `.war`, `.png`, `.jpg`, `.pdf`, `.zip`, `.exe`, `.so`, `.dll`, etc.) or files with NUL bytes detected during `FileContentHasher` streaming are classified as `FileCategory.BINARY`.
