package com.clusterjam.catalog.infrastructure.database;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.clusterjam.catalog.application.photos.CatalogPhotos.Photo;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Side;
import com.clusterjam.catalog.application.photos.CatalogPhotos.Slot;
import com.clusterjam.catalog.application.ports.CatalogReadStore;
import com.clusterjam.catalog.application.products.CatalogProducts;
import com.clusterjam.catalog.application.products.CatalogProducts.Product;
import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Card;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Commerce;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Compatibility;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Filter;
import com.clusterjam.catalog.application.reads.CatalogReadModels.PhotoRef;
import com.clusterjam.catalog.application.reads.CatalogReadModels.ProductSize;
import com.clusterjam.catalog.application.reads.CatalogReadModels.References;
import com.clusterjam.catalog.application.reads.CatalogReadModels.Variant;
import com.clusterjam.catalog.infrastructure.database.models.CatalogInventoryEntity;
import com.clusterjam.catalog.infrastructure.database.models.CatalogPhotoEntity;
import com.clusterjam.catalog.infrastructure.database.models.CatalogProductEntity;
import com.clusterjam.catalog.infrastructure.database.models.CatalogReferenceEntities;
import com.clusterjam.catalog.infrastructure.database.models.CatalogVariantEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.stereotype.Repository;

@Repository
public class CatalogReadJpaStore implements CatalogReadStore {

    private static final String VARIANTS = """
        from CatalogVariantEntity v
        join CatalogProductEntity p on p.id = v.productId
        join CatalogInventoryEntity i on i.variantId = v.id
        """;
    private static final String PHOTO_VISIBLE = """
        f.active = true
        and exists (select p.id from CatalogProductEntity p
            where p.id = f.productId and p.status = :published)
        and exists (select v.id from CatalogVariantEntity v
            where v.productId = f.productId and v.colorId = f.colorId and v.status = :published)
        """;

    private static final String PUBLISHED_VARIANTS = "select v, i.physical - i.reserved " + VARIANTS
        + " where p.id = :product and p.status = :published and v.status = :published order by v.id";
    private static final String PUBLISHED_VARIANTS_AFTER = "select v, i.physical - i.reserved " + VARIANTS
        + " where p.id = :product and p.status = :published and v.status = :published and v.id > :after order by v.id";

    private final EntityManager entities;

    public CatalogReadJpaStore(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    public List<Card> search(Filter filter, UUID after, int limit) {
        CriteriaBuilder cb = entities.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<CatalogVariantEntity> v = cq.from(CatalogVariantEntity.class);
        Root<CatalogProductEntity> p = cq.from(CatalogProductEntity.class);
        Root<CatalogInventoryEntity> i = cq.from(CatalogInventoryEntity.class);

        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(p.get("id"), v.get("productId")));
        predicates.add(cb.equal(i.get("variantId"), v.get("id")));
        predicates.add(cb.equal(p.get("status"), Status.PUBLISHED));
        predicates.add(cb.equal(v.get("status"), Status.PUBLISHED));
        if (after != null) {
            predicates.add(cb.greaterThan(p.get("id"), after));
        }
        if (filter.name() != null) {
            String literal = filter.name().replace("!", "!!").replace("%", "!%").replace("_", "!_");
            predicates.add(cb.like(cb.lower(p.get("name")), "%" + literal + "%", '!'));
        }
        if (filter.typeId() != null) {
            predicates.add(cb.equal(p.get("typeId"), filter.typeId().shortValue()));
        }
        if (filter.sizeId() != null) {
            predicates.add(cb.equal(v.get("sizeId"), filter.sizeId().shortValue()));
        }
        if (filter.colorId() != null) {
            predicates.add(cb.equal(v.get("colorId"), filter.colorId().shortValue()));
        }
        if (filter.minPrice() != null) {
            predicates.add(cb.greaterThanOrEqualTo(v.get("basePriceCents"), filter.minPrice()));
        }
        if (filter.maxPrice() != null) {
            predicates.add(cb.lessThanOrEqualTo(v.get("basePriceCents"), filter.maxPrice()));
        }

        cq.multiselect(
            p,
            cb.min(v.<Long>get("basePriceCents")),
            cb.sum(cb.diff(i.<Integer>get("physical"), i.<Integer>get("reserved"))));
        cq.where(predicates.toArray(Predicate[]::new));
        cq.groupBy(p);
        cq.orderBy(cb.asc(p.get("id")));

        var rows = entities.createQuery(cq).setMaxResults(limit).getResultList();
        var ids = rows.stream().map(row -> ((CatalogProductEntity) row[0]).toProduct().id()).toList();
        Map<UUID, PhotoRef> covers = covers(ids);
        return rows.stream().map(row -> {
            Product product = ((CatalogProductEntity) row[0]).toProduct();
            return new Card(product.id(), product.typeId(), product.name(), ((Number) row[1]).longValue(),
                CatalogProducts.DEFAULT_CURRENCY, ((Number) row[2]).longValue() > 0, covers.get(product.id()));
        }).toList();
    }

    private Map<UUID, PhotoRef> covers(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        var rows = entities.createQuery("""
            select f from CatalogPhotoEntity f
            where f.productId in :ids and f.side = :front and
            """ + PHOTO_VISIBLE + """
            and f.colorId = (
                select min(g.colorId) from CatalogPhotoEntity g
                where g.productId = f.productId and g.active = true and g.side = :front
                and exists (select v.id from CatalogVariantEntity v
                    where v.productId = g.productId and v.colorId = g.colorId and v.status = :published)
            )
            """, CatalogPhotoEntity.class)
            .setParameter("ids", ids)
            .setParameter("front", CatalogPhotoEntity.DB_SIDE_FRONT)
            .setParameter("published", Status.PUBLISHED)
            .getResultList();
        Map<UUID, PhotoRef> result = new HashMap<>();
        for (var row : rows) {
            Photo photo = row.toPhoto();
            result.put(photo.slot().productId(), reference(photo));
        }
        return result;
    }

