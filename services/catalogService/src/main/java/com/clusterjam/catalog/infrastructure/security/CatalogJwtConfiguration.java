package com.clusterjam.catalog.infrastructure.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.text.ParseException;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

import com.clusterjam.catalog.infrastructure.config.CatalogProperties;
import com.clusterjam.catalog.infrastructure.config.CatalogSecurityProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.RemoteKeySourceException;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestTemplate;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CatalogSecurityProperties.class)
public class CatalogJwtConfiguration {

    private static final Duration CLOCK_SKEW = Duration.ofSeconds(10);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_TOKEN_LENGTH = 12_000;
    private static final int MAX_KID_LENGTH = 256;
    private static final String ENV_SUPABASE_URL = "SUPABASE_URL";
    private static final String AUTH_PATH = "/auth/v1";
    private static final String JWKS_PATH = "/.well-known/jwks.json";
    private static final String AUDIENCE_AUTHENTICATED = "authenticated";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_IS_ANONYMOUS = "is_anonymous";
    private static final String SCHEME_HTTPS = "https";
    private static final String SCHEME_HTTP = "http";
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");
    private static final String INVALID_ACCESS_TOKEN = "Invalid access token.";
    private static final OAuth2Error INVALID_CLAIMS = new OAuth2Error("invalid_token");
    private static final String UUID_PATTERN =
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    @Bean
    JwtDecoder humanJwtDecoder(CatalogSecurityProperties settings, CatalogProperties properties) {
        if (settings.supabaseUrl().isBlank()) {
            if (!isLocal(properties)) {
                throw new IllegalArgumentException(ENV_SUPABASE_URL + " is required.");
            }
            return disabledDecoder();
        }
        String issuer = trustedOrigin(settings.supabaseUrl(), properties, ENV_SUPABASE_URL) + AUTH_PATH;
        return decoder(issuer, AUDIENCE_AUTHENTICATED, this::humanClaims);
    }

    private JwtDecoder disabledDecoder() {
        return token -> {
            throw new BadJwtException("No issuer is configured for this type of token.");
        };
    }

    private JwtDecoder decoder(String issuer, String audience, OAuth2TokenValidator<Jwt> claims) {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(READ_TIMEOUT);

        var decoder = NimbusJwtDecoder.withJwkSetUri(issuer + JWKS_PATH)
            .jwsAlgorithms(algorithms -> {
                algorithms.add(SignatureAlgorithm.ES256);
                algorithms.add(SignatureAlgorithm.RS256);
            })
            .restOperations(new RestTemplate(factory))
            .build();

        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            new JwtTimestampValidator(CLOCK_SKEW),
            new JwtIssuerValidator(issuer),
            jwt -> validate(jwt.getExpiresAt() != null && jwt.getAudience() != null
                && jwt.getAudience().contains(audience)),
            claims
        ));
        return token -> {
            validateHeader(token);
            try {
                return decoder.decode(token);
            } catch (JwtException failure) {
                if (failure.getCause() instanceof RemoteKeySourceException) {
                    throw new JwtException("Signing keys are temporarily unavailable.", failure);
                }
                throw new BadJwtException(INVALID_ACCESS_TOKEN, failure);
            }
        };
    }

    private void validateHeader(String token) {
        if (token.length() > MAX_TOKEN_LENGTH) {
            throw new BadJwtException(INVALID_ACCESS_TOKEN);
        }
        try {
            var header = SignedJWT.parse(token).getHeader();
            String kid = header.getKeyID();
            boolean allowedAlgorithm = JWSAlgorithm.ES256.equals(header.getAlgorithm())
                || JWSAlgorithm.RS256.equals(header.getAlgorithm());
            if (!allowedAlgorithm || kid == null || kid.isBlank() || kid.length() > MAX_KID_LENGTH) {
                throw new BadJwtException(INVALID_ACCESS_TOKEN);
            }
        } catch (ParseException malformed) {
            throw new BadJwtException(INVALID_ACCESS_TOKEN, malformed);
        }
    }

    private OAuth2TokenValidatorResult humanClaims(Jwt jwt) {
        Object anonymous = jwt.getClaims().get(CLAIM_IS_ANONYMOUS);
        return validate(jwt.getSubject() != null && jwt.getSubject().matches(UUID_PATTERN)
            && AUDIENCE_AUTHENTICATED.equals(jwt.getClaims().get(CLAIM_ROLE))
            && (anonymous == null || Boolean.FALSE.equals(anonymous)));
    }

    private OAuth2TokenValidatorResult validate(boolean accepted) {
        return accepted ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(INVALID_CLAIMS);
    }

    private String trustedOrigin(String value, CatalogProperties properties, String name) {
        URI uri = parseOriginUri(value, name);
        if (hasCleanOriginParts(uri) && isAllowedScheme(uri.getScheme(), uri.getHost(), properties)) {
            return stripTrailingSlash(value);
        }
        throw new IllegalArgumentException(name + " must be a trusted issuer address.");
    }

    private URI parseOriginUri(String value, String name) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(name + " must be a trusted issuer address.");
        }
    }

    private boolean isAllowedScheme(String scheme, String host, CatalogProperties properties) {
        if (SCHEME_HTTPS.equals(scheme)) {
            return true;
        }
        return SCHEME_HTTP.equals(scheme)
            && LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT))
            && isLocal(properties);
    }

    private boolean hasCleanOriginParts(URI uri) {
        String path = uri.getRawPath();
        boolean allowedPath = path != null && (path.isEmpty() || "/".equals(path));
        return uri.getHost() != null
            && allowedPath
            && uri.getRawUserInfo() == null
            && uri.getRawQuery() == null
            && uri.getRawFragment() == null;
    }

    private String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private boolean isLocal(CatalogProperties properties) {
        return switch (properties.environment()) {
            case DEVELOPMENT, TEST -> true;
            case STAGING, PRODUCTION -> false;
        };
    }
}
