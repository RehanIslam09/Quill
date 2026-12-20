package dev.quill.engine.review.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ReviewFindingTest {

    @Test
    void shouldConstructValidReviewFinding() {
        var finding = new ReviewFinding(
                "src/main/java/dev/quill/OrderService.java",
                15,
                22,
                FindingSeverity.HIGH,
                "Null return unhandled by caller",
                "OrderController#create does not handle null return value.",
                true);

        assertEquals(FindingSeverity.HIGH, finding.severity());
        assertTrue(finding.verified());
    }

    @Test
    void shouldRejectBlankTitleOrInvalidLines() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewFinding(
                "File.java", 10, 5, FindingSeverity.LOW, "Title", "Body", false));
        assertThrows(IllegalArgumentException.class, () -> new ReviewFinding(
                "File.java", 1, 2, FindingSeverity.LOW, " ", "Body", false));
    }
}