    @Override
    public Optional<Product> publishedProduct(UUID id) {
        return entities.createQuery("""
            select p from CatalogProductEntity p where p.id = :id and p.status = :published
            and exists (select v.id from CatalogVariantEntity v
                where v.productId = p.id and v.status = :published)
            """, CatalogProductEntity.class).setParameter("id", id)
            .setParameter("published", Status.PUBLISHED).getResultStream().findFirst()
            .map(CatalogProductEntity::toProduct);
    }

    @Override
    public List<Variant> publishedVariants(UUID productId, UUID after, int limit) {
        var query = entities.createQuery(after == null ? PUBLISHED_VARIANTS : PUBLISHED_VARIANTS_AFTER, Object[].class)
            .setParameter("product", productId)
            .setParameter("published", Status.PUBLISHED);
        if (after != null) {
            query.setParameter("after", after);
        }
        return query.setMaxResults(limit).getResultList().stream().map(row -> {
            var variant = ((CatalogVariantEntity) row[0]).toVariant();
            return new Variant(variant.id(), variant.productId(), variant.sizeId(), variant.colorId(),
                variant.sku(), variant.basePriceCents(), CatalogProducts.DEFAULT_CURRENCY,
                ((Number) row[1]).intValue());
        }).toList();
    }

    @Override
    public List<PhotoRef> photos(UUID productId, List<Integer> colors) {
        if (colors.isEmpty()) {
            return List.of();
        }
        return entities.createQuery("""
            select f from CatalogPhotoEntity f where f.productId = :product and f.colorId in :colors
            and f.active = true order by f.colorId, f.side
            """, CatalogPhotoEntity.class)
            .setParameter("product", productId)
            .setParameter("colors", colors.stream().map(Integer::shortValue).toList())
            .getResultList().stream().map(row -> reference(row.toPhoto())).toList();
    }

    private PhotoRef reference(Photo photo) {
        Slot slot = photo.slot();
        return new PhotoRef(slot.colorId(), slot.side(), "/api/v1/products/" + slot.productId()
            + "/colors/" + slot.colorId() + "/photos/" + slot.side() + "/links");
    }

    @Override
    public Optional<Photo> publishedPhoto(Slot slot) {
        return entities.createQuery("""
            select f from CatalogPhotoEntity f where f.productId = :product and f.colorId = :color
            and f.side = :side and
            """ + PHOTO_VISIBLE, CatalogPhotoEntity.class)
            .setParameter("product", slot.productId()).setParameter("color", (short) slot.colorId())
            .setParameter("side", slot.side() == Side.FRONT
                ? CatalogPhotoEntity.DB_SIDE_FRONT : CatalogPhotoEntity.DB_SIDE_BACK)
            .setParameter("published", Status.PUBLISHED).getResultStream().findFirst().map(CatalogPhotoEntity::toPhoto);
    }

    @Override
    public Optional<Compatibility> compatibility(UUID variantId) {
        var query = entities.createQuery(
            "select v, p, i.physical - i.reserved " + VARIANTS + " where v.id = :id", Object[].class);
        return query.setParameter("id", variantId).getResultStream().findFirst().map(row -> {
            var variant = ((CatalogVariantEntity) row[0]).toVariant();
            Product product = ((CatalogProductEntity) row[1]).toProduct();
            Commerce quote = new Commerce(
                variant.basePriceCents(), CatalogProducts.DEFAULT_CURRENCY, ((Number) row[2]).intValue());
            return new Compatibility(variant.id(), product.id(), variant.sizeId(), variant.colorId(),
                product.status(), variant.status(),
                product.status() == Status.PUBLISHED && variant.status() == Status.PUBLISHED, quote);
        });
    }

    @Override
    public Optional<ProductSize> productSize(UUID productId, int sizeId) {
        return entities.createQuery("""
            select p, sum(case when v.status = :published then 1 else 0 end)
            from CatalogProductEntity p join CatalogVariantEntity v on v.productId = p.id
            where p.id = :id and v.sizeId = :size group by p
            """, Object[].class).setParameter("id", productId).setParameter("size", (short) sizeId)
            .setParameter("published", Status.PUBLISHED).getResultStream().findFirst().map(row -> {
                Product product = ((CatalogProductEntity) row[0]).toProduct();
                boolean variants = ((Number) row[1]).longValue() > 0;
                return new ProductSize(productId, sizeId, product.status(), variants,
                    product.status() == Status.PUBLISHED && variants);
            });
    }

    @Override
    public References references() {
        var types = entities.createQuery("from CatalogType t order by t.id", CatalogReferenceEntities.Type.class)
            .getResultList().stream().map(CatalogReferenceEntities.Type::view).toList();
        var sizes = entities.createQuery(
                "from CatalogSize s order by s.displayOrder", CatalogReferenceEntities.Size.class)
            .getResultList().stream().map(CatalogReferenceEntities.Size::view).toList();
        var colors = entities.createQuery("from CatalogColor c order by c.id", CatalogReferenceEntities.Color.class)
            .getResultList().stream().map(CatalogReferenceEntities.Color::view).toList();
        return new References(types, sizes, colors);
    }
}
