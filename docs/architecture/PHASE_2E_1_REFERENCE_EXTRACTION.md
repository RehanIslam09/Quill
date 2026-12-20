# Phase 2E.1 — Java Reference Candidate Extraction

> **Status:** Implemented & Validated  
> **Module:** `engines/code-indexer` (`quill-code-indexer`)  
> **Scope:** Pure-Java syntactic reference candidate extraction from Tree-sitter Java CSTs (no resolution, no persistence, no dependency edges)

---

## 1. Reference Extraction Architecture

Phase 2E.1 extends `engines/code-indexer` with syntactic reference extraction while preserving its strict boundaries (no Spring, no JDBC, no cross-file resolution):

- `JavaAstParser` exposes `extractReferences(...)` and single-pass `parseWithReferences(...)`.
- `TreeSitterJavaAstParser` reuses a single `TSParser` + `TSTree` parse lifecycle to extract both `ParsedJavaFile` (declarations) and `ExtractedFileReferences` (imports + reference candidates) without parsing each file twice, and provides `extractReferencesControlled(...)` with `JavaParseLimits` and `BatchCancellationToken`.
- `TreeSitterJavaReferenceVisitor` traverses the CST in deterministic source order, reusing `TreeSitterJavaVisitor` span/slice/budget helpers and `JavaSymbolIdentityGenerator` (`quill-java-sym-v1`) for enclosing symbol attribution.

---

## 2. New Models and APIs (`dev.quill.engine.indexer.ast.reference`)

- **`ExtractedFileReferences`**: Immutable per-file output containing `filePath`, `contentHash`, `ReferenceExtractionStatus`, `packageName`, ordered `List<ImportDirective>`, ordered `List<ReferenceCandidate>`, `syntaxErrorCount`, `diagnosticSummary`, and `ParseProvenance`.
- **`ImportDirective`**: Captures `importedName`, `isStatic`, `isWildcard`, `SourceSpan`, and bounded `declarationText`.
- **`ReferenceCandidate`**: Captures `sourceFilePath`, `enclosingSymbolKey` (nullable), `AttributionStatus`, `ReferenceKind`, `candidateTargetName`, `qualifierName`, `arity`, `SourceSpan`, `syntacticContext`, and `ParseProvenance`.
- **`ParsedJavaFileWithReferences`**: Combined single-pass output pairing `ParsedJavaFile` and `ExtractedFileReferences`.
- **`ReferenceKind`**: `IMPORT`, `EXTENDS`, `IMPLEMENTS`, `TYPE_REF`, `ANNOTATION`, `THROWS`, `CALL`, `CONSTRUCTOR_CALL`, `FIELD_ACCESS`, `METHOD_REF`.
- **`AttributionStatus`**: `ATTRIBUTED`, `FILE_LEVEL`, `UNATTRIBUTED_INITIALIZER`, `UNATTRIBUTED_SYNTAX_ERROR`, `UNATTRIBUTED_OTHER`.
- **`ReferenceExtractionStatus`**: `EXTRACTED`, `EXTRACTED_WITH_ERRORS`, `SKIPPED_RESOURCE_LIMIT`, `FAILED`.

### Example Extracted Candidates

Given `repository.save(payment)` inside `PaymentService.process(PaymentRequest)`:

```text
ReferenceCandidate[
  sourceFilePath="src/main/java/com/example/PaymentService.java",
  enclosingSymbolKey="java:v1:METHOD:com.example.PaymentService#process(PaymentRequest)",
  attributionStatus=ATTRIBUTED,
  referenceKind=CALL,
  candidateTargetName="save",
  qualifierName="repository",
  arity=1,
  sourceSpan=SourceSpan[startLine=12, endLine=12, ...],
  syntacticContext="METHOD_INVOCATION"
]
```

Given `import static com.example.Utils.*;`:

```text
ImportDirective[
  importedName="com.example.Utils.*",
  isStatic=true,
  isWildcard=true,
  span=SourceSpan[...],
  declarationText="import static com.example.Utils.*;"
]
```

---

## 3. Verified Tree-Sitter CST Mappings (`tree-sitter-java:0.23.5`)

