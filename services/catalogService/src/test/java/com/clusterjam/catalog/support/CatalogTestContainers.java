package com.clusterjam.catalog.support;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

public final class CatalogTestContainers {
    public static final String DB_NAME = "catalogo_db";
    public static final String APP_USER = "app_catalogo";
    public static final String APP_PASSWORD = "catalog-test-app-password";
    public static final String MIGRATOR_USER = "migrator_catalogo";
    public static final String MIGRATOR_PASSWORD = "catalog-test-migrator-password";
    public static final String CURSOR_KEY = Base64.getEncoder().encodeToString(
        "catalog-test-cursor-key-32-bytes".getBytes(StandardCharsets.UTF_8));
    public static final String INTERNAL_API_KEY = "catalog-test-internal-api-key";
    public static final String RABBIT_VHOST = "clusterjam";
    public static final String RABBIT_CONSUMER_USER = "catalog-consumer";
    public static final String RABBIT_CONSUMER_PASSWORD = "catalog-test-consumer-password";
    public static final String ORDERS_QUEUE = "orders.checkout.v1";
    public static final String COMMANDS_DLQ = "catalog.commands.v1.dlq";

    private static final String POSTGRES_IMAGE = "postgres:18.7-bookworm";
    private static final String RABBIT_IMAGE = "rabbitmq:4.3.6-management";
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5))
        .build();

    private static PostgreSQLContainer postgres;
    private static DataSource adminDataSource;
    private static JdbcTemplate adminJdbc;
    private static RabbitMQContainer rabbit;

    private CatalogTestContainers() {
    }

    public static synchronized void ensurePostgresStarted() {
        if (postgres != null) {
            return;
        }
        requireDocker();
        var container = new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE))
            .withDatabaseName(DB_NAME)
            .withUsername("postgres")
            .withPassword("catalog-test-superuser");
        container.start();
        bootstrapRolesAndSchema(container);
        runFlywayMigrations(container);
        adminDataSource = new DriverManagerDataSource(container.getJdbcUrl(), MIGRATOR_USER, MIGRATOR_PASSWORD);
        adminJdbc = new JdbcTemplate(adminDataSource);
        postgres = container;
    }

    public static synchronized void ensureRabbitStarted() {
        if (rabbit != null) {
            return;
        }
        requireDocker();
        var container = new RabbitMQContainer(DockerImageName.parse(RABBIT_IMAGE));
        container.start();
        provisionRabbitTopology(container);
        rabbit = container;
    }

    public static void registerPostgres(DynamicPropertyRegistry registry) {
        ensurePostgresStarted();
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", () -> APP_USER);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("catalog.environment", () -> "test");
        registry.add("catalog.reads.cursor-key", () -> CURSOR_KEY);
        registry.add("catalog.security.internal-api-key", () -> INTERNAL_API_KEY);
        registry.add("catalog.security.supabase-url", () -> "https://catalog-test.supabase.co");
    }

    public static void registerRabbit(DynamicPropertyRegistry registry) {
        ensureRabbitStarted();
        registry.add("spring.rabbitmq.host", rabbit::getHost);
        registry.add("spring.rabbitmq.port", () -> Integer.toString(rabbit.getAmqpPort()));
        registry.add("spring.rabbitmq.virtual-host", () -> RABBIT_VHOST);
        registry.add("spring.rabbitmq.username", () -> RABBIT_CONSUMER_USER);
        registry.add("spring.rabbitmq.password", () -> RABBIT_CONSUMER_PASSWORD);
        registry.add("spring.rabbitmq.ssl.enabled", () -> "false");
    }

    public static JdbcTemplate adminJdbc() {
        ensurePostgresStarted();
        return adminJdbc;
    }

    public static DataSource adminDataSource() {
        ensurePostgresStarted();
        return adminDataSource;
    }

    public static String jdbcUrl() {
        ensurePostgresStarted();
        return postgres.getJdbcUrl();
    }

    public static void resetDatabase() {
        adminJdbc().execute("""
            TRUNCATE app.detalle_reserva,
                     app.reserva,
                     app.inbox_catalogo,
                     app.outbox_catalogo,
                     app.idempotencia_ajuste,
                     app.movimiento_inventario,
                     app.inventario,
                     app.auditoria_local,
                     app.foto_limpieza,
                     app.foto_producto,
                     app.variante,
                     app.producto
            CASCADE
            """);
    }

    public static ConnectionFactory adminRabbitConnectionFactory() {
        ensureRabbitStarted();
        var factory = new ConnectionFactory();
        factory.setHost(rabbit.getHost());
        factory.setPort(rabbit.getAmqpPort());
        factory.setVirtualHost(RABBIT_VHOST);
        factory.setUsername(rabbit.getAdminUsername());
        factory.setPassword(rabbit.getAdminPassword());
        factory.setConnectionTimeout(3000);
        return factory;
    }

    public static void purgeRabbitQueues() {
        try (var connection = adminRabbitConnectionFactory().newConnection();
             Channel channel = connection.createChannel()) {
            channel.queuePurge("catalog.commands.v1");
            channel.queuePurge(COMMANDS_DLQ);
            channel.queuePurge(ORDERS_QUEUE);
        } catch (Exception failure) {
            throw new IllegalStateException("No se pudieron limpiar las colas de RabbitMQ", failure);
        }
    }

    private static void requireDocker() {
        if (!DockerClientFactory.instance().isDockerAvailable()) {
            throw new IllegalStateException(
                "Docker no está disponible o no está en ejecución. "
                + "Inicia Docker para ejecutar las pruebas de integración y componente de catalogService.");
        }
    }

    private static void bootstrapRolesAndSchema(PostgreSQLContainer container) {
        try (Connection connection = DriverManager.getConnection(
                container.getJdbcUrl(), container.getUsername(), container.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE ROLE " + MIGRATOR_USER
                + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"
                + MIGRATOR_PASSWORD + "'");
            statement.execute("CREATE ROLE " + APP_USER
                + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"
                + APP_PASSWORD + "'");
            statement.execute("REVOKE ALL ON DATABASE " + DB_NAME + " FROM PUBLIC");
            statement.execute("GRANT CONNECT ON DATABASE " + DB_NAME
                + " TO " + MIGRATOR_USER + ", " + APP_USER);
            statement.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC");
            statement.execute("CREATE SCHEMA app AUTHORIZATION " + MIGRATOR_USER);
            statement.execute("GRANT USAGE ON SCHEMA app TO " + APP_USER);
            statement.execute("ALTER ROLE " + MIGRATOR_USER + " IN DATABASE " + DB_NAME
                + " SET search_path = pg_catalog, app");
            statement.execute("ALTER ROLE " + APP_USER + " IN DATABASE " + DB_NAME
                + " SET search_path = pg_catalog, app");
            statement.execute("ALTER ROLE " + APP_USER + " IN DATABASE " + DB_NAME
                + " SET lock_timeout = '500ms'");
            statement.execute("ALTER ROLE " + APP_USER + " IN DATABASE " + DB_NAME
                + " SET statement_timeout = '1500ms'");
        } catch (SQLException failure) {
            throw new IllegalStateException("Error al inicializar roles y esquema de PostgreSQL", failure);
        }
    }

    private static void runFlywayMigrations(PostgreSQLContainer container) {
        Flyway flyway = Flyway.configure()
            .dataSource(container.getJdbcUrl(), MIGRATOR_USER, MIGRATOR_PASSWORD)
            .defaultSchema("app")
            .schemas("app")
            .locations("filesystem:src/main/java/com/clusterjam/catalog/infrastructure/database/migrations")
            .createSchemas(false)
            .cleanDisabled(true)
            .baselineOnMigrate(false)
            .validateMigrationNaming(true)
            .load();
        flyway.migrate();
        flyway.validate();
    }

    private static void provisionRabbitTopology(RabbitMQContainer container) {
        String baseUrl = container.getHttpUrl() + "/api";
        String auth = Base64.getEncoder().encodeToString(
            (container.getAdminUsername() + ":" + container.getAdminPassword()).getBytes(StandardCharsets.UTF_8));
        waitForRabbitManagementApi(baseUrl, auth);

        rabbitApi(baseUrl, auth, "PUT", "/vhosts/" + RABBIT_VHOST, Map.of("default_queue_type", "classic"));
        rabbitApi(baseUrl, auth, "PUT", "/permissions/" + RABBIT_VHOST + "/" + encode(container.getAdminUsername()),
            Map.of("configure", ".*", "write", ".*", "read", ".*"));

        for (var exchange : Map.of(
            "catalog.commands", "topic",
            "catalog.events", "topic",
            "clusterjam.dlx", "direct").entrySet()) {
            rabbitApi(baseUrl, auth, "PUT", "/exchanges/" + RABBIT_VHOST + "/" + exchange.getKey(), Map.of(
                "type", exchange.getValue(),
                "durable", true,
                "auto_delete", false,
                "internal", false,
                "arguments", Map.of()));
        }

        for (String queue : List.of("catalog.commands.v1", COMMANDS_DLQ, ORDERS_QUEUE)) {
            rabbitApi(baseUrl, auth, "PUT", "/queues/" + RABBIT_VHOST + "/" + queue, Map.of(
                "durable", true,
                "auto_delete", false,
                "arguments", Map.of()));
        }

        rabbitApi(baseUrl, auth, "PUT", "/policies/" + RABBIT_VHOST + "/catalog-reservations-dlq", Map.of(
            "pattern", "^catalog\\.commands\\.v1$",
            "apply-to", "queues",
            "priority", 1,
            "definition", Map.of(
                "dead-letter-exchange", "clusterjam.dlx",
                "dead-letter-routing-key", "catalog.commands.v1")));

        for (List<String> binding : List.of(
            List.of("catalog.commands", "catalog.commands.v1", "cmd.catalog.reserve-stock.v1"),
            List.of("catalog.commands", "catalog.commands.v1", "cmd.catalog.confirm-reservation.v1"),
            List.of("catalog.commands", "catalog.commands.v1", "cmd.catalog.release-reservation.v1"),
            List.of("catalog.commands", "catalog.commands.v1", "cmd.catalog.consume-stock.v1"),
            List.of("catalog.events", ORDERS_QUEUE, "catalog.inventory.reservation-created.v1"),
            List.of("catalog.events", ORDERS_QUEUE, "catalog.inventory.reservation-rejected.v1"),
            List.of("catalog.events", ORDERS_QUEUE, "catalog.inventory.reservation-confirmed.v1"),
            List.of("catalog.events", ORDERS_QUEUE, "catalog.inventory.reservation-released.v1"),
            List.of("catalog.events", ORDERS_QUEUE, "catalog.inventory.reservation-expired.v1"),
            List.of("catalog.events", ORDERS_QUEUE, "catalog.inventory.stock-consumed.v1"),
            List.of("clusterjam.dlx", COMMANDS_DLQ, "catalog.commands.v1"))) {
            rabbitApi(baseUrl, auth, "POST",
                "/bindings/" + RABBIT_VHOST + "/e/" + binding.get(0) + "/q/" + binding.get(1),
                Map.of("routing_key", binding.get(2), "arguments", Map.of()));
        }

        rabbitApi(baseUrl, auth, "PUT", "/users/" + RABBIT_CONSUMER_USER,
            Map.of("password", RABBIT_CONSUMER_PASSWORD, "tags", ""));
        rabbitApi(baseUrl, auth, "PUT", "/permissions/" + RABBIT_VHOST + "/" + RABBIT_CONSUMER_USER,
            Map.of(
                "configure", "^$",
                "write", "^catalog\\.events$",
                "read", "^catalog\\.commands\\.v1$"));
    }

    private static void waitForRabbitManagementApi(String baseUrl, String auth) {
        for (int attempt = 1; attempt <= 20; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/overview"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Basic " + auth)
                    .GET()
                    .build();
                HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    return;
                }
            } catch (IOException | InterruptedException ignored) {
                if (ignored instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrumpido esperando Management API de RabbitMQ", ignored);
                }
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrumpido esperando Management API de RabbitMQ", interrupted);
            }
        }
        throw new IllegalStateException("RabbitMQ Management API no respondió a tiempo");
    }

    private static void rabbitApi(String baseUrl, String auth, String method, String path, Object body) {
        try {
            byte[] payload = JSON.writeValueAsBytes(body);
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Basic " + auth)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("RabbitMQ API " + method + " " + path
                    + " respondió " + response.statusCode() + ": " + response.body());
            }
        } catch (IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Fallo al aprovisionar RabbitMQ en " + path, failure);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
