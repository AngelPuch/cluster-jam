package com.clusterjam.catalog.support;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.Command;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveLine;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import com.sun.net.httpserver.HttpServer;
import org.springframework.jdbc.core.JdbcOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class CatalogFixtures {
    private static final JsonMapper JSON = new JsonMapper();

    private CatalogFixtures() {
    }

    public record VariantFixture(UUID productId, UUID variantId, String sku, long priceCents) {
    }

    public record DeliveredAmqpMessage(
        String exchange,
        String routingKey,
        String messageId,
        String correlationId,
        String type,
        Integer deliveryMode,
        JsonNode body
    ) {
    }

    public static byte[] imageBytes(String format, int width, int height) {
        try {
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
                graphics.setColor(Color.DARK_GRAY);
                graphics.fillRect(0, 0, width, height);
            } finally {
                graphics.dispose();
            }
            var output = new ByteArrayOutputStream();
            ImageIO.write(image, format, output);
            return output.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("No se pudo generar imagen de prueba", failure);
        }
    }

    public static VariantFixture insertVariant(
        JdbcOperations jdbc, Status productStatus, Status variantStatus, long priceCents, int physical, int reserved
    ) {
        return insertVariant(jdbc, 1, 1, 1, "Producto " + UUID.randomUUID().toString().substring(0, 8),
            productStatus, variantStatus, priceCents, physical, reserved);
    }

    public static VariantFixture insertVariant(
        JdbcOperations jdbc, int typeId, int sizeId, int colorId, String productName,
        Status productStatus, Status variantStatus, long priceCents, int physical, int reserved
    ) {
        UUID productId = UUID.randomUUID();
        UUID variantId = UUID.randomUUID();
        String sku = "SKU-" + variantId.toString().substring(0, 8).toUpperCase();
        jdbc.update("""
            INSERT INTO app.producto(id, tipo_prenda_id, nombre, estado)
            VALUES (?, ?, ?, ?)
            """, productId, (short) typeId, productName, toDbStatus(productStatus));
        jdbc.update("""
            INSERT INTO app.variante(id, producto_id, talla_id, color_id, sku, precio_base_centavos, estado)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """, variantId, productId, (short) sizeId, (short) colorId, sku, priceCents, toDbStatus(variantStatus));
        jdbc.update("""
            INSERT INTO app.inventario(variante_id, stock_fisico, stock_reservado)
            VALUES (?, ?, ?)
            """, variantId, physical, reserved);
        return new VariantFixture(productId, variantId, sku, priceCents);
    }

    public static UUID insertAdditionalVariant(
        JdbcOperations jdbc, UUID productId, int sizeId, int colorId,
        Status variantStatus, long priceCents, int physical, int reserved
    ) {
        UUID variantId = UUID.randomUUID();
        String sku = "SKU-" + variantId.toString().substring(0, 8).toUpperCase();
        jdbc.update("""
            INSERT INTO app.variante(id, producto_id, talla_id, color_id, sku, precio_base_centavos, estado)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """, variantId, productId, (short) sizeId, (short) colorId, sku, priceCents, toDbStatus(variantStatus));
        jdbc.update("""
            INSERT INTO app.inventario(variante_id, stock_fisico, stock_reservado)
            VALUES (?, ?, ?)
            """, variantId, physical, reserved);
        return variantId;
    }

    public static ReserveCommand reserveCommand(
        UUID orderId, Instant quoteValidUntil, List<ReserveLine> lines
    ) {
        return new ReserveCommand(
            UUID.randomUUID(),
            ReservationMessages.RESERVE,
            orderId,
            Instant.now(),
            new ReserveData(quoteValidUntil, lines));
    }

    public static void publishCommand(ConnectionFactory factory, Command command) {
        publishRawCommand(factory, command.type(), command.messageId().toString(),
            command.orderId().toString(), command.type(), JSON.writeValueAsBytes(command));
    }

    public static void publishRawCommand(
        ConnectionFactory factory, String routingKey, String messageId,
        String correlationId, String type, byte[] body
    ) {
        try (var connection = factory.newConnection(); Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            var properties = new AMQP.BasicProperties.Builder()
                .contentType("application/json")
                .deliveryMode(2)
                .messageId(messageId)
                .correlationId(correlationId)
                .type(type)
                .build();
            channel.basicPublish(ReservationMessages.COMMANDS_EXCHANGE, routingKey, true, properties, body);
            channel.waitForConfirmsOrDie(5000);
        } catch (Exception failure) {
            throw new IllegalStateException("No se pudo publicar comando AMQP", failure);
        }
    }

    public static List<DeliveredAmqpMessage> drainQueue(ConnectionFactory factory, String queueName) {
        try (var connection = factory.newConnection(); Channel channel = connection.createChannel()) {
            return drainQueue(channel, queueName);
        } catch (Exception failure) {
            throw new IllegalStateException("No se pudo leer cola AMQP " + queueName, failure);
        }
    }

    public static List<DeliveredAmqpMessage> drainQueue(Channel channel, String queueName) {
        var result = new ArrayList<DeliveredAmqpMessage>();
        try {
            while (true) {
                GetResponse response = channel.basicGet(queueName, true);
                if (response == null) {
                    return result;
                }
                var props = response.getProps();
                JsonNode parsedBody;
                try {
                    parsedBody = JSON.readTree(response.getBody());
                } catch (RuntimeException nonJson) {
                    parsedBody = JSON.nullNode();
                }
                result.add(new DeliveredAmqpMessage(
                    response.getEnvelope().getExchange(),
                    response.getEnvelope().getRoutingKey(),
                    props.getMessageId(),
                    props.getCorrelationId(),
                    props.getType(),
                    props.getDeliveryMode(),
                    parsedBody));
            }
        } catch (Exception failure) {
            throw new IllegalStateException("No se pudo leer cola AMQP " + queueName, failure);
        }
    }

    private static String toDbStatus(Status status) {
        return switch (status) {
            case DRAFT -> "BORRADOR";
            case PUBLISHED -> "PUBLICADO";
            case RETIRED -> "RETIRADO";
        };
    }

    public static final class LocalJwksServer implements AutoCloseable {
        private final RSAKey rsaKey;
        private final HttpServer server;

        public LocalJwksServer() {
            try {
                this.rsaKey = new RSAKeyGenerator(2048).keyID("catalog-test-key").generate();
                byte[] jwksBody = new JWKSet(rsaKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                this.server.createContext("/auth/v1/.well-known/jwks.json", exchange -> {
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, jwksBody.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(jwksBody);
                    }
                });
                this.server.start();
            } catch (Exception failure) {
                throw new IllegalStateException("No se pudo iniciar servidor JWKS local", failure);
            }
        }

        public String origin() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        public String issueHumanToken(UUID subject, String appRole, Instant expiresAt) {
            try {
                String issuer = origin() + "/auth/v1";
                var claims = new JWTClaimsSet.Builder()
                    .subject(subject.toString())
                    .issuer(issuer)
                    .audience("authenticated")
                    .expirationTime(Date.from(expiresAt))
                    .claim("role", "authenticated")
                    .claim("is_anonymous", false)
                    .claim("app_metadata", Map.of("app_role", appRole))
                    .build();
                var jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build(), claims);
                jwt.sign(new RSASSASigner(rsaKey));
                return jwt.serialize();
            } catch (Exception failure) {
                throw new IllegalStateException("No se pudo firmar JWT de prueba", failure);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
