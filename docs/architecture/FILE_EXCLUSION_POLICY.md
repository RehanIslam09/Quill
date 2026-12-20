# File Exclusion Policy (Phase 2B)

## 1. Purpose

`FileExclusionPolicy` (`dev.quill.engine.indexer.discovery.FileExclusionPolicy`) prevents Quill from indexing repository internals, third-party dependencies, generated build outputs, binary assets, and oversized files while keeping every exclusion decision transparent and auditable via `ExclusionReason`.

## 2. Evaluation Precedence

Each file or directory is evaluated in a strict, deterministic order:

1. **`SYMLINK_OUTSIDE_WORKSPACE`** — Symbolic links targeting paths outside the repository workspace root or forming cycles.
2. **`GIT_INTERNAL`** — Any path inside `.git/` (always excluded, cannot be overridden).
3. **`USER_CONFIGURED_EXCLUSION` / Override** — User-supplied glob/path patterns in `FileExclusionConfig`, with explicit inclusion overrides checked before Quill defaults.
4. **`GIT_IGNORED`** — Rules parsed from repository `.gitignore` files using Eclipse JGit's `IgnoreNode` (when `quill.discovery.respect-gitignore=true`).
5. **`VENDORED_FILE`** — Common third-party dependency directories (`node_modules/`, `vendor/`, `.venv/`, `venv/`, `__pycache__/`, `.m2/`).
6. **`GENERATED_FILE`** — Build output and generated directories (`target/`, `build/`, `dist/`, `out/`, `.next/`, `.gradle/`, `coverage/`) and common lockfiles/generated artifacts (`package-lock.json`, `yarn.lock`, `pnpm-lock.yaml`, `Cargo.lock`, `*.min.js`, `*.min.css`).
   - Note: Directory exclusions match exact path segments (e.g., `build/` or `target/`), avoiding false positives on filenames like `Builder.java`.
7. **`BINARY_FILE`** — Known binary file extensions or files containing NUL (`0x00`) bytes detected by `FileContentHasher`.
8. **`OVERSIZED_FILE`** — Files exceeding `quill.discovery.max-file-size-bytes` (default `1048576` bytes / `1 MiB`).
9. **`UNREADABLE_FILE`** — Files that cannot be read due to OS permissions or I/O errors during traversal.

## 3. Configuration (`apps/workers/src/main/resources/application.yml`)

```yaml
quill:
  discovery:
    max-file-size-bytes: ${DISCOVERY_MAX_FILE_SIZE_BYTES:1048576}
    respect-gitignore: ${DISCOVERY_RESPECT_GITIGNORE:true}
```

## 4. Override Support

`FileExclusionConfig` supports:
- `includeOverrides`: Explicit path/glob patterns that bypass default generated/vendored exclusions when a repository intentionally tracks generated or `build`-named sources.
- `additionalExclusions`: Repository- or deployment-specific exclusion patterns recorded with `ExclusionReason.USER_CONFIGURED_EXCLUSION`.
- `respectGitignore`: Toggle for honoring `.gitignore` rules.
- `maxFileSizeBytes`: Maximum file size eligible for hashing and indexing.
