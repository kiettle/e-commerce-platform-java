package com.ecommerce.platform.product.category.adapter.out.persistence;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import com.ecommerce.platform.product.ProductServiceApplication;
import com.ecommerce.platform.product.category.application.port.out.CategoryRepository;
import com.ecommerce.platform.product.category.domain.CategoryDraft;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class CategoryPersistenceIT {

    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18");

    @Test
    void emptyDatabaseAppliesTheMigrationOnceAcrossRestarts() {
        long categoryId;
        try (var context = startProduct()) {
            var jdbc = context.getBean(JdbcClient.class);
            assertMigrationApplied(jdbc);
            assertThat(jdbc.sql("select count(*) from categories").query(Long.class).single()).isZero();

            var draft = CategoryDraft.from("  Home\t Office  ", Optional.empty());
            var category = context.getBean(CategoryRepository.class).insert(draft);
            assertThat(category.id()).isPositive();
            assertThat(category.name()).isEqualTo("  Home\t Office  ");
            assertThat(category.slug()).isEqualTo("home-office");
            categoryId = category.id();
            assertPersistedCategory(jdbc, categoryId);
        }
        try (var context = startProduct()) {
            var jdbc = context.getBean(JdbcClient.class);
            assertMigrationApplied(jdbc);
            assertPersistedCategory(jdbc, categoryId);
        }
    }

    @Test
    void databaseEnforcesCategoryConstraints() {
        try (var context = startProduct()) {
            var jdbc = context.getBean(JdbcClient.class);
            jdbc.sql("insert into categories (name, slug, updated_at) values ('Name', 'taken', now())").update();

            assertSqlState(jdbc.sql("insert into categories (name, slug, updated_at) values ('Other', 'taken', now())"),
                "23505");
            assertSqlState(jdbc.sql("insert into categories (name, slug, updated_at) values ('Name', 'bad--slug', now())"),
                "23514");
            assertSqlState(jdbc.sql("insert into categories (id, name, slug, updated_at) values (0, 'Name', 'valid', now())"),
                "23514");
            assertSqlState(jdbc.sql("insert into categories (name, slug, updated_at) values (null, 'valid', now())"),
                "23502");
            assertSqlState(jdbc.sql("insert into categories (name, slug, updated_at) values ('Name', null, now())"),
                "23502");
            assertSqlState(jdbc.sql("insert into categories (name, slug, updated_at) values (?, 'valid', now())")
                .param("x".repeat(256)), "22001");

            assertThat(jdbc.sql("select count(*) from categories").query(Long.class).single()).isEqualTo(1L);
        }
    }

    private static void assertMigrationApplied(JdbcClient jdbc) {
        assertThat(jdbc.sql("select to_regclass('public.categories') is not null").query(Boolean.class).single())
            .isTrue();
        assertThat(jdbc.sql("select count(*) from flyway_schema_history where version = '1' and success")
            .query(Long.class).single()).isEqualTo(1L);
    }

    private static void assertPersistedCategory(JdbcClient jdbc, long id) {
        var expectedTime = Instant.parse("2026-01-01T12:00:00.123Z");
        var row = jdbc.sql("select name, slug, created_at, updated_at from categories where id = ?").param(id)
            .query((rs, rowNumber) -> new CategoryRow(rs.getString("name"), rs.getString("slug"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant()))
            .single();

        assertThat(row).isEqualTo(new CategoryRow("  Home\t Office  ", "home-office", expectedTime, expectedTime));
    }

    private static void assertSqlState(JdbcClient.StatementSpec statement, String sqlState) {
        assertThatThrownBy(statement::update).rootCause().isInstanceOfSatisfying(SQLException.class,
            failure -> assertThat(failure.getSQLState()).isEqualTo(sqlState));
    }

    private ConfigurableApplicationContext startProduct() {
        return new SpringApplicationBuilder(ProductServiceApplication.class, FixedClockConfiguration.class)
            .web(WebApplicationType.NONE)
            .run("--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.grpc.server.enabled=false");
    }

    private record CategoryRow(String name, String slug, Instant createdAt, Instant updatedAt) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-01-01T12:00:00.123456Z"), ZoneOffset.UTC);
        }
    }
}
