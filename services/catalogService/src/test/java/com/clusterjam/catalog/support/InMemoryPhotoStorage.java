package com.clusterjam.catalog.support;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.clusterjam.catalog.application.photos.PhotoFailure;
import com.clusterjam.catalog.application.photos.PhotoFailure.Reason;
import com.clusterjam.catalog.application.ports.PhotoStorage;

public final class InMemoryPhotoStorage implements PhotoStorage {
    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<String> deletedKeys = new CopyOnWriteArrayList<>();
    private volatile boolean failOnThumbnail;

    @Override
    public String bucket() {
        return "catalog-photos";
    }

    @Override
    public void upload(String bucket, String key, byte[] content) {
        if (failOnThumbnail && key.endsWith("-thumb.png")) {
            throw new PhotoFailure(Reason.STORAGE_UNAVAILABLE);
        }
        objects.put(bucket + "/" + key, content);
    }

    @Override
    public void delete(String bucket, String key) {
        objects.remove(bucket + "/" + key);
        deletedKeys.add(bucket + "/" + key);
    }

    @Override
    public String sign(String bucket, String key, int seconds) {
        String objectKey = bucket + "/" + key;
        if (!objects.containsKey(objectKey)) {
            throw new PhotoFailure(Reason.STORAGE_UNAVAILABLE);
        }
        return "https://storage.test.invalid/storage/v1/object/sign/" + objectKey + "?token=test-" + seconds;
    }

    public void setFailOnThumbnail(boolean failOnThumbnail) {
        this.failOnThumbnail = failOnThumbnail;
    }

    public boolean contains(String bucket, String key) {
        return objects.containsKey(bucket + "/" + key);
    }

    public int size() {
        return objects.size();
    }

    public CopyOnWriteArrayList<String> deletedKeys() {
        return deletedKeys;
    }

    public void clear() {
        objects.clear();
        deletedKeys.clear();
        failOnThumbnail = false;
    }
}
