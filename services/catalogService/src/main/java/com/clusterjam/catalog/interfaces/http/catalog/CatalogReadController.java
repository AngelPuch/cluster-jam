package com.clusterjam.catalog.interfaces.http.catalog;

import java.util.Locale;
import java.util.UUID;

import com.clusterjam.catalog.application.photos.CatalogPhotos.Links;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Side;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Slot;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Card;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Detail;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Filter;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Page;
import com.clusterjam.catalog.application.reads.CatalogReadService;
import com.clusterjam.catalog.infrastructure.security.CatalogCursorCodec;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/products")
@Tag(name = "Catalog")
public class CatalogReadController {

    private static final int MAX_NAME_LENGTH = 120;
    private static final int MAX_REFERENCE_ID = Short.MAX_VALUE;
    private static final String DEFAULT_PAGE_LIMIT = "20";
    private static final int MIN_PAGE_LIMIT = 1;
    private static final int MAX_PAGE_LIMIT = 100;

    private final CatalogReadService service;

    public CatalogReadController(CatalogReadService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "List published products with filters matched on the same published variant.")
    public ResponseEntity<Page<Card>> search(
        @RequestParam(required = false) @Size(max = MAX_NAME_LENGTH) String name,
        @RequestParam(required = false) @Positive @Max(MAX_REFERENCE_ID) Integer typeId,
        @RequestParam(required = false) @Positive @Max(MAX_REFERENCE_ID) Integer sizeId,
        @RequestParam(required = false) @Positive @Max(MAX_REFERENCE_ID) Integer colorId,
        @RequestParam(required = false) @PositiveOrZero Long minPriceCents,
        @RequestParam(required = false) @PositiveOrZero Long maxPriceCents,
        @RequestParam(defaultValue = DEFAULT_PAGE_LIMIT) @Min(MIN_PAGE_LIMIT) @Max(MAX_PAGE_LIMIT) int limit,
        @RequestParam(required = false) @Size(max = CatalogCursorCodec.MAX_CURSOR_LENGTH) String cursor
    ) {
        String term = name == null || name.isBlank() ? null : name.strip().toLowerCase(Locale.ROOT);
        Filter filter = new Filter(term, typeId, sizeId, colorId, minPriceCents, maxPriceCents);
        return ok(service.search(filter, limit, cursor));
    }

    @GetMapping("/{productId}")
    @Operation(summary = "Read a published product with one page of published variants and their photo references.")
    public ResponseEntity<Detail> detail(
        @PathVariable UUID productId,
        @RequestParam(defaultValue = DEFAULT_PAGE_LIMIT) @Min(MIN_PAGE_LIMIT) @Max(MAX_PAGE_LIMIT) int limit,
        @RequestParam(required = false) @Size(max = CatalogCursorCodec.MAX_CURSOR_LENGTH) String cursor
    ) {
        return ok(service.detail(productId, limit, cursor));
    }

    @GetMapping("/{productId}/colors/{colorId}/photos/{side}/links")
    @Operation(summary = "Issue 60-second photo links after checking product and color publication.")
    public ResponseEntity<Links> links(
        @PathVariable UUID productId,
        @PathVariable @Min(1) @Max(MAX_REFERENCE_ID) int colorId,
        @PathVariable Side side
    ) {
        return ok(service.links(new Slot(productId, colorId, side)));
    }

    private <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
