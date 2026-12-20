# Phase 2C.1 — Tree-Sitter Dependency & Native Parser Spike

## 1. Dependencies Added

Managed in root [pom.xml](file:///C:/Users/rehan/Quill/pom.xml) (`<dependencyManagement>`) and declared in [engines/code-indexer/pom.xml](file:///C:/Users/rehan/Quill/engines/code-indexer/pom.xml):
- `io.github.bonede:tree-sitter:0.26.3` (MIT)
- `io.github.bonede:tree-sitter-java:0.23.5` (MIT)

No unrelated dependencies were upgraded.

---

## 2. Resolved Maven Dependency Tree

Executed `.\mvnw.cmd -pl engines/code-indexer dependency:tree`:

```text
dev.quill:quill-code-indexer:jar:0.1.0-SNAPSHOT
+- org.eclipse.jgit:org.eclipse.jgit:jar:7.8.0.202609011348-r:compile
|  +- com.googlecode.javaewah:JavaEWAH:jar:1.2.3:compile
|  \- commons-codec:commons-codec:jar:1.19.0:compile
+- io.github.bonede:tree-sitter:jar:0.26.3:compile
+- io.github.bonede:tree-sitter-java:jar:0.23.5:compile
```

---

## 3. Native Loading & Platform Verification

### Verified Native Binaries Inside Resolved JARs (`jar tf`)
- `tree-sitter-0.26.3.jar`:
  - `lib/x86_64-windows-tree-sitter.dll`
  - `lib/x86_64-linux-gnu-tree-sitter.so`
  - `lib/aarch64-linux-gnu-tree-sitter.so`
  - `lib/x86_64-macos-tree-sitter.dylib`
  - `lib/aarch64-macos-tree-sitter.dylib`
- `tree-sitter-java-0.23.5.jar`:
  - `lib/x86_64-windows-tree-sitter-java.dll`
  - `lib/x86_64-linux-gnu-tree-sitter-java.so`
  - `lib/aarch64-linux-gnu-tree-sitter-java.so`
  - `lib/x86_64-macos-tree-sitter-java.dylib`
  - `lib/aarch64-macos-tree-sitter-java.dylib`

### Platform Validation Status

| Platform | Status | Evidence |
|---|---|---|
| **Windows 11 x64** | **Tested & Passed** | `.\mvnw.cmd -pl engines/code-indexer -am test` (19/19 tests) and `.\mvnw.cmd clean verify -T 1C` (55/55 tests) |
| **Linux x64 (`amd64`, Java 21)** | **Tested & Passed** | Executed `TreeSitterJavaAstParser.parseSmoke(...)` inside `eclipse-temurin:21-jre`: `OS=Linux ARCH=amd64 JAVA=21.0.13.1 RESULT=JavaSmokeParseResult[rootNodeType=program, hasSyntaxError=false, topLevelTypeNames=[LinuxSmoke]]` |
| **Linux ARM64 (`aarch64`)** | **Artifact Support Verified / Not Executed** | `lib/aarch64-linux-gnu-tree-sitter.so` and `lib/aarch64-linux-gnu-tree-sitter-java.so` are present in the resolved JARs; not executed on ARM64 hardware |

---

## 4. Smoke-Test & Minimal Abstraction Implementation

- [JavaAstParser.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaAstParser.java): Minimal interface with `JavaSmokeParseResult(rootNodeType, hasSyntaxError, topLevelTypeNames)` and `parseSmoke(String source)`.
- [TreeSitterJavaAstParser.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaAstParser.java): Shares a single `TreeSitterJava` language instance, creates a `TSParser` per `parseSmoke` call, assigns `TreeSitterJava`, parses UTF-8 source via `parseStringEncoding`, and extracts top-level type declaration names.
- [TreeSitterJavaSmokeTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaSmokeTest.java): Directly verifies `TreeSitterJava`, `TSParser`, `TSTree`, `program` root node, `class_declaration` traversal, and deterministic `TreeSitterJavaAstParser` execution.

---

## 5. Parser & Tree Lifecycle Findings (`javap` on `0.26.3`)

- **Package Name**: `org.treesitter.*` (not `io.github.bonede.treesitter.*`).
- **`AutoCloseable` Status**: Neither `org.treesitter.TSParser` nor `org.treesitter.TSTree` implements `java.lang.AutoCloseable` or exposes a `close()` method in `tree-sitter:0.26.3`.
- **Native Cleanup**: `tree-sitter-ng` (`0.26.3`) registers native destructors (`ts_parser_delete` / `ts_tree_delete`) via `java.lang.ref.Cleaner`. Scoping `TSParser` and `TSTree` strictly to each `parseSmoke` invocation (without retaining references) ensures prompt GC/`Cleaner` reclamation without shared mutable state.
- **Language Instance**: `TreeSitterJava extends TSLanguage` is stateless after construction and safely shared across calls.

---

## 6. Timeout & Cancellation API Findings (`javap` on `0.26.3`)

- **`TSParser.setTimeoutMicros(long)`**: **Not present** in `io.github.bonede:tree-sitter:0.26.3`.
- **`TSParser.setCancellationFlag(...)`**: **Not present** in `io.github.bonede:tree-sitter:0.26.3`.
- **Available Mechanism**: `TSParser.parseWithOptions(byte[], TSTree, TSReader, TSInputEncoding, TSParserProgress)` where `org.treesitter.TSParserProgress` exposes `boolean progress(TSParseState state)`.
- **Implication for Phase 2C.3**: Native parse cancellation in Phase 2C.3 should use `parseWithOptions` + `TSParserProgress` (to be verified for cancellation return semantics in 2C.3) combined with the Java CST traversal deadline check.

---

## 7. Known Limitations

1. **JDK 26+ Native-Access Warning**: When running under JDK 26 in local dev, JVM prints a restricted-method warning for `org.treesitter.utils.NativeUtils` (`System.load`). Production targets Java 21 LTS; if future JDKs require it, `--enable-native-access=ALL-UNNAMED` can be passed to Surefire/Failsafe/runtime.
2. **GC-Backed Native Cleanup**: Because `TSParser`/`TSTree` rely on `Cleaner` rather than `AutoCloseable`, high-volume Phase 2C.3/2C.4 benchmarks should monitor native RSS under sustained load.

---

## 8. Maven Validation Results

Executed `$env:JAVA_HOME = "C:\Program Files\Java\jdk-26.0.2.1"; .\mvnw.cmd clean verify -T 1C`:
- **Build Status**: `BUILD SUCCESS` (46.351 s wall clock)
- **Tests**: **55 passed**, **0 failures**, **0 errors**, **0 skipped** (`quill-code-indexer`: 19, `quill-dependency-graph`: 3, `quill-hybrid-retrieval`: 2, `quill-review-engine`: 2, `quill-backend`: 22, `quill-workers`: 7)
- **Checkstyle**: **0 violations** across all 7 modules

---

## 9. Exact Files Created or Modified

- Modified: [pom.xml](file:///C:/Users/rehan/Quill/pom.xml)
- Modified: [engines/code-indexer/pom.xml](file:///C:/Users/rehan/Quill/engines/code-indexer/pom.xml)
- Created: [JavaAstParser.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaAstParser.java)
- Created: [TreeSitterJavaAstParser.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaAstParser.java)
- Created: [TreeSitterJavaSmokeTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaSmokeTest.java)
- Created: [PHASE_2C_1_PARSER_SPIKE.md](file:///C:/Users/rehan/Quill/docs/architecture/PHASE_2C_1_PARSER_SPIKE.md)
