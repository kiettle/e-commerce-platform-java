package com.ecommerce.platform.order;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class OrderPersistenceIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18");

    @Test
    void emptyDatabaseInitializesSchemaAndRestartKeepsOneHistoryEntry() {
        assertSchemaInitialized();
        assertSchemaInitialized();
    }

    private void assertSchemaInitialized() {
        try (var context = new SpringApplicationBuilder(OrderServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run("--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                    "--spring.datasource.username=" + POSTGRES.getUsername(),
                    "--spring.datasource.password=" + POSTGRES.getPassword(),
                    "--spring.flyway.locations=classpath:db/phase0-fixture",
                    "--spring.grpc.server.enabled=false")) {
            var jdbc = context.getBean(JdbcClient.class);
            assertThat(jdbc.sql("select count(*) from flyway_schema_history where version = '1' and success")
                .query(Long.class).single()).isEqualTo(1L);
            assertThat(jdbc.sql("""
                    select exists (
                        select 1
                        from information_schema.tables
                        where table_schema = current_schema()
                          and table_name = 'phase_zero_fixture'
                    )
                    """)
                .query(Boolean.class).single()).isTrue();
        }
    }
}
