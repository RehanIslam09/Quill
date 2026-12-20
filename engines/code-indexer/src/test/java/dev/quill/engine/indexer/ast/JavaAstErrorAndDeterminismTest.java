package dev.quill.engine.indexer.ast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Verifies empty/comment-only files, string/comment isolation, syntax error recovery,
 * and deterministic repeated parsing.
 */
class JavaAstErrorAndDeterminismTest {

    private final JavaAstParser parser = new TreeSitterJavaAstParser();

    @Test
    void shouldHandleEmptyCommentOnlyAndDeclarationTextInStringsAndComments() {
        ParsedJavaFile empty = parser.parse("Empty.java", "h0", new byte[0]);
        assertEquals(ParseStatus.PARSED, empty.status());
        assertTrue(empty.types().isEmpty());

        String commentsOnly = "// class FakeComment {}\n/* interface FakeBlock {} */\n";
        ParsedJavaFile commented = parser.parse(
                "Comments.java", "h1", commentsOnly.getBytes(StandardCharsets.UTF_8));
        assertEquals(ParseStatus.PARSED, commented.status());
        assertTrue(commented.types().isEmpty());

        String withStrings = """
                // class NotAType {}
                public class RealType {
                    /* void notAMethod() {} */
                    private String sample = "class AlsoNotAType { int fakeField; }";
                    public String textBlock = \"\"\"
                            public interface FakeTextBlock {}
                            \"\"\";
                }
                """;
        ParsedJavaFile parsed = parser.parse(
                "Strings.java", "h2", withStrings.getBytes(StandardCharsets.UTF_8));
        assertEquals(ParseStatus.PARSED, parsed.status());
        assertEquals(1, parsed.types().size());
        assertEquals("RealType", parsed.types().get(0).simpleName());
        assertEquals(2, parsed.types().get(0).fields().size());
        assertEquals(0, parsed.types().get(0).methods().size());
    }

    @Test
    void shouldRecoverSurroundingDeclarationsOnSyntaxErrorsAndBeDeterministic() {
        String broken = """
                package dev.quill.err;

                public class ValidBefore {
                    public void ok() {}
                }

                public class MissingSemicolon {
                    private int x = 1
                }

                public class Incomplete {
                    public void cutOff(
                """;

        byte[] bytes = broken.getBytes(StandardCharsets.UTF_8);
        ParsedJavaFile first = parser.parse("Broken.java", "h-err", bytes);
        ParsedJavaFile second = parser.parse("Broken.java", "h-err", bytes);

        assertEquals(ParseStatus.PARSED_WITH_ERRORS, first.status());
        assertTrue(first.syntaxErrorCount() > 0);
        assertTrue(first.types().stream().anyMatch(t -> "ValidBefore".equals(t.simpleName())));
        assertEquals(first, second);
    }
}
