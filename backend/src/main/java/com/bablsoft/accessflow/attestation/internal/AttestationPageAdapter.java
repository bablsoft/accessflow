package com.bablsoft.accessflow.attestation.internal;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * Bridges the library-agnostic {@link PageRequest}/{@link PageResponse} types and Spring Data's
 * {@code Pageable}/{@code Page} inside the attestation module (core's PageAdapter is module-private).
 */
final class AttestationPageAdapter {

    /** Newest first. {@code id} breaks ties, so offset paging neither repeats nor skips a row. */
    static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"));

    /**
     * Staleness-first ordering of items (#625): grants never used (null {@code usageLastUsedAt})
     * ahead of merely idle ones, then longest-idle, so the riskiest items are on the first page
     * rather than buried. {@code id} breaks ties.
     */
    static final Sort STALENESS_FIRST = Sort.by(
            new Sort.Order(Sort.Direction.ASC, "usageLastUsedAt", Sort.NullHandling.NULLS_FIRST),
            Sort.Order.asc("id"));

    private AttestationPageAdapter() {
    }

    static Pageable toSpringPageable(PageRequest request) {
        if (request == null) {
            return Pageable.unpaged();
        }
        return org.springframework.data.domain.PageRequest.of(request.page(), request.size(),
                toSpringSort(request));
    }

    /** Like {@link #toSpringPageable(PageRequest)}, with {@code defaultSort} when no sort is requested. */
    static Pageable toSpringPageable(PageRequest request, Sort defaultSort) {
        var pageable = toSpringPageable(request);
        if (pageable.isUnpaged() || pageable.getSort().isSorted()) {
            return pageable;
        }
        return org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(),
                pageable.getPageSize(), defaultSort);
    }

    static <T> PageResponse<T> toPageResponse(Page<T> page) {
        return new PageResponse<>(page.getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    private static Sort toSpringSort(PageRequest request) {
        if (request.sort().isEmpty()) {
            return Sort.unsorted();
        }
        return Sort.by(request.sort().stream().map(AttestationPageAdapter::toSpringOrder).toList());
    }

    private static Sort.Order toSpringOrder(SortOrder sortOrder) {
        var direction = sortOrder.direction() == SortOrder.Direction.ASC
                ? Sort.Direction.ASC : Sort.Direction.DESC;
        return new Sort.Order(direction, sortOrder.property());
    }
}