| Java Construct | CST Node(s) | Extracted `ReferenceKind` |
|---|---|---|
| `import` declarations | `import_declaration` (`"static"`, `scoped_identifier`/`identifier`, `asterisk`) | `IMPORT` (+ `ImportDirective`) |
| Class `extends` | `superclass` | `EXTENDS` (type args -> `TYPE_REF`) |
| Interface `extends` | `extends_interfaces` -> `type_list` | `EXTENDS` (type args -> `TYPE_REF`) |
| Class/Enum/Record `implements` | `super_interfaces` (`interfaces`) -> `type_list` | `IMPLEMENTS` (type args -> `TYPE_REF`) |
| Annotations | `annotation`, `marker_annotation` | `ANNOTATION` |
| `throws` clauses | `throws` | `THROWS` |
| Type positions | `type_identifier`, `scoped_type_identifier`, `generic_type`, `array_type`, `annotated_type`, `wildcard`, `type_bound`, `class_literal`, `cast_expression`, `instanceof_expression`, `local_variable_declaration`, `catch_formal_parameter` | `TYPE_REF` (excluding primitives, `void`, and in-scope generic type parameters) |
| Method calls | `method_invocation` (`object`, `name`, `arguments`, `type_arguments`) | `CALL` |
| Constructor calls | `object_creation_expression`, `explicit_constructor_invocation` (`this`/`super`) | `CONSTRUCTOR_CALL` |
| Method/ctor refs | `method_reference` (`::identifier` / `::new`) | `METHOD_REF` |
| Field accesses | `field_access` (`object`, `field`, excluding `.this`/`.class`) | `FIELD_ACCESS` |

---

## 4. Reference-Kind Taxonomy

All 10 `ReferenceKind` values map directly to the Phase 2E.0 architecture taxonomy (`IMPORT`, `EXTENDS`, `IMPLEMENTS`, `TYPE_REF`, `ANNOTATION`, `THROWS`, `CALL`, `CONSTRUCTOR_CALL`, `FIELD_ACCESS`, `METHOD_REF`). Syntactic extraction never emits resolved graph edge types or synthetic targets.

---

## 5. Enclosing Symbol Attribution

- **Types, fields, methods, constructors, annotation elements:** Attributed using `JavaSymbolIdentityGenerator` (`quill-java-sym-v1`), `AttributionStatus.ATTRIBUTED`.
- **Imports:** `enclosingSymbolKey = null`, `AttributionStatus.FILE_LEVEL`.
- **Static and instance initializers (`static_initializer`, class-body `block`):** `enclosingSymbolKey = null`, `AttributionStatus.UNATTRIBUTED_INITIALIZER` (no `quill-java-sym-v1` symbol exists for initializer blocks).
- **Syntax-errored declarations missing names/return types:** `enclosingSymbolKey = null`, `AttributionStatus.UNATTRIBUTED_SYNTAX_ERROR`.

---

## 6. Import and Package Extraction

Package declarations (`packageName`) and ordered `ImportDirective` entries are preserved at file scope without resolving external packages or emitting graph edges.

---

## 7. Source-Span Handling

All `SourceSpan` instances preserve 1-based line numbers, 0-based UTF-8 byte columns, and 0-based inclusive/exclusive byte offsets adjusted for UTF-8 BOM (`bomOffset = 3`) and CRLF/LF line endings.

---

## 8. Error and Partial Extraction Behavior

- Clean parse -> `ReferenceExtractionStatus.EXTRACTED`.
- Recoverable syntax errors -> `ReferenceExtractionStatus.EXTRACTED_WITH_ERRORS` with `syntaxErrorCount > 0` and best-effort candidates preserved.
- Invalid UTF-8 / UTF-16 BOM / null tree -> `ReferenceExtractionStatus.FAILED`.
- Exceeding `maxFileSizeBytes`, `maxTraversalDepth`, `parseTimeoutMillis`, or cancellation -> `ReferenceExtractionStatus.SKIPPED_RESOURCE_LIMIT`.

---

## 9. Resource and Cancellation Guarantees

- No `TSNode` or `TSTree` references are retained in returned models.
- `TreeSitterJavaReferenceVisitor` enforces `maxTraversalDepth` at every recursion step and checks `BatchCancellationToken` + `deadlineNanos` on every visited node.

---

## 10. Performance Characteristics

- Single-pass `parseWithReferences` avoids parsing a file twice when both AST declarations and reference candidates are needed.
- Linear CST traversal with bounded depth and zero regex post-processing.

---

## 11. Test Coverage

Unit tests under `engines/code-indexer/src/test/java/dev/quill/engine/indexer/ast/reference/`:
- `PackageAndImportReferenceTest`
- `TypeAndMemberReferenceTest`
- `EnclosingAttributionAndReliabilityTest`

---

## 12. Known Limitations

1. Local variable declarations and chained expressions (`a.b().c()`) retain syntactic receiver strings without type inference (resolved or marked `UNRESOLVED` in Phase 2E.2+).
2. Anonymous class bodies inside expressions attribute candidates to the enclosing method/field/constructor rather than a synthetic anonymous class key.
3. Initializer blocks (`static {}` and `{}`) have `enclosingSymbolKey = null` with `AttributionStatus.UNATTRIBUTED_INITIALIZER`.

---

## 13. Phase 2E.2 Handoff Contract

Phase 2E.2 (`engines/dependency-graph`) consumes `ExtractedFileReferences` (`packageName`, `imports()`, `candidates()`) alongside the Phase 2D `symbols` index to perform deterministic cross-file resolution without re-parsing source files.
