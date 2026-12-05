package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.clusterjam.catalog.application.products.CatalogProducts.Resource;
import com.clusterjam.catalog.application.security.CatalogAuthority;
import com.clusterjam.catalog.infrastructure.security.CatalogCursorCodec;
import com.clusterjam.catalog.infrastructure.security.CatalogJwtAuthorities;
import com.clusterjam.catalog.interfaces.http.admin.CatalogEtagProbe;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

@Tag("unit")
class CatalogSecurityAndCodecUnitTest {
    private static final String VALID_CURSOR_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void parsesStrongProductEtagTrimmingOuterSpaces() {
        UUID productId = UUID.randomUUID();
        String validTag = CatalogEtagProbe.tag(Resource.PRODUCT, productId, 4);

        int version = CatalogEtagProbe.requireVersion(List.of("  " + validTag + " "), Resource.PRODUCT, productId);

        assertEquals(4, version);
    }

    @Test
    void rejectsMissingIfMatchHeaderWith428() {
        UUID productId = UUID.randomUUID();

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> CatalogEtagProbe.requireVersion(null, Resource.PRODUCT, productId));

        assertEquals(HttpStatus.PRECONDITION_REQUIRED, error.getStatusCode());
    }

    @Test
    void rejectsMultipleIfMatchHeadersWith400() {
        UUID productId = UUID.randomUUID();
        String validTag = CatalogEtagProbe.tag(Resource.PRODUCT, productId, 1);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> CatalogEtagProbe.requireVersion(List.of(validTag, validTag), Resource.PRODUCT, productId));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void rejectsMalformedIfMatchHeaderWith400() {
        UUID productId = UUID.randomUUID();

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> CatalogEtagProbe.requireVersion(List.of("invalid"), Resource.PRODUCT, productId));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void rejectsWeakEtagWith412() {
        UUID productId = UUID.randomUUID();
        String weakTag = "W/" + CatalogEtagProbe.tag(Resource.PRODUCT, productId, 1);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> CatalogEtagProbe.requireVersion(List.of(weakTag), Resource.PRODUCT, productId));

        assertEquals(HttpStatus.PRECONDITION_FAILED, error.getStatusCode());
    }

    @Test
    void rejectsEtagForDifferentResourceTypeWith412() {
        UUID id = UUID.randomUUID();
        String productTag = CatalogEtagProbe.tag(Resource.PRODUCT, id, 1);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> CatalogEtagProbe.requireVersion(List.of(productTag), Resource.VARIANT, id));

        assertEquals(HttpStatus.PRECONDITION_FAILED, error.getStatusCode());
    }

    @Test
    void rejectsEtagForDifferentResourceIdWith412() {
        UUID productId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        String productTag = CatalogEtagProbe.tag(Resource.PRODUCT, productId, 1);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> CatalogEtagProbe.requireVersion(List.of(productTag), Resource.PRODUCT, otherId));

        assertEquals(HttpStatus.PRECONDITION_FAILED, error.getStatusCode());
    }

    @Test
    void returnsNullWhenCursorIsAbsent() {
        var codec = new CatalogCursorCodec(
            new MockEnvironment().withProperty("catalog.reads.cursor-key", VALID_CURSOR_KEY));

        UUID decoded = codec.decode(null, "products:20:{}");

        assertNull(decoded);
    }

    @Test
    void encodesAndDecodesCursorForMatchingScope() {
        var codec = new CatalogCursorCodec(
            new MockEnvironment().withProperty("catalog.reads.cursor-key", VALID_CURSOR_KEY));
        UUID lastId = UUID.randomUUID();
        String scope = "products:20:{\"name\":\"camisa\"}";

        String encoded = codec.encode(lastId, scope);
        UUID decoded = codec.decode(encoded, scope);

        assertEquals(lastId, decoded);
    }

    @Test
    void rejectsCursorDecodedUnderDifferentScopeWith422() {
        var codec = new CatalogCursorCodec(
            new MockEnvironment().withProperty("catalog.reads.cursor-key", VALID_CURSOR_KEY));
        String encoded = codec.encode(UUID.randomUUID(), "products:20:{\"name\":\"camisa\"}");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> codec.decode(encoded, "products:10:{\"name\":\"camisa\"}"));

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, error.getStatusCode());
    }

    @Test
    void rejectsTamperedCursorSignatureWith422() {
        var codec = new CatalogCursorCodec(
            new MockEnvironment().withProperty("catalog.reads.cursor-key", VALID_CURSOR_KEY));
        String scope = "products:20:{\"name\":\"camisa\"}";
        String encoded = codec.encode(UUID.randomUUID(), scope);
        String tampered = encoded.substring(0, encoded.length() - 2) + "AA";

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> codec.decode(tampered, scope));

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, error.getStatusCode());
    }

    @Test
    void returnsServiceUnavailableWhenCursorKeyIsShorterThan32Bytes() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
        var codec = new CatalogCursorCodec(new MockEnvironment().withProperty("catalog.reads.cursor-key", shortKey));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
            () -> codec.encode(UUID.randomUUID(), "products:20:{}"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
    }

    @Test
    void mapsClienteAppRoleToClientAuthority() {
        Jwt clientJwt = jwtWithRole("cliente");

        List<String> roles = CatalogJwtAuthorities.human(clientJwt).stream()
            .map(GrantedAuthority::getAuthority).toList();

        assertEquals(List.of(CatalogAuthority.CLIENT), roles);
    }

    @Test
    void mapsAdministradorAppRoleToAdminAuthority() {
        Jwt adminJwt = jwtWithRole("administrador");

        List<String> roles = CatalogJwtAuthorities.human(adminJwt).stream()
            .map(GrantedAuthority::getAuthority).toList();

        assertEquals(List.of(CatalogAuthority.ADMIN), roles);
    }

    @Test
    void returnsEmptyAuthoritiesForUnknownAppRole() {
        Jwt unknownJwt = jwtWithRole("supervisor");

        assertTrue(CatalogJwtAuthorities.human(unknownJwt).isEmpty());
    }

    @Test
    void returnsEmptyAuthoritiesWhenAppMetadataIsMissing() {
        Jwt noMetadataJwt = Jwt.withTokenValue("tok").header("alg", "RS256")
            .subject(UUID.randomUUID().toString())
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(60))
            .build();

        assertTrue(CatalogJwtAuthorities.human(noMetadataJwt).isEmpty());
    }

    private Jwt jwtWithRole(String role) {
        return Jwt.withTokenValue("tok").header("alg", "RS256")
            .subject(UUID.randomUUID().toString())
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(60))
            .claim("app_metadata", Map.of("app_role", role))
            .build();
    }
}
