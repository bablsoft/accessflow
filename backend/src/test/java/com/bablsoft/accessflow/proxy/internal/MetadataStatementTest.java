package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnReference;
import com.bablsoft.accessflow.proxy.internal.MetadataStatement.Kind;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MetadataStatementTest {

    @Test
    void aListingReferencesNoTableAndNoColumn() {
        var listing = new MetadataStatement(Kind.SHOW_TABLES, "shop", null, "ord%", true);

        assertThat(listing.listsTables()).isTrue();
        assertThat(listing.referencedTables()).isEmpty();
        assertThat(listing.referencedColumns()).isEmpty();
    }

    @Test
    void aTableStatementReferencesItsTableLowercasedAndEveryColumnOfIt() {
        var describe = new MetadataStatement(Kind.DESCRIBE, "Shop", "Orders", null, false);

        assertThat(describe.listsTables()).isFalse();
        assertThat(describe.referencedTables()).containsExactly("shop.orders");
        assertThat(describe.referencedColumns())
                .containsExactly(ColumnReference.wildcard(Set.of("shop.orders")));
    }

    @Test
    void anUnqualifiedTableIsABareReference() {
        var index = new MetadataStatement(Kind.SHOW_INDEX, null, "Orders", null, false);

        assertThat(index.referencedTables()).containsExactly("orders");
    }

    @Test
    void rendersAListingWithItsDatabaseAndABoundPattern() {
        assertThat(new MetadataStatement(Kind.SHOW_TABLES, null, null, null, false).render())
                .isEqualTo("SHOW TABLES");
        assertThat(new MetadataStatement(Kind.SHOW_TABLES, "App", null, null, true).render())
                .isEqualTo("SHOW FULL TABLES FROM `App`");

        var filtered = new MetadataStatement(Kind.SHOW_TABLES, "App", null, "ord%", false);
        assertThat(filtered.render()).isEqualTo("SHOW TABLES FROM `App` LIKE ?");
        assertThat(filtered.binds()).containsExactly("ord%");
    }

    @Test
    void rendersEveryTableStatementWithQuotedCasePreservedNames() {
        assertThat(new MetadataStatement(Kind.SHOW_COLUMNS, "Shop", "Orders", null, false).render())
                .isEqualTo("SHOW COLUMNS FROM `Shop`.`Orders`");
        assertThat(new MetadataStatement(Kind.SHOW_COLUMNS, null, "orders", "card%", true).render())
                .isEqualTo("SHOW FULL COLUMNS FROM `orders` LIKE ?");
        assertThat(new MetadataStatement(Kind.SHOW_INDEX, "my-db", "order-items", null, false).render())
                .isEqualTo("SHOW INDEX FROM `my-db`.`order-items`");
        assertThat(new MetadataStatement(Kind.SHOW_CREATE_TABLE, null, "select", null, false).render())
                .isEqualTo("SHOW CREATE TABLE `select`");
        assertThat(new MetadataStatement(Kind.DESCRIBE, "shop", "orders", null, false).render())
                .isEqualTo("DESCRIBE `shop`.`orders`");
    }

    @Test
    void aStatementWithoutAPatternBindsNothing() {
        assertThat(new MetadataStatement(Kind.DESCRIBE, null, "orders", null, false).binds()).isEmpty();
    }

    @Test
    void whatWasParsedRendersToTheCanonicalForm() {
        assertThat(MetadataStatementParser.parse("show fields in Orders in Shop like 'c%';")
                .orElseThrow().render())
                .isEqualTo("SHOW COLUMNS FROM `Shop`.`Orders` LIKE ?");
        assertThat(MetadataStatementParser.parse("show keys from orders").orElseThrow().render())
                .isEqualTo("SHOW INDEX FROM `orders`");
    }
}
