package com.clusterjam.catalog.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;

import com.clusterjam.catalog.application.ports.CatalogReadCursors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class CatalogCursorCodec implements CatalogReadCursors {

    public static final int MAX_CURSOR_LENGTH = 512;

    private static final String CURSOR_VERSION = "1";
    private static final int EXPECTED_FIELD_COUNT = 3;
    private static final int MIN_KEY_BYTES = 32;
    private static final String PROPERTY_CURSOR_KEY = "catalog.reads.cursor-key";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String DIGEST_ALGORITHM = "SHA-256";
    private static final Pattern CURSOR_FORMAT_PATTERN = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    private final Environment environment;

    public CatalogCursorCodec(Environment environment) {
        this.environment = environment;
    }

    @Override
    public UUID decode(String cursor, String scope) {
        if (cursor == null) {
            return null;
        }
        if (cursor.length() > MAX_CURSOR_LENGTH || !CURSOR_FORMAT_PATTERN.matcher(cursor).matches()) {
            throw invalid();
        }
        try {
            String[] parts = cursor.split("\\.");
            byte[] body = Base64.getUrlDecoder().decode(parts[0]);
            byte[] signature = Base64.getUrlDecoder().decode(parts[1]);
            if (!MessageDigest.isEqual(sign(body), signature)) {
                throw invalid();
            }
            String[] fields = new String(body, StandardCharsets.UTF_8).split("\\|");
            if (fields.length != EXPECTED_FIELD_COUNT || !CURSOR_VERSION.equals(fields[0])
                || !hash(scope).equals(fields[2])) {
                throw invalid();
            }
            UUID id = UUID.fromString(fields[1]);
            if (!id.toString().equals(fields[1])) {
                throw invalid();
            }
            return id;
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    @Override
    public String encode(UUID last, String scope) {
        byte[] bytes = (CURSOR_VERSION + "|" + last + "|" + hash(scope)).getBytes(StandardCharsets.UTF_8);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "."
            + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(bytes));
    }

    private byte[] sign(byte[] data) {
        try {
            byte[] key = Base64.getDecoder().decode(environment.getProperty(PROPERTY_CURSOR_KEY, ""));
            if (key.length < MIN_KEY_BYTES) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
            return mac.doFinal(data);
        } catch (java.security.GeneralSecurityException | IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private String hash(String scope) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance(DIGEST_ALGORITHM)
                    .digest(scope.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
    }
}
