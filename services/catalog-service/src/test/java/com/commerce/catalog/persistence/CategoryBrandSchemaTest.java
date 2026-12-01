package com.commerce.catalog.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(
        properties = {
            // ./dev exports the local setting, and it must not change this test.
            "commerce.local-bearer.enabled=false",
            "CATALOG_IDEMPOTENCY_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@Testcontainers(disabledWithoutDocker = true)
class CategoryBrandSchemaTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void foundationMarkerTableIsRemoved() {
        Integer tables = jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_name = 'catalog_foundation_marker'",
                Integer.class);

        assertThat(tables).isZero();
    }

    @Test
    void seedHasSixMainCategoriesAndBagsHasNoSubcategory() {
        List<String> mainCategories =
                jdbc.queryForList("select name from category where parent_id is null order by name", String.class);
        Integer bagsChildren = jdbc.queryForObject(
                "select count(*) from category c join category p on c.parent_id = p.id where p.name = 'Bags'",
                Integer.class);

        assertThat(mainCategories)
                .containsExactlyInAnyOrder(
                        "Footwear", "Clothing", "Bags", "Mobile Phones", "Home Electronics", "Home and Kitchen");
        assertThat(bagsChildren).isZero();
    }

    @Test
    void runningHasFootwearAsParent() {
        String parent = jdbc.queryForObject(
                "select p.name from category c join category p on c.parent_id = p.id where c.name = 'Running'",
                String.class);

        assertThat(parent).isEqualTo("Footwear");
    }

    @Test
    void seedHasTheNineApprovedBrands() {
        List<String> brands = jdbc.queryForList("select name from brand", String.class);

        assertThat(brands)
                .containsExactlyInAnyOrder(
                        "Stridewell",
                        "On",
                        "Northtrail",
                        "Urban Loom",
                        "Zentriq",
                        "Novacell",
                        "Lumora",
                        "Echovale",
                        "Hearthline");
    }

    @Test
    void thirdCategoryLevelIsRejected() {
        UUID running = categoryId("Running");

        assertThatThrownBy(() -> insertCategory(UUID.randomUUID(), running, "Trail running"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unknownParentIsRejected() {
        assertThatThrownBy(() -> insertCategory(UUID.randomUUID(), UUID.randomUUID(), "Orphan"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void duplicateBrandNameIsRejected() {
        assertThatThrownBy(
                        () -> jdbc.update("insert into brand (id, name) values (?, 'Stridewell')", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void blankBrandNameIsRejected() {
        assertThatThrownBy(() -> jdbc.update("insert into brand (id, name) values (?, '   ')", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID categoryId(String name) {
        return Objects.requireNonNull(jdbc.queryForObject("select id from category where name = ?", UUID.class, name));
    }

    private void insertCategory(UUID id, UUID parentId, String name) {
        jdbc.update("insert into category (id, parent_id, name) values (?, ?, ?)", id, parentId, name);
    }
}
