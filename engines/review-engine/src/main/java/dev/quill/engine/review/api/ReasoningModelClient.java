package dev.quill.engine.review.api;

import dev.quill.engine.review.model.ReviewFinding;
import java.util.List;

/**
 * Provider-independent abstraction for AI reasoning over pull request context.
 */
public interface ReasoningModelClient {

    /**
     * Evaluates a structured review prompt and returns candidate findings prior to evidence validation.
     *
     * @param systemPrompt system instructions
     * @param userPrompt   delimited PR diff and retrieved context
     * @return candidate review findings
     */
    List<ReviewFinding> evaluate(String systemPrompt, String userPrompt);
}
