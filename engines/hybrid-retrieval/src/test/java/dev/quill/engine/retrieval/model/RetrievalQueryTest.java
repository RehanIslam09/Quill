package dev.quill.engine.retrieval.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RetrievalQueryTest {

    @Test
    void shouldDefensivelyCopySeedSymbolIds() {
        var mutable = new HashSet<>(Set.of("sym-1", "sym-2"));
        var query = new RetrievalQuery("ver-1", "OrderService createOrder", mutable, 4000);
        mutable.add("sym-3");

        assertEquals(Set.of("sym-1", "sym-2"), query.seedSymbolIds());
        assertEquals(4000, query.maxContextTokens());
    }

    @Test
    void shouldRejectNonPositiveTokenBudget() {
        assertThrows(IllegalArgumentException.class, () ->
                new RetrievalQuery("ver-1", "query", Set.of(), 0));
    }
}
