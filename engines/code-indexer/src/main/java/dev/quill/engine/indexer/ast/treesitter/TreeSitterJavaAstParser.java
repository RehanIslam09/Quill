package dev.quill.engine.indexer.ast.treesitter;

import dev.quill.engine.indexer.ast.BatchCancellationToken;
import dev.quill.engine.indexer.ast.BatchFileOutcome;
import dev.quill.engine.indexer.ast.BatchFileResult;
import dev.quill.engine.indexer.ast.ExtractedType;
import dev.quill.engine.indexer.ast.ImportDeclaration;
import dev.quill.engine.indexer.ast.JavaAstParser;
import dev.quill.engine.indexer.ast.JavaParseLimits;
import dev.quill.engine.indexer.ast.JavaSourceInput;
import dev.quill.engine.indexer.ast.ParseProvenance;
import dev.quill.engine.indexer.ast.ParseStatus;
import dev.quill.engine.indexer.ast.ParsedJavaFile;
import dev.quill.engine.indexer.ast.reference.ExtractedFileReferences;
import dev.quill.engine.indexer.ast.reference.ParsedJavaFileWithReferences;
import dev.quill.engine.indexer.ast.reference.ReferenceExtractionStatus;
import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaVisitor.ExtractionLimitException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.treesitter.TSInputEncoding;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSReader;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterJava;

/**
 * Tree-sitter Java implementation of {@link JavaAstParser} backed by {@code io.github.bonede:tree-sitter} (0.26.3)
 * and {@code io.github.bonede:tree-sitter-java} (0.23.5).
 *
 * <p>{@link TreeSitterJava} is stateless after construction and shared across calls, while each
 * parse invocation creates its own {@link TSParser} and {@link TSTree} scoped to the call
 * (reclaimed by tree-sitter-ng's internal {@link java.lang.ref.Cleaner}).
 */
public class TreeSitterJavaAstParser implements JavaAstParser {

    public static final ParseProvenance PROVENANCE = new ParseProvenance(
            "tree-sitter-ng",
            "0.26.3",
            "tree-sitter-java",
            "0.23.5"
    );

    private static final int STREAM_CHUNK_BYTES = 4096;

    private final TreeSitterJava javaLanguage;

    public TreeSitterJavaAstParser() {
        this.javaLanguage = new TreeSitterJava();
    }

    @Override
    public ParsedJavaFile parse(String filePath, String contentHash, byte[] rawBytes) {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        Objects.requireNonNull(rawBytes, "rawBytes must not be null");

        DecodedSource decoded = decodeUtf8(rawBytes);
        if (decoded.errorMessage() != null) {
            return failed(filePath, contentHash, decoded.errorMessage());
        }

        TSParser parser = new TSParser();
        if (!parser.setLanguage(javaLanguage)) {
            return failed(filePath, contentHash, "Failed to assign TreeSitterJava language to TSParser");
        }

        TSTree tree = parser.parseStringEncoding(null, decoded.source(), TSInputEncoding.TSInputEncodingUTF8);
        if (tree == null) {
            return failed(filePath, contentHash, "Tree-sitter returned null TSTree");
        }

        TSNode root = tree.getRootNode();
        var visitor = new TreeSitterJavaVisitor(decoded.parseBytes(), decoded.bomOffset(), rawBytes.length);
        return extractFromRoot(filePath, contentHash, root, visitor);
    }

    @Override
    public ParsedJavaFileWithReferences parseWithReferences(String filePath, String contentHash, byte[] rawBytes) {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        Objects.requireNonNull(rawBytes, "rawBytes must not be null");

        DecodedSource decoded = decodeUtf8(rawBytes);
        if (decoded.errorMessage() != null) {
            return new ParsedJavaFileWithReferences(
                    failed(filePath, contentHash, decoded.errorMessage()),
                    failedReferences(filePath, contentHash, decoded.errorMessage()));
        }

        TSParser parser = new TSParser();
        if (!parser.setLanguage(javaLanguage)) {
            String msg = "Failed to assign TreeSitterJava language to TSParser";
            return new ParsedJavaFileWithReferences(
                    failed(filePath, contentHash, msg),
                    failedReferences(filePath, contentHash, msg));
        }

        TSTree tree = parser.parseStringEncoding(null, decoded.source(), TSInputEncoding.TSInputEncodingUTF8);
        if (tree == null) {
            String msg = "Tree-sitter returned null TSTree";
            return new ParsedJavaFileWithReferences(
                    failed(filePath, contentHash, msg),
                    failedReferences(filePath, contentHash, msg));
        }

        TSNode root = tree.getRootNode();
        var visitor = new TreeSitterJavaVisitor(decoded.parseBytes(), decoded.bomOffset(), rawBytes.length);
        ParsedJavaFile parsed = extractFromRoot(filePath, contentHash, root, visitor);
        ExtractedFileReferences refs = extractReferencesFromRoot(
                filePath, contentHash, root, parsed.packageName(), parsed.syntaxErrorCount(),
                parsed.diagnosticSummary(), visitor, Integer.MAX_VALUE);
        return new ParsedJavaFileWithReferences(parsed, refs);
    }

