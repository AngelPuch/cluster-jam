package com.clusterjam.catalog.interfaces.http.catalog;

import java.util.UUID;

import com.clusterjam.catalog.application.reads.CatalogReadModels.Compatibility;
import com.clusterjam.catalog.application.reads.CatalogReadModels.ProductSize;
import com.clusterjam.catalog.application.reads.CatalogReadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal")
@Tag(name = "Catalog compatibility")
public class CatalogCompatibilityController {

    private static final int MAX_REFERENCE_ID = Short.MAX_VALUE;

    private final CatalogReadService service;

    public CatalogCompatibilityController(CatalogReadService service) {
        this.service = service;
    }

    @GetMapping("/variants/{variantId}")
    @Operation(summary = "Resolve variant references, states, base price and available stock.")
    public ResponseEntity<Compatibility> variant(@PathVariable UUID variantId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.compatibility(variantId));
    }

    @GetMapping("/products/{productId}/sizes/{sizeId}")
    @Operation(summary = "Resolve a product-size association, including unpublished and retired references.")
    public ResponseEntity<ProductSize> productSize(
        @PathVariable UUID productId, @PathVariable @Min(1) @Max(MAX_REFERENCE_ID) int sizeId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.productSize(productId, sizeId));
    }
}
