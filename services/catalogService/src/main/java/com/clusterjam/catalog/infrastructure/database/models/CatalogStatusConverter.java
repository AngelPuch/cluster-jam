package com.clusterjam.catalog.infrastructure.database.models;

import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

@Converter
public class CatalogStatusConverter implements AttributeConverter<Status, String> {

    public static final String DB_DRAFT = "BORRADOR";
    public static final String DB_PUBLISHED = "PUBLICADO";
    public static final String DB_RETIRED = "RETIRADO";

    @Override
    public String convertToDatabaseColumn(Status value) {
        return switch (value) {
            case DRAFT -> DB_DRAFT;
            case PUBLISHED -> DB_PUBLISHED;
            case RETIRED -> DB_RETIRED;
        };
    }

    @Override
    public Status convertToEntityAttribute(String value) {
        return switch (value) {
            case DB_DRAFT -> Status.DRAFT;
            case DB_PUBLISHED -> Status.PUBLISHED;
            case DB_RETIRED -> Status.RETIRED;
            default -> throw new IllegalStateException("Invalid stored catalog status");
        };
    }
}
