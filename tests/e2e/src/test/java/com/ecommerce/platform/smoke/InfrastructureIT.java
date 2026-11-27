package com.ecommerce.platform.smoke;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

class InfrastructureIT {

    private static final String KAFKA_BOOTSTRAP = "127.0.0.1:9094";
    private static final String KEYCLOAK_ISSUER = "http://localhost:8080/realms/ecommerce";
    private static final String POSTGRES_URL = "jdbc:postgresql://127.0.0.1:55432/";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @ParameterizedTest
    @ValueSource(strings = {"product", "inventory", "cart", "order", "keycloak"})
    void databaseAcceptsItsOwnRole(String service) throws SQLException {
        String database = service + "_db";
        String role = service + "_app";
        String passwordVariable = service.toUpperCase(Locale.ROOT) + "_DB_PASSWORD";
        String password = System.getenv(passwordVariable);
        assertThat(password).as("%s is exported", passwordVariable).isNotBlank();

        try (var connection = DriverManager.getConnection(POSTGRES_URL + database, role, password);
             var statement = connection.createStatement();
             var result = statement.executeQuery("select current_database(), current_user")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getString(1)).isEqualTo(database);
            assertThat(result.getString(2)).isEqualTo(role);
        }
    }

    @Test
    void orderRoleCannotConnectToProductDatabase() {
        String password = System.getenv("ORDER_DB_PASSWORD");
        assertThat(password).as("ORDER_DB_PASSWORD is exported").isNotBlank();

        assertThatExceptionOfType(SQLException.class)
            .isThrownBy(() -> {
                try (var connection = DriverManager.getConnection(POSTGRES_URL + "product_db", "order_app", password)) {
                    assertThat(connection.isValid(5)).isTrue();
                }
            })
            .satisfies(error -> assertThat(error.getSQLState()).isEqualTo("42501"));
    }

    @Test
    void keycloakPublishesDiscoveryAndSigningKeys() throws Exception {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var discovery = getJson(client, KEYCLOAK_ISSUER + "/.well-known/openid-configuration");
            assertThat(discovery.path("issuer").asString()).isEqualTo(KEYCLOAK_ISSUER);
            String jwksUri = KEYCLOAK_ISSUER + "/protocol/openid-connect/certs";
            assertThat(discovery.path("jwks_uri").asString()).isEqualTo(jwksUri);
            assertThat(getJson(client, jwksUri).path("keys").size()).isPositive();
        }
    }

    @Test
    void kafkaDeliversPublishedMessageToHostConsumer() throws Exception {
        String topic = "phase0-smoke-" + UUID.randomUUID();
        Map<String, Object> broker = Map.of("bootstrap.servers", KAFKA_BOOTSTRAP);

        try (var admin = Admin.create(broker)) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(15, TimeUnit.SECONDS);
            try (var producer = new KafkaProducer<>(broker, new StringSerializer(), new StringSerializer());
                 var consumer = new KafkaConsumer<>(
                     Map.of("bootstrap.servers", KAFKA_BOOTSTRAP, ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false),
                     new StringDeserializer(), new StringDeserializer())) {
                producer.send(new ProducerRecord<>(topic, "smoke", "phase-zero")).get(15, TimeUnit.SECONDS);

                var partition = new TopicPartition(topic, 0);
                consumer.assign(List.of(partition));
                consumer.seek(partition, 0);
                await().pollInSameThread().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                    assertThat(consumer.poll(Duration.ofMillis(500)))
                        .extracting(ConsumerRecord::value)
                        .containsExactly("phase-zero"));
            } finally {
                admin.deleteTopics(List.of(topic)).all().get(15, TimeUnit.SECONDS);
            }
        }
    }

    private JsonNode getJson(HttpClient client, String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body());
    }
}
