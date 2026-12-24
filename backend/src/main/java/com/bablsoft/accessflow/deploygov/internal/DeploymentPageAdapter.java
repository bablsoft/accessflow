package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.Set;

/**
 * Turns a library-agnostic {@link PageRequest} into a Spring Data {@code Pageable} for the admin
 * lists of the deploygov module (core's PageAdapter is module-private). A requested property outside the
 * list's sortable set is ignored rather than refused; without a usable sort the order is newest
 * first. {@code id} always breaks ties, so offset paging neither repeats nor skips a row.
 */
final class DeploymentPageAdapter {

    private static final String ID = "id";

    private DeploymentPageAdapter() {
    }

    static Pageable toSpringPageable(PageRequest request, Set<String> sortableProperties) {
        return org.springframework.data.domain.PageRequest.of(request.page(), request.size(),
                toSpringSort(request, sortableProperties));
    }

    private static Sort toSpringSort(PageRequest request, Set<String> sortableProperties) {
        var orders = request.sort().stream()
                .filter(order -> sortableProperties.contains(order.property()))
                .map(DeploymentPageAdapter::toSpringOrder)
                .toList();
        var sort = orders.isEmpty() ? Sort.by(Sort.Direction.DESC, "createdAt") : Sort.by(orders);
        return sort.getOrderFor(ID) == null ? sort.and(Sort.by(ID)) : sort;
    }

    private static Sort.Order toSpringOrder(SortOrder sortOrder) {
        return sortOrder.direction() == SortOrder.Direction.ASC
                ? Sort.Order.asc(sortOrder.property()) : Sort.Order.desc(sortOrder.property());
    }
}
