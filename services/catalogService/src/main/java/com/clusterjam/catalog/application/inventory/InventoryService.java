package com.clusterjam.catalog.application.inventory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

import com.clusterjam.catalog.application.inventory.InventoryModels.Adjustment;
import com.clusterjam.catalog.application.inventory.InventoryModels.Balance;
import com.clusterjam.catalog.application.inventory.InventoryModels.History;
import com.clusterjam.catalog.application.inventory.InventoryModels.Movement;
import com.clusterjam.catalog.application.inventory.InventoryModels.Result;
import com.clusterjam.catalog.application.ports.InventoryStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InventoryService {

    private static final String HASH_ALGORITHM = "SHA-256";
    private static final Pattern CONTROL_OR_FORMAT_CHARS = Pattern.compile("(?s).*[\\p{Cc}\\p{Cf}].*");

    private final InventoryStore store;

    public InventoryService(InventoryStore store) {
        this.store = store;
    }

    @Transactional(readOnly = true)
    public Balance balance(UUID variantId) {
        return store.balance(variantId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result adjust(UUID actor, UUID key, UUID variantId, int delta, String reason) {
        if (reason == null || reason.length() > InventoryModels.MAX_REASON_LENGTH || reason.strip().isEmpty()
            || CONTROL_OR_FORMAT_CHARS.matcher(reason).matches()
            || delta == 0 || delta < InventoryModels.MIN_ADJUSTMENT_DELTA
            || delta > InventoryModels.MAX_ADJUSTMENT_DELTA) {
            throw new InventoryFailure(InventoryFailure.Reason.INVALID);
        }
        String normalized = reason.strip();
        String canonical = variantId + "\n" + delta + "\n" + normalized;
        return store.adjust(actor, key, hash(canonical), new Adjustment(variantId, delta, normalized));
    }

    @Transactional(readOnly = true)
    public History history(UUID variantId, int afterVersion, int limit) {
        return store.history(variantId, afterVersion, limit);
    }

    @Transactional(readOnly = true)
    public Movement movement(UUID variantId, UUID movementId) {
        return store.movement(variantId, movementId);
    }

    private String hash(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance(HASH_ALGORITHM)
                .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(HASH_ALGORITHM + " unavailable", unavailable);
        }
    }
}
