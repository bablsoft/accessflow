package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PageAdapterTest {

    @Test
    void toSpringPageableHandlesNullAsUnpaged() {
        assertThat(PageAdapter.toSpringPageable(null)).isEqualTo(Pageable.unpaged());
    }

    @Test
    void toSpringPageablePreservesPageAndSize() {
        var pageable = PageAdapter.toSpringPageable(PageRequest.of(3, 25));
        assertThat(pageable.getPageNumber()).isEqualTo(3);
        assertThat(pageable.getPageSize()).isEqualTo(25);
        assertThat(pageable.getSort()).isEqualTo(Sort.unsorted());
    }

    @Test
    void toSpringPageableTranslatesSortOrders() {
        var pageable = PageAdapter.toSpringPageable(PageRequest.of(0, 10,
                SortOrder.asc("createdAt"), SortOrder.desc("id")));
        var sort = pageable.getSort();
        assertThat(sort).hasSize(2);
        assertThat(sort.getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.ASC);
        assertThat(sort.getOrderFor("id").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void toSpringPageableAppliesTheDefaultSortOnlyWhenNoneIsRequested() {
        assertThat(PageAdapter.toSpringPageable(PageRequest.of(3, 25), PageAdapter.NEWEST_FIRST))
                .isEqualTo(org.springframework.data.domain.PageRequest.of(3, 25,
                        Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"))));
        assertThat(PageAdapter.toSpringPageable(PageRequest.of(3, 25, SortOrder.asc("name")),
                PageAdapter.NEWEST_FIRST))
                .isEqualTo(org.springframework.data.domain.PageRequest.of(3, 25, Sort.by("name")));
        assertThat(PageAdapter.toSpringPageable(null, PageAdapter.NEWEST_FIRST))
                .isEqualTo(Pageable.unpaged());
    }

    @Test
    void toSpringPageableKeepsOnlySortablePropertiesAndEndsInTheId() {
        var sortable = Set.of("name", "id");

        assertThat(PageAdapter.toSpringPageable(PageRequest.of(3, 25,
                SortOrder.desc("secret"), SortOrder.desc("name"), SortOrder.asc("owner.name")), sortable))
                .isEqualTo(org.springframework.data.domain.PageRequest.of(3, 25,
                        Sort.by(Sort.Order.desc("name"), Sort.Order.asc("id"))));
        assertThat(PageAdapter.toSpringPageable(PageRequest.of(0, 5, SortOrder.desc("id")), sortable).getSort())
                .isEqualTo(Sort.by(Sort.Order.desc("id")));
        assertThat(PageAdapter.toSpringPageable(PageRequest.of(0, 5, SortOrder.asc("secret")), sortable).getSort())
                .isEqualTo(PageAdapter.NEWEST_FIRST);
        assertThat(PageAdapter.toSpringPageable(PageRequest.of(0, 5), sortable).getSort())
                .isEqualTo(PageAdapter.NEWEST_FIRST);
        assertThat(PageAdapter.toSpringPageable(null, sortable)).isEqualTo(Pageable.unpaged());
    }

    @Test
    void toPageResponseCopiesAllFields() {
        var springPage = new PageImpl<>(List.of("a", "b"),
                org.springframework.data.domain.PageRequest.of(1, 5), 11L);
        var response = PageAdapter.toPageResponse(springPage);
        assertThat(response.content()).containsExactly("a", "b");
        assertThat(response.page()).isEqualTo(1);
        assertThat(response.size()).isEqualTo(5);
        assertThat(response.totalElements()).isEqualTo(11L);
        assertThat(response.totalPages()).isEqualTo(springPage.getTotalPages());
    }
}
