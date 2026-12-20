package dev.quill.backend.api.dto;

import java.util.List;

/**
 * Generic paginated REST response envelope.
 */
public record PagedResponse<T>(
        List<T> items,
        int page,
        int size,
        long totalItems,
        int totalPages) {

    public PagedResponse {
        items = List.copyOf(items);
    }
}
