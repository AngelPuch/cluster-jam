package com.clusterjam.catalog.application.security;

public final class CatalogAuthority {

    public static final String CLIENT = "ROLE_CLIENTE";
    public static final String ADMIN = "ROLE_ADMINISTRADOR";
    public static final String INTERNAL = "ROLE_INTERNAL_SERVICE";

    private CatalogAuthority() {
    }
}
