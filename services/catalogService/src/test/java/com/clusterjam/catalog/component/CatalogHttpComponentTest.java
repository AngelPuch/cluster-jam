package com.clusterjam.catalog.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.support.CatalogFixtures;
import com.clusterjam.catalog.support.CatalogFixtures.LocalJwksServer;
import com.clusterjam.catalog.support.CatalogTestContainers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("component")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "catalog.messaging.enabled=false",
        "catalog.outbox.enabled=false",
        "catalog.reservations.expiration-enabled=false",
        "catalog.photos.cleanup-delay-ms=3600000",
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=false"
    }
)
class CatalogHttpComponentTest {
    private static final LocalJwksServer JWKS = new LocalJwksServer();
    private static final Path OPENAPI_SNAPSHOT = Path.of("../../contracts/openapi/catalog/v1/openapi.json");
    private static final UUID ADMIN_ID = UUID.fromString("44444444-4444-4444-8444-444444444441");
    private static final UUID CLIENT_ID = UUID.fromString("44444444-4444-4444-8444-444444444442");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json = new JsonMapper();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
        registry.add("catalog.security.supabase-url", JWKS::origin);
    }

    @AfterAll
    static void stopJwks() {
        JWKS.close();
    }

    @BeforeEach
    void cleanDatabase() {
        CatalogTestContainers.resetDatabase();
    }

    @Test
    void adminCreatesProductReturning201AndExpectedData() throws Exception {
        String adminToken = adminToken();

        HttpResponse<String> response = bearer("POST", "/api/v1/admin/products", adminToken, null,
                "{\"typeId\":1,\"name\":\"Playera HTTP\",\"description\":\"Algodón peinado\"}");

        assertEquals(201, response.statusCode(), response.body());
        JsonNode body = json.readTree(response.body());
        assertEquals(1, body.get("typeId").asInt());
        assertEquals("Playera HTTP", body.get("name").asString());
        assertEquals("Algodón peinado", body.get("description").asString());
        assertEquals("DRAFT", body.get("status").asString());
        assertTrue(response.headers().firstValue("Location").orElseThrow().endsWith("/" + body.get("id").asString()));
        assertTrue(response.headers().firstValue("ETag").isPresent());
    }

    @Test
    void adminCreatesVariantAssociatedWithProduct() throws Exception {
        String adminToken = adminToken();
        HttpResponse<String> productResponse = bearer("POST", "/api/v1/admin/products", adminToken, null,
                "{\"typeId\":1,\"name\":\"Playera Variante\",\"description\":null}");
        String productPath = productResponse.headers().firstValue("Location").orElseThrow();
        String productId = json.readTree(productResponse.body()).get("id").asString();

        HttpResponse<String> response = bearer("POST", productPath + "/variants", adminToken, null,
                "{\"sizeId\":2,\"colorId\":1,\"sku\":\"HTTP-PLY-001\",\"basePriceCents\":29900}");

        assertEquals(201, response.statusCode(), response.body());
        JsonNode body = json.readTree(response.body());
        assertEquals(productId, body.get("productId").asString());
        assertEquals(2, body.get("sizeId").asInt());
        assertEquals(1, body.get("colorId").asInt());
        assertEquals("HTTP-PLY-001", body.get("sku").asString());
        assertEquals(29900L, body.get("basePriceCents").asLong());
        assertEquals("MXN", body.get("currency").asString());
        assertEquals("DRAFT", body.get("status").asString());
        assertTrue(response.headers().firstValue("ETag").isPresent());
    }

    @Test
    void clientFindsPublishedProductWithAvailableStock() throws Exception {
        CatalogFixtures.insertVariant(CatalogTestContainers.adminJdbc(), 1, 2, 1, "Playera Disponible",
                Status.PUBLISHED, Status.PUBLISHED, 29900L, 5, 1);
        String clientToken = clientToken();

        HttpResponse<String> response = bearer(
                "GET", "/api/v1/products?name=Playera%20Disponible", clientToken, null, null);

        assertEquals(200, response.statusCode(), response.body());
        JsonNode items = json.readTree(response.body()).get("items");
        assertEquals(1, items.size());
        assertEquals("Playera Disponible", items.get(0).get("name").asString());
        assertTrue(items.get(0).get("available").asBoolean());
    }

    @Test
    void repeatingInventoryAdjustmentWithSameKeyPreservesOriginalResultAndIncrementsStockOnce() throws Exception {
        var variant = CatalogFixtures.insertVariant(
                CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 29900L, 0, 0);
        String adminToken = adminToken();
        String key = UUID.randomUUID().toString();
        String body = "{\"quantityDelta\":5,\"reason\":\"Stock inicial\"}";

        HttpResponse<String> first = adjustInventory(variant.variantId().toString(), adminToken, key, body);
        HttpResponse<String> replay = adjustInventory(variant.variantId().toString(), adminToken, key, body);
        HttpResponse<String> balance = bearer(
                "GET", "/api/v1/admin/variants/" + variant.variantId() + "/inventory", adminToken, null, null);

        assertEquals(201, first.statusCode(), first.body());
        assertEquals("false", first.headers().firstValue("Idempotency-Replayed").orElseThrow());

        assertEquals(201, replay.statusCode(), replay.body());
        assertEquals("true", replay.headers().firstValue("Idempotency-Replayed").orElseThrow());
        assertEquals(json.readTree(first.body()), json.readTree(replay.body()));
        assertEquals(first.headers().firstValue("Location"), replay.headers().firstValue("Location"));
        assertEquals(5, json.readTree(balance.body()).get("physicalQuantity").asInt());
    }

    @Test
    void clientReceives403WhenAccessingAdminEndpoint() throws Exception {
        String clientToken = clientToken();

        HttpResponse<String> response = bearer("GET", "/api/v1/admin/products", clientToken, null, null);

        assertEquals(403, response.statusCode(), response.body());
    }

    @Test
    void internalVariantQueryWithoutApiKeyReturns401() throws Exception {
        var variant = CatalogFixtures.insertVariant(
                CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 29900L, 5, 0);

        HttpResponse<String> response = internalGet("/api/v1/internal/variants/" + variant.variantId(), null);

        assertEquals(401, response.statusCode(), response.body());
    }

    @Test
    void internalVariantQueryWithValidApiKeyReturnsCommerceData() throws Exception {
        var variant = CatalogFixtures.insertVariant(
                CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 29900L, 7, 2);

        HttpResponse<String> response = internalGet(
                "/api/v1/internal/variants/" + variant.variantId(), CatalogTestContainers.INTERNAL_API_KEY);

        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = json.readTree(response.body());
        assertTrue(body.get("published").asBoolean());
        assertEquals(5, body.get("commerce").get("availableQuantity").asInt());
        assertEquals(29900L, body.get("commerce").get("basePriceCents").asLong());
        assertEquals("MXN", body.get("commerce").get("currency").asString());
    }

    @Test
    void healthLiveReturns200Ok() throws Exception {
        HttpResponse<String> response = anonymousGet("/health/live");

        assertEquals(200, response.statusCode());
        assertEquals("{\"status\":\"ok\"}", response.body());
    }

    @Test
    void healthReadyReturns200OkWhenMigrationsAreApplied() throws Exception {
        HttpResponse<String> response = anonymousGet("/health/ready");

        assertEquals(200, response.statusCode());
        assertEquals("{\"status\":\"ok\"}", response.body());
    }

    @Test
    void unknownRouteReturnsProblemDetails404WithTraceId() throws Exception {
        HttpResponse<String> response = anonymousGet("/swagger-ui/non-existent.js");

        assertEquals(404, response.statusCode());
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElseThrow());
        JsonNode problem = json.readTree(response.body());
        assertEquals("NOT_FOUND", problem.get("code").asString());
        assertTrue(problem.get("traceId").asString().matches("[0-9a-f]{32}"));
    }

    @Test
    void openApiEndpointMatchesCommittedContractSnapshot() throws Exception {
        assertTrue(Files.isRegularFile(OPENAPI_SNAPSHOT));
        String expected = Files.readString(OPENAPI_SNAPSHOT).replace("\r\n", "\n");

        HttpResponse<String> response = anonymousGet("/openapi.json");

        assertEquals(200, response.statusCode());
        String actual = response.body().replace("\r\n", "\n").stripTrailing() + "\n";
        assertEquals(expected, actual);
    }

    private String adminToken() {
        return JWKS.issueHumanToken(ADMIN_ID, "administrador", Instant.now().plusSeconds(180));
    }

    private String clientToken() {
        return JWKS.issueHumanToken(CLIENT_ID, "cliente", Instant.now().plusSeconds(180));
    }

    private HttpResponse<String> bearer(String method, String path, String token, String ifMatch, String body)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token);
        if (ifMatch != null) {
            builder.header("If-Match", ifMatch);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> adjustInventory(String variantId, String token, String key, String body)
            throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/v1/admin/variants/" + variantId
                        + "/inventory/adjustments"))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> internalGet(String path, String apiKey) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .GET();
        if (apiKey != null) {
            builder.header("X-Api-Key", apiKey);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> anonymousGet(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
