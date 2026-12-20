package dev.quill.engine.indexer.ast;

/**
 * Provenance metadata identifying the parser and grammar versions used for extraction.
 */
public record ParseProvenance(
        String parserImplementation,
        String parserVersion,
        String grammarName,
        String grammarVersion) {

    public ParseProvenance {
        if (parserImplementation == null || parserImplementation.isBlank()) {
            throw new IllegalArgumentException("parserImplementation must not be blank");
        }
        if (parserVersion == null || parserVersion.isBlank()) {
            throw new IllegalArgumentException("parserVersion must not be blank");
        }
        if (grammarName == null || grammarName.isBlank()) {
            throw new IllegalArgumentException("grammarName must not be blank");
        }
        if (grammarVersion == null || grammarVersion.isBlank()) {
            throw new IllegalArgumentException("grammarVersion must not be blank");
        }
    }
}
