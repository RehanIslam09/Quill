package dev.quill.engine.indexer.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IndexedSymbolTest {

    @Test
    void shouldMatchLinesWithinSymbolSpan() {
        var symbol = new IndexedSymbol(
                "dev.quill.OrderService#createOrder",
                "createOrder",
                SymbolKind.METHOD,
                "src/main/java/dev/quill/OrderService.java",
                12,
                34,
                "scip-java maven dev.quill:app 1.0 dev/quill/OrderService#createOrder().",
                false);

        assertEquals(SymbolKind.METHOD, symbol.kind());
        assertTrue(symbol.spansLine(12));
        assertTrue(symbol.spansLine(25));
        assertTrue(symbol.spansLine(34));
        assertFalse(symbol.spansLine(11));
        assertFalse(symbol.spansLine(35));
    }

    @Test
    void shouldRejectInvalidLineRange() {
        assertThrows(IllegalArgumentException.class, () -> new IndexedSymbol(
                "dev.quill.OrderService",
                "OrderService",
                SymbolKind.CLASS,
                "src/main/java/dev/quill/OrderService.java",
                20,
                10,
                null,
                false));
    }
}
