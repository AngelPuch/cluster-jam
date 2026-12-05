package com.clusterjam.catalog.interfaces.http.admin;

import java.util.List;
import java.util.UUID;

import com.clusterjam.catalog.application.products.CatalogProducts.Resource;

public final class CatalogEtagProbe {
    private CatalogEtagProbe() {
    }

    public static String tag(Resource resource, UUID id, int version) {
        return CatalogEtags.tag(resource, id, version);
    }

    public static int requireVersion(List<String> values, Resource resource, UUID id) {
        return CatalogEtags.requireVersion(values, resource, id);
    }
}
