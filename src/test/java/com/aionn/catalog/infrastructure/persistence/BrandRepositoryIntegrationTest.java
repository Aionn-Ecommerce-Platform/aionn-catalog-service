package com.aionn.catalog.infrastructure.persistence;

import com.aionn.contracts.event.IntegrationEvent;
import com.aionn.platform.infrastructure.outbox.OutboxEventStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.aionn.catalog.infrastructure.persistence.entity.BrandEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the JPA repository against real PostgreSQL with the production Flyway migrations, and
 * checks that the shared outbox/inbox tables are migrated on this service's own database.
 */
@DataJpaTest
@Testcontainers
@EntityScan("com.aionn.catalog.infrastructure.persistence.entity")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BrandRepositoryIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");

    @SuppressWarnings("resource")
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("catalog_it")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations", () -> "classpath:db");
    }

    @Autowired
    private com.aionn.catalog.infrastructure.persistence.repository.brand.BrandRepository repository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void savesAndSearchesBrandsOnMigratedPostgres() {
        BrandEntity entity = BrandEntity.builder()
                .brandId("brand-1").name("Aionn Brand").status("ACTIVE").version(0L).build();

        repository.saveAndFlush(entity);

        assertThat(repository.findById("brand-1")).isPresent();
        assertThat(repository.existsByNameIgnoreCase("aionn brand")).isTrue();
        Page<BrandEntity> page = repository.search("aionn%", "ACTIVE", PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().get(0).getBrandId()).isEqualTo("brand-1");
    }

    @Test
    void outboxAndInboxTablesAreMigratedOnThisServiceDatabase() {
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        OutboxEventStore store = new OutboxEventStore(jdbcTemplate, mapper);
        SmokeEvent event = new SmokeEvent("evt-smoke", NOW);
        store.append(event);
        store.append(event);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE event_id = ?", Long.class, "evt-smoke"))
                .isEqualTo(1);
        assertThat(insertInbox("consumer-1", "evt-smoke")).isEqualTo(1);
        assertThat(insertInbox("consumer-1", "evt-smoke")).isZero();
    }

    private int insertInbox(String consumerId, String eventId) {
        return jdbcTemplate.update(
                "INSERT INTO event_inbox (consumer_id, event_id) VALUES (?, ?) "
                        + "ON CONFLICT (consumer_id, event_id) DO NOTHING", consumerId, eventId);
    }

    private record SmokeEvent(String eventId, Instant occurredAt) implements IntegrationEvent {
    }
}
