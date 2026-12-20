package dev.quill.engine.indexer.ast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.ast.treesitter.TreeSitterJavaAstParser;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Verifies UTF-8 BOM offset translation, multibyte Unicode identifiers,
 * CRLF vs LF handling, exact byte-span slicing, and invalid encoding rejection.
 */
class JavaAstEncodingAndSpanTest {

    private final JavaAstParser parser = new TreeSitterJavaAstParser();

    @Test
    void shouldTranslateBomOffsetsAndSliceMultibyteUnicodeAndCrlfExactly() {
        String source = "package dev.quill;\r\n"
                + "public class Café {\r\n"
                + "    private int π = 3;\r\n"
                + "    public void greet() {}\r\n"
                + "}\r\n";
        byte[] bodyBytes = source.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[3 + bodyBytes.length];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(bodyBytes, 0, withBom, 3, bodyBytes.length);

        ParsedJavaFile parsed = parser.parse("src/Café.java", "h-bom", withBom);
        assertEquals(ParseStatus.PARSED, parsed.status());
        assertEquals(1, parsed.types().size());

        ExtractedType cafe = parsed.types().get(0);
        assertEquals("Café", cafe.simpleName());
        assertEquals(2, cafe.span().startLine());
        assertEquals(5, cafe.span().endLine());
        assertTrue(cafe.span().startByte() >= 3);
        assertTrue(cafe.span().endByte() <= withBom.length);

        String slicedClass = new String(
                Arrays.copyOfRange(withBom, cafe.span().startByte(), cafe.span().endByte()),
                StandardCharsets.UTF_8);
        assertTrue(slicedClass.startsWith("public class Café"));
        assertTrue(slicedClass.endsWith("}"));

        ExtractedField pi = cafe.fields().get(0);
        assertEquals("π", pi.name());
        String slicedField = new String(
                Arrays.copyOfRange(withBom, pi.span().startByte(), pi.span().endByte()),
                StandardCharsets.UTF_8);
        assertEquals("private int π = 3;", slicedField);

        ExtractedMethod greet = cafe.methods().get(0);
        String slicedMethod = new String(
                Arrays.copyOfRange(withBom, greet.span().startByte(), greet.span().endByte()),
                StandardCharsets.UTF_8);
        assertEquals("public void greet() {}", slicedMethod);
    }

    @Test
    void shouldHandleLfLineEndingsAndRejectMalformedUtf8AndUtf16() {
        String lf = "class Simple {\n    void run() {}\n}\n";
        byte[] lfBytes = lf.getBytes(StandardCharsets.UTF_8);
        ParsedJavaFile lfParsed = parser.parse("Simple.java", "h-lf", lfBytes);
        assertEquals(ParseStatus.PARSED, lfParsed.status());
        SourceSpan methodSpan = lfParsed.types().get(0).methods().get(0).span();
        assertEquals(2, methodSpan.startLine());
        assertEquals("void run() {}", new String(
                Arrays.copyOfRange(lfBytes, methodSpan.startByte(), methodSpan.endByte()),
                StandardCharsets.UTF_8));

        byte[] malformedUtf8 = new byte[] {'c', 'l', 'a', 's', 's', ' ', (byte) 0xFF, (byte) 0xFE, 'A'};
        ParsedJavaFile badUtf8 = parser.parse("Bad.java", "h-bad", malformedUtf8);
        assertEquals(ParseStatus.FAILED, badUtf8.status());

        byte[] utf16Le = new byte[] {(byte) 0xFF, (byte) 0xFE, 'c', 0};
        ParsedJavaFile badUtf16 = parser.parse("Utf16.java", "h-u16", utf16Le);
        assertEquals(ParseStatus.FAILED, badUtf16.status());
    }
}
