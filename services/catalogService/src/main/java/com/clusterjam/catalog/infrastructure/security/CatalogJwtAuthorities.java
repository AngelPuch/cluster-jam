package com.clusterjam.catalog.infrastructure.security;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import com.clusterjam.catalog.application.security.CatalogAuthority;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

public final class CatalogJwtAuthorities {

    private static final String CLAIM_APP_METADATA = "app_metadata";
    private static final String CLAIM_APP_ROLE = "app_role";
    private static final String ROLE_CLIENT = "cliente";
    private static final String ROLE_ADMIN = "administrador";

    private CatalogJwtAuthorities() {
    }

    public static Collection<GrantedAuthority> human(Jwt jwt) {
        if (jwt.getClaims().get(CLAIM_APP_METADATA) instanceof Map<?, ?> metadata
            && metadata.get(CLAIM_APP_ROLE) instanceof String role) {
            return switch (role) {
                case ROLE_CLIENT -> List.of(new SimpleGrantedAuthority(CatalogAuthority.CLIENT));
                case ROLE_ADMIN -> List.of(new SimpleGrantedAuthority(CatalogAuthority.ADMIN));
                default -> List.of();
            };
        }
        return List.of();
    }
}
