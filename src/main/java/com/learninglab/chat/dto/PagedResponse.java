package com.learninglab.chat.dto;

import org.springframework.data.domain.Page;

import java.util.List;

// Our own stable JSON shape; Spring's PageImpl serialization is not a supported contract.
public record PagedResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <T> PagedResponse<T> from(Page<T> page) {
        return new PagedResponse<>(page.getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }
}
