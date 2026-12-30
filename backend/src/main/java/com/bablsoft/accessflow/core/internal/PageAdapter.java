package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.Set;

/**
 * Bridges AccessFlow's library-agnostic {@link PageRequest}/{@link PageResponse} types and
 * Spring Data's {@code Pageable}/{@code Page}. Lives in {@code core/internal} so the
 * {@code core/api} package stays free of Spring Data imports.
 */
public final class PageAdapter {

    /** Newest first. {@code id} breaks ties, so offset paging neither repeats nor skips a row. */
    static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"));

    private PageAdapter() {}

    public static Pageable toSpringPageable(PageRequest request) {
        if (request == null) {
            return Pageable.unpaged();
        }
        var sort = toSpringSort(request);
        return org.springframework.data.domain.PageRequest.of(request.page(), request.size(), sort);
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

    /**
     * For a list whose entity holds, or joins, a column the caller cannot read: the order of the rows
     * would tell them what is in it. A requested property outside {@code sortableProperties} is ignored
     * rather than refused; without a usable sort the order is {@link #NEWEST_FIRST}. {@code id} always
     * breaks ties.
     */
    static Pageable toSpringPageable(PageRequest request, Set<String> sortableProperties) {
        if (request == null) {
            return Pageable.unpaged();
        }
        var orders = request.sort().stream()
                .filter(order -> sortableProperties.contains(order.property()))
                .map(PageAdapter::toSpringOrder)
                .toList();
        var sort = orders.isEmpty() ? NEWEST_FIRST : Sort.by(orders);
        if (sort.getOrderFor("id") == null) {
            sort = sort.and(Sort.by("id"));
        }
        return org.springframework.data.domain.PageRequest.of(request.page(), request.size(), sort);
    }

    public static <T> PageResponse<T> toPageResponse(Page<T> page) {
        return new PageResponse<>(
                page.getContent(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages());
    }

    private static Sort toSpringSort(PageRequest request) {
        if (request.sort().isEmpty()) {
            return Sort.unsorted();
        }
        var orders = request.sort().stream()
                .map(PageAdapter::toSpringOrder)
                .toList();
        return Sort.by(orders);
    }

    private static Sort.Order toSpringOrder(SortOrder sortOrder) {
        var direction = sortOrder.direction() == SortOrder.Direction.ASC
                ? Sort.Direction.ASC : Sort.Direction.DESC;
        return new Sort.Order(direction, sortOrder.property());
    }
}
