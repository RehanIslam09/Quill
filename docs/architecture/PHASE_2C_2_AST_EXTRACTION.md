# Phase 2C.2 — Java AST Models & Core Extractor

## 1. Parser Architecture

Phase 2C.2 implements Quill's standalone syntactic Java AST extraction engine in `engines/code-indexer` (`dev.quill.engine.indexer.ast` and `dev.quill.engine.indexer.ast.treesitter`) with zero Spring or database dependencies:

- [JavaAstParser.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaAstParser.java): Parser-agnostic contract exposing `ParsedJavaFile parse(String filePath, String contentHash, byte[] rawBytes)`.
- [TreeSitterJavaAstParser.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaAstParser.java): Validates UTF-8/BOM encoding, creates per-parse `TSParser` and `TSTree` instances using shared `TreeSitterJava`, and delegates CST traversal to `TreeSitterJavaVisitor`.
- [TreeSitterJavaVisitor.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/treesitter/TreeSitterJavaVisitor.java): Walks Tree-sitter CST nodes in deterministic source order without retaining native `TSNode` references.

---

## 2. Implemented Immutable Models (`dev.quill.engine.indexer.ast`)

All models are immutable Java records with constructor validation and defensive `List.copyOf` copies:
- [JavaDeclarationKind.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/JavaDeclarationKind.java): `CLASS`, `INTERFACE`, `ENUM`, `RECORD`, `ANNOTATION`, `METHOD`, `CONSTRUCTOR`, `FIELD` (keeping `@interface` distinct from `INTERFACE`).
- [ParseStatus.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ParseStatus.java): `PARSED`, `PARSED_WITH_ERRORS`, `SKIPPED_RESOURCE_LIMIT`, `FAILED`.
- [ParseProvenance.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ParseProvenance.java): Records `tree-sitter-ng` (`0.26.3`) and `tree-sitter-java` (`0.23.5`).
- [SourceSpan.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/SourceSpan.java): `startLine`, `endLine`, `startColumn`, `endColumn`, `startByte`, `endByte`.
- [ImportDeclaration.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ImportDeclaration.java)
- [ExtractedParameter.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ExtractedParameter.java)
- [ExtractedField.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ExtractedField.java)
- [ExtractedMethod.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ExtractedMethod.java): Constructors use `constructor = true`, `name` = declared identifier, `returnType = null`.
- [ExtractedType.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ExtractedType.java)
- [ParsedJavaFile.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/main/java/dev/quill/engine/indexer/ast/ParsedJavaFile.java)

---

## 3. Java Declaration Extraction & Grammar Node Mapping

| Java Construct | Tree-Sitter CST Node | Extracted Target |
|---|---|---|
| Package | `package_declaration` | `ParsedJavaFile.packageName` |
| Import (regular/static/wildcard) | `import_declaration` (+ `asterisk`) | `ImportDeclaration` |
| Class / Interface / Enum / Record / `@interface` | `class_declaration`, `interface_declaration`, `enum_declaration`, `record_declaration`, `annotation_type_declaration` | `ExtractedType` (`nestedTypes` for nested types) |
| Fields (incl. multi-declarator) | `field_declaration` -> `variable_declarator` | One `ExtractedField` per declarator |
| Methods & `@interface` elements | `method_declaration`, `annotation_type_element_declaration` | `ExtractedMethod` (`constructor = false`) |
| Constructors & compact record constructors | `constructor_declaration`, `compact_constructor_declaration` | `ExtractedMethod` (`constructor = true`, `returnType = null`) |
| Parameters & varargs | `formal_parameter`, `spread_parameter` | `ExtractedParameter` |

Local variable declarations inside method/constructor bodies and anonymous classes inside expressions are excluded because `TreeSitterJavaVisitor` only inspects direct members of type bodies (`class_body`, `interface_body`, `annotation_type_body`, and `enum_body_declarations`).

---

## 4. Source-Span, UTF-8, and BOM Behavior

- **Byte offsets**: 0-based inclusive `startByte`, 0-based exclusive `endByte`, relative to the **original** `rawBytes`.
- **Lines & Columns**: 1-based `startLine`/`endLine`, 0-based UTF-8 byte columns (`TSPoint.getColumn()`).
- **UTF-8 BOM**: If `EF BB BF` is present, the 3-byte BOM is stripped before parsing and `+3` is added to every extracted `startByte`/`endByte` so `Arrays.copyOfRange(rawBytes, startByte, endByte)` slices the exact original declaration bytes.
- **Invalid Encodings**: UTF-16 BOMs (`FE FF`, `FF FE`) and malformed UTF-8 byte sequences (checked with `CodingErrorAction.REPORT`) return `ParseStatus.FAILED` rather than silently substituting replacement characters.

---

## 5. Error Recovery, Determinism & Native Memory Lifecycle

- **Error Recovery**: When `root.hasError()` is true, `TreeSitterJavaVisitor` counts `ERROR` and `MISSING` nodes (`syntaxErrorCount`), sets `ParseStatus.PARSED_WITH_ERRORS`, and still extracts valid surrounding declarations while skipping malformed declarations missing identifier/type nodes.
- **Determinism**: Types, fields, methods, parameters, imports, and nested types preserve ascending source order and attach `ParseProvenance` (`tree-sitter-ng` `0.26.3`, `tree-sitter-java` `0.23.5`) + `contentHash`.
- **Native Lifecycle Limitations**: Neither `TSParser` nor `TSTree` implements `AutoCloseable` in `tree-sitter:0.26.3`. Both are scoped strictly to `TreeSitterJavaAstParser.parse(...)` and reclaimed asynchronously by `tree-sitter-ng`'s internal `java.lang.ref.Cleaner` (GC timing is non-deterministic).

---

## 6. Test Coverage & Maven Validation

Added unit test suites under `engines/code-indexer/src/test/java/dev/quill/engine/indexer/ast/`:
- [JavaAstDeclarationExtractionTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/ast/JavaAstDeclarationExtractionTest.java)
- [JavaAstEncodingAndSpanTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/ast/JavaAstEncodingAndSpanTest.java)
- [JavaAstErrorAndDeterminismTest.java](file:///C:/Users/rehan/Quill/engines/code-indexer/src/test/java/dev/quill/engine/indexer/ast/JavaAstErrorAndDeterminismTest.java)

Executed `.\mvnw.cmd clean verify -T 1C`:
- **Build Status**: `BUILD SUCCESS` (`01:05 min` wall clock)
- **Tests**: **61 passed**, **0 failures**, **0 errors**, **0 skipped** (`quill-code-indexer`: 25, `quill-dependency-graph`: 3, `quill-hybrid-retrieval`: 2, `quill-review-engine`: 2, `quill-backend`: 22, `quill-workers`: 7)
- **Checkstyle**: **0 violations** across all 7 modules

---

## 7. Known Limitations & Deferred Phase 2C.3 Work

- **Deferred to Phase 2C.3**: Repository-wide batch extraction (`RepositoryJavaAstExtractor`), `maxFileSizeBytes` enforcement, `parseWithOptions` + `TSParserProgress` native cancellation, CST traversal deadline, and `maxNestingDepth` guards.
- **Grammar Notes**: `module-info.java` (`module_declaration`), sealed `permits` lists, and record header components (`record_declaration.parameters`) are not yet extracted into dedicated AST fields in Phase 2C.2.
