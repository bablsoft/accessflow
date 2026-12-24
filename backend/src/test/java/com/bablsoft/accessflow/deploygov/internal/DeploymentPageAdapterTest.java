package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DeploymentPageAdapterTest {

    private static final Set<String> SORTABLE = Set.of("name", "id");

    @Test
    void defaultsToNewestFirstThenIdAndKeepsPageAndSize() {
        assertThat(DeploymentPageAdapter.toSpringPageable(PageRequest.of(2, 5), SORTABLE))
                .isEqualTo(org.springframework.data.domain.PageRequest.of(2, 5,
                        Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"))));
    }

    @Test
    void appendsTheTieBreakerToARequestedSort() {
        assertThat(sortFor(SortOrder.desc("name")))
                .isEqualTo(Sort.by(Sort.Order.desc("name"), Sort.Order.asc("id")));
    }

    @Test
    void keepsARequestedIdDirection() {
        assertThat(sortFor(SortOrder.asc("name"), SortOrder.desc("id")))
                .isEqualTo(Sort.by(Sort.Order.asc("name"), Sort.Order.desc("id")));
    }

    @Test
    void dropsPropertiesOutsideTheSortableSet() {
        assertThat(sortFor(SortOrder.asc("secret"), SortOrder.asc("name")))
                .isEqualTo(Sort.by("name", "id"));
        assertThat(sortFor(SortOrder.asc("secret")))
                .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    private static Sort sortFor(SortOrder... sort) {
        return DeploymentPageAdapter.toSpringPageable(PageRequest.of(0, 20, sort), SORTABLE).getSort();
    }
}
