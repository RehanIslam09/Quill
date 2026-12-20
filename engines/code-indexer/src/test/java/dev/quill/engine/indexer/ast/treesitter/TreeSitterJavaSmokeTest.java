package dev.quill.engine.indexer.ast.treesitter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.JavaAstParser;
import dev.quill.engine.indexer.ast.JavaAstParser.JavaSmokeParseResult;
import org.junit.jupiter.api.Test;
import org.treesitter.TSInputEncoding;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterJava;

/**
 * Phase 2C.1 native Tree-sitter Java smoke test validating runtime loading,
 * grammar assignment, syntax tree traversal, and per-parse resource lifecycle.
 */
class TreeSitterJavaSmokeTest {

    private static final String SAMPLE_JAVA = """
            package dev.quill.sample;

            public class PaymentService {
                public String process(int amount) {
                    return "ok:" + amount;
                }
            }
            """;

    @Test
    void shouldLoadNativeRuntimeAndParseJavaClassDirectly() {
        TreeSitterJava language = new TreeSitterJava();
        TSParser parser = new TSParser();
        assertTrue(parser.setLanguage(language), "Expected TreeSitterJava language assignment to succeed");

        TSTree tree = parser.parseStringEncoding(null, SAMPLE_JAVA, TSInputEncoding.TSInputEncodingUTF8);
        assertNotNull(tree, "Expected non-null TSTree from Tree-sitter Java");

        TSNode root = tree.getRootNode();
        assertEquals("program", root.getType());
        assertFalse(root.hasError(), "Expected valid Java fixture to parse without syntax errors");

        boolean foundClass = false;
        for (int i = 0; i < root.getNamedChildCount(); i++) {
            TSNode child = root.getNamedChild(i);
            if ("class_declaration".equals(child.getType())) {
                foundClass = true;
                break;
            }
        }
        assertTrue(foundClass, "Expected class_declaration node in root CST");
    }

    @Test
    void shouldExtractTopLevelClassViaMinimalParserAbstraction() {
        JavaAstParser parser = new TreeSitterJavaAstParser();

        JavaSmokeParseResult first = parser.parseSmoke(SAMPLE_JAVA);
        JavaSmokeParseResult second = parser.parseSmoke(SAMPLE_JAVA);

        assertEquals("program", first.rootNodeType());
        assertFalse(first.hasSyntaxError());
        assertEquals(java.util.List.of("PaymentService"), first.topLevelTypeNames());
        assertEquals(first, second);
    }
}