    /**
     * Extracts reference candidates under explicit resource limits and cooperative cancellation.
     */
    public ExtractedFileReferences extractReferencesControlled(
            JavaSourceInput input,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken) {
        Objects.requireNonNull(input, "input must not be null");
        Objects.requireNonNull(limits, "limits must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        long startNanos = System.nanoTime();
        if (cancellationToken.isCancelled()) {
            return skippedReferences(input.filePath(), input.contentHash(), "Cancelled before parse");
        }
        if (input.byteLength() > limits.maxFileSizeBytes()) {
            return skippedReferences(input.filePath(), input.contentHash(),
                    "File exceeds maxFileSizeBytes=" + limits.maxFileSizeBytes());
        }

        byte[] rawBytes = input.rawBytes();
        DecodedSource decoded = decodeUtf8(rawBytes);
        if (decoded.errorMessage() != null) {
            return failedReferences(input.filePath(), input.contentHash(), decoded.errorMessage());
        }

        TSParser parser = new TSParser();
        if (!parser.setLanguage(javaLanguage)) {
            return failedReferences(input.filePath(), input.contentHash(),
                    "Failed to assign TreeSitterJava language to TSParser");
        }

        long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(limits.parseTimeoutMillis());
        byte[] parseBytes = decoded.parseBytes();
        TSReader reader = (buf, offset, point) -> {
            int remaining = parseBytes.length - offset;
            if (remaining <= 0) {
                return 0;
            }
            int toCopy = Math.min(remaining, buf.length);
            System.arraycopy(parseBytes, offset, buf, 0, toCopy);
            return toCopy;
        };

        TSTree tree = parser.parseWithOptions(
                new byte[STREAM_CHUNK_BYTES],
                null,
                reader,
                TSInputEncoding.TSInputEncodingUTF8,
                state -> cancellationToken.isCancelled() || System.nanoTime() > deadlineNanos);

        if (tree == null) {
            if (cancellationToken.isCancelled()) {
                return skippedReferences(input.filePath(), input.contentHash(), "Cancelled during native parse");
            }
            if (System.nanoTime() > deadlineNanos) {
                return skippedReferences(input.filePath(), input.contentHash(), "Native parse exceeded timeout");
            }
            return failedReferences(input.filePath(), input.contentHash(), "Tree-sitter returned null TSTree");
        }

        TSNode root = tree.getRootNode();
        var visitor = new TreeSitterJavaVisitor(
                parseBytes,
                decoded.bomOffset(),
                rawBytes.length,
                limits.maxTraversalDepth(),
                limits.maxDeclarationsPerFile(),
                deadlineNanos,
                cancellationToken);

        try {
            String packageName = visitor.extractPackageName(root);
            int errorCount = root.hasError() ? Math.max(1, visitor.countSyntaxErrors(root)) : 0;
            String diagnostic = errorCount > 0 ? "Parsed with " + errorCount + " syntax error node(s)" : null;
            return extractReferencesFromRoot(
                    input.filePath(), input.contentHash(), root, packageName, errorCount,
                    diagnostic, visitor, limits.maxTraversalDepth());
        } catch (ExtractionLimitException ex) {
            return skippedReferences(input.filePath(), input.contentHash(), ex.getMessage());
        }
    }

    @Override
    public BatchFileResult parseControlled(
            JavaSourceInput input,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken) {
        return parseControlledInternal(input, limits, cancellationToken, false);
    }

    @Override
    public BatchFileResult parseControlledWithReferences(
            JavaSourceInput input,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken) {
        return parseControlledInternal(input, limits, cancellationToken, true);
    }

    private BatchFileResult parseControlledInternal(
            JavaSourceInput input,
            JavaParseLimits limits,
            BatchCancellationToken cancellationToken,
            boolean includeReferences) {
        Objects.requireNonNull(input, "input must not be null");
        Objects.requireNonNull(limits, "limits must not be null");
        Objects.requireNonNull(cancellationToken, "cancellationToken must not be null");

        long startNanos = System.nanoTime();
        if (cancellationToken.isCancelled()) {
            return new BatchFileResult(
                    input.filePath(), BatchFileOutcome.CANCELLED, null, null, 0L,
                    "CANCELLED", "Cancelled before parse");
        }
        if (input.byteLength() > limits.maxFileSizeBytes()) {
            return new BatchFileResult(
                    input.filePath(), BatchFileOutcome.SKIPPED_OVERSIZED, null,
                    ParseStatus.SKIPPED_RESOURCE_LIMIT, 0L,
                    "OVERSIZED_FILE", "File exceeds maxFileSizeBytes=" + limits.maxFileSizeBytes());
        }

        byte[] rawBytes = input.rawBytes();
        DecodedSource decoded = decodeUtf8(rawBytes);
        if (decoded.errorMessage() != null) {
            ParsedJavaFile failedFile = failed(input.filePath(), input.contentHash(), decoded.errorMessage());
            return new BatchFileResult(
                    input.filePath(), BatchFileOutcome.FAILED, failedFile, ParseStatus.FAILED,
                    elapsedMillis(startNanos), "INVALID_ENCODING", decoded.errorMessage());
        }

        TSParser parser = new TSParser();
        if (!parser.setLanguage(javaLanguage)) {
            ParsedJavaFile failedFile = failed(
                    input.filePath(), input.contentHash(), "Failed to assign TreeSitterJava language to TSParser");
            return new BatchFileResult(
                    input.filePath(), BatchFileOutcome.FAILED, failedFile, ParseStatus.FAILED,
                    elapsedMillis(startNanos), "PARSER_INIT_FAILED", failedFile.diagnosticSummary());
        }

        long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(limits.parseTimeoutMillis());
        byte[] parseBytes = decoded.parseBytes();
        TSReader reader = (buf, offset, point) -> {
            int remaining = parseBytes.length - offset;
            if (remaining <= 0) {
                return 0;
            }
            int toCopy = Math.min(remaining, buf.length);
            System.arraycopy(parseBytes, offset, buf, 0, toCopy);
            return toCopy;
        };

        TSTree tree = parser.parseWithOptions(
                new byte[STREAM_CHUNK_BYTES],
                null,
                reader,
                TSInputEncoding.TSInputEncodingUTF8,
                state -> cancellationToken.isCancelled() || System.nanoTime() > deadlineNanos);

        if (tree == null) {
            if (cancellationToken.isCancelled()) {
                return new BatchFileResult(
                        input.filePath(), BatchFileOutcome.CANCELLED, null,
                        ParseStatus.SKIPPED_RESOURCE_LIMIT, elapsedMillis(startNanos),
                        "CANCELLED", "Cancelled during native parse");
            }
            if (System.nanoTime() > deadlineNanos) {
                return new BatchFileResult(
                        input.filePath(), BatchFileOutcome.TIMED_OUT, null,
                        ParseStatus.SKIPPED_RESOURCE_LIMIT, elapsedMillis(startNanos),
                        "PARSE_TIMEOUT", "Native parse exceeded timeout");
            }
            ParsedJavaFile failedFile = failed(
                    input.filePath(), input.contentHash(), "Tree-sitter returned null TSTree");
            return new BatchFileResult(
                    input.filePath(), BatchFileOutcome.FAILED, failedFile, ParseStatus.FAILED,
                    elapsedMillis(startNanos), "PARSER_RETURNED_NULL", failedFile.diagnosticSummary());
        }

        TSNode root = tree.getRootNode();
        var visitor = new TreeSitterJavaVisitor(
                parseBytes,
                decoded.bomOffset(),
                rawBytes.length,
                limits.maxTraversalDepth(),
                limits.maxDeclarationsPerFile(),
                deadlineNanos,
                cancellationToken);

        try {
            ParsedJavaFile parsed = extractFromRoot(input.filePath(), input.contentHash(), root, visitor);
            ExtractedFileReferences refs = includeReferences
                    ? extractReferencesFromRoot(
                            input.filePath(), input.contentHash(), root, parsed.packageName(),
                            parsed.syntaxErrorCount(), parsed.diagnosticSummary(), visitor,
                            limits.maxTraversalDepth())
                    : null;
            BatchFileOutcome outcome = parsed.status() == ParseStatus.PARSED
                    ? BatchFileOutcome.PARSED
                    : BatchFileOutcome.PARSED_WITH_ERRORS;
            return new BatchFileResult(
                    input.filePath(), outcome, parsed, parsed.status(),
                    elapsedMillis(startNanos), null, parsed.diagnosticSummary(), refs);
        } catch (ExtractionLimitException ex) {
            return new BatchFileResult(
                    input.filePath(), ex.outcome(), null, ParseStatus.SKIPPED_RESOURCE_LIMIT,
                    elapsedMillis(startNanos), ex.errorCategory(), ex.getMessage());
        }
    }

    private static ParsedJavaFile extractFromRoot(
            String filePath, String contentHash, TSNode root, TreeSitterJavaVisitor visitor) {
        String packageName = visitor.extractPackageName(root);
        List<ImportDeclaration> imports = visitor.extractImports(root);
        List<ExtractedType> types = visitor.extractTopLevelTypes(root, packageName);
        int errorCount = root.hasError() ? Math.max(1, visitor.countSyntaxErrors(root)) : 0;
        ParseStatus status = errorCount > 0 ? ParseStatus.PARSED_WITH_ERRORS : ParseStatus.PARSED;
        String diagnostic = errorCount > 0 ? "Parsed with " + errorCount + " syntax error node(s)" : null;

        return new ParsedJavaFile(
                filePath,
                contentHash,
                status,
                packageName,
                imports,
                types,
                errorCount,
                diagnostic,
                PROVENANCE);
    }

    private static DecodedSource decodeUtf8(byte[] rawBytes) {
        if (hasUtf16Bom(rawBytes)) {
            return new DecodedSource(null, null, 0, "Unsupported UTF-16 BOM encoding");
        }
        int bomOffset = hasUtf8Bom(rawBytes) ? 3 : 0;
        byte[] parseBytes = bomOffset == 0
                ? rawBytes
                : Arrays.copyOfRange(rawBytes, bomOffset, rawBytes.length);
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(parseBytes))
                    .toString();
            return new DecodedSource(decoded, parseBytes, bomOffset, null);
        } catch (CharacterCodingException ex) {
            return new DecodedSource(null, null, 0, "Malformed UTF-8 byte sequence");
        }
    }

    private static ExtractedFileReferences extractReferencesFromRoot(
            String filePath,
            String contentHash,
            TSNode root,
            String packageName,
            int errorCount,
            String diagnostic,
            TreeSitterJavaVisitor visitor,
            int maxTraversalDepth) {
        var refVisitor = new TreeSitterJavaReferenceVisitor(filePath, visitor, maxTraversalDepth, PROVENANCE);
        TreeSitterJavaReferenceVisitor.ExtractionResult result = refVisitor.extract(root, packageName);
        ReferenceExtractionStatus status = errorCount > 0
                ? ReferenceExtractionStatus.EXTRACTED_WITH_ERRORS
                : ReferenceExtractionStatus.EXTRACTED;
        return new ExtractedFileReferences(
                filePath,
                contentHash,
                status,
                packageName,
                result.imports(),
                result.candidates(),
                errorCount,
                diagnostic,
                PROVENANCE);
    }

    private static ExtractedFileReferences failedReferences(String filePath, String contentHash, String reason) {
        return new ExtractedFileReferences(
                filePath,
                contentHash,
                ReferenceExtractionStatus.FAILED,
                null,
                List.of(),
                List.of(),
                0,
                reason,
                PROVENANCE);
    }

    private static ExtractedFileReferences skippedReferences(String filePath, String contentHash, String reason) {
        return new ExtractedFileReferences(
                filePath,
                contentHash,
                ReferenceExtractionStatus.SKIPPED_RESOURCE_LIMIT,
                null,
                List.of(),
                List.of(),
                0,
                reason,
                PROVENANCE);
    }

    private static ParsedJavaFile failed(String filePath, String contentHash, String reason) {
        return new ParsedJavaFile(
                filePath,
                contentHash,
                ParseStatus.FAILED,
                null,
                List.of(),
                List.of(),
                0,
                reason,
                PROVENANCE);
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static boolean hasUtf8Bom(byte[] bytes) {
        return bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF;
    }

    private static boolean hasUtf16Bom(byte[] bytes) {
        if (bytes.length < 2) {
            return false;
        }
        int b0 = bytes[0] & 0xFF;
        int b1 = bytes[1] & 0xFF;
        return (b0 == 0xFE && b1 == 0xFF) || (b0 == 0xFF && b1 == 0xFE);
    }

    private record DecodedSource(String source, byte[] parseBytes, int bomOffset, String errorMessage) {
    }
}
