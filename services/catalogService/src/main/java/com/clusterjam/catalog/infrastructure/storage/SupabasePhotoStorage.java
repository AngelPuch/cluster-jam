package com.clusterjam.catalog.infrastructure.storage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.regex.Pattern;

import com.clusterjam.catalog.application.photos.CatalogPhotos;
import com.clusterjam.catalog.application.photos.PhotoFailure;
import com.clusterjam.catalog.application.photos.PhotoFailure.Reason;
import com.clusterjam.catalog.application.ports.PhotoStorage;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class SupabasePhotoStorage implements PhotoStorage {

    private static final String PROPERTY_BUCKET = "catalog.photos.bucket";
    private static final String DEFAULT_BUCKET = "catalog-photos";
    private static final String PROPERTY_SUPABASE_URL = "catalog.security.supabase-url";
    private static final String PROPERTY_STORAGE_KEY = "catalog.photos.key";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final int MAX_SIGNED_URL_LENGTH = 8192;
    private static final int MAX_RESPONSE_BODY_BYTES = 8192;
    private static final int HTTP_SUCCESS_MIN = 200;
    private static final int HTTP_SUCCESS_MAX_EXCLUSIVE = 300;
    private static final String SCHEME_HTTPS = "https";
    private static final String SUPABASE_HOST_SUFFIX = ".supabase.co";
    private static final String STORAGE_BASE_PATH = "/storage/v1/";
    private static final String MIME_PNG = "image/png";
    private static final String MIME_JSON = "application/json";
    private static final String JWT_PREFIX = "eyJ";
    private static final String HEADER_API_KEY = "apikey";
    private static final String HEADER_X_UPSERT = "x-upsert";
    private static final String CACHE_CONTROL_NO_STORE = "private, no-store";
    private static final Pattern BUCKET_NAME_PATTERN = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");
    private static final Pattern OBJECT_KEY_PATTERN = Pattern.compile("[0-9a-f-]{36}(-thumb)?\\.png");
    private static final Pattern SIGNED_TOKEN_QUERY_PATTERN = Pattern.compile("token=[A-Za-z0-9_.~-]+");

    private final Environment environment;
    private final JsonMapper json;
    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();

    public SupabasePhotoStorage(Environment environment, JsonMapper json) {
        this.environment = environment;
        this.json = json;
    }

    @Override
    public String bucket() {
        String name = environment.getProperty(PROPERTY_BUCKET, DEFAULT_BUCKET);
        if (!BUCKET_NAME_PATTERN.matcher(name).matches()) {
            throw unavailable();
        }
        return name;
    }

    private URI base() {
        URI origin = parseSupabaseOrigin(environment.getProperty(PROPERTY_SUPABASE_URL, ""));
        if (!isValidSupabaseHost(origin) || !hasCleanSupabasePath(origin)) {
            throw unavailable();
        }
        return URI.create(SCHEME_HTTPS + "://" + origin.getHost() + STORAGE_BASE_PATH);
    }

    private URI parseSupabaseOrigin(String value) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException error) {
            throw unavailable();
        }
    }

    private boolean isValidSupabaseHost(URI origin) {
        return SCHEME_HTTPS.equals(origin.getScheme())
            && origin.getHost() != null
            && origin.getHost().endsWith(SUPABASE_HOST_SUFFIX)
            && origin.getPort() == -1;
    }

    private boolean hasCleanSupabasePath(URI origin) {
        String path = origin.getPath();
        return origin.getRawUserInfo() == null
            && origin.getRawQuery() == null
            && origin.getRawFragment() == null
            && (path.isEmpty() || "/".equals(path));
    }

    private void verifyBucket(String name) {
        if (!bucket().equals(name)) {
            throw unavailable();
        }
        JsonNode details = request("GET", "bucket/" + name, null, null);
        JsonNode types = details.path("allowed_mime_types");
        if (!name.equals(details.path("id").asString()) || !details.path("public").isBoolean()
            || details.path("public").asBoolean()
            || details.path("file_size_limit").asLong() != CatalogPhotos.MAX_FILE_BYTES
            || !types.isArray() || types.size() != 1 || !MIME_PNG.equals(types.get(0).asString())) {
            throw unavailable();
        }
    }

    private String path(String name, String key) {
        if (!name.equals(bucket()) || !OBJECT_KEY_PATTERN.matcher(key).matches()) {
            throw unavailable();
        }
        return name + "/" + key;
    }

    @Override
    public void upload(String name, String key, byte[] content) {
        verifyBucket(name);
        String path = path(name, key);
        JsonNode result = request("POST", "object/" + path, content, MIME_PNG);
        if (!path.equals(result.path("Key").asString())) {
            throw unavailable();
        }
    }

    @Override
    public void delete(String name, String key) {
        path(name, key);
        request("DELETE", "object/" + name, json.writeValueAsBytes(Map.of("prefixes", List.of(key))),
            MIME_JSON);
    }

    @Override
    public String sign(String name, String key, int seconds) {
        verifyBucket(name);
        String path = "/object/sign/" + path(name, key);
        JsonNode result = request("POST", path.substring(1),
            json.writeValueAsBytes(Map.of("expiresIn", seconds)), MIME_JSON);
        String signed = result.path("signedURL").asString("");
        URI relative;
        try {
            relative = URI.create(signed);
        } catch (IllegalArgumentException error) {
            throw unavailable();
        }
        if (relative.isAbsolute() || relative.getRawAuthority() != null || !path.equals(relative.getRawPath())
            || relative.getRawFragment() != null || relative.getRawQuery() == null
            || !SIGNED_TOKEN_QUERY_PATTERN.matcher(relative.getRawQuery()).matches()
            || signed.length() > MAX_SIGNED_URL_LENGTH) {
            throw unavailable();
        }
        return base().toString().replaceAll("/$", "") + signed;
    }

    private JsonNode request(String method, String route, byte[] body, String type) {
        String key = environment.getProperty(PROPERTY_STORAGE_KEY, "");
        if (key.isBlank()) {
            throw unavailable();
        }
        var builder = HttpRequest.newBuilder(base().resolve(route)).timeout(REQUEST_TIMEOUT)
            .header(HEADER_API_KEY, key).header("Accept", MIME_JSON);
        if (key.startsWith(JWT_PREFIX)) {
            builder.header("Authorization", "Bearer " + key);
        }
        if (type != null) {
            builder.header("Content-Type", type);
        }
        builder.header(HEADER_X_UPSERT, "false").header("Cache-Control", CACHE_CONTROL_NO_STORE)
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        try {
            var response = client.send(builder.build(), info -> new LimitedBody());
            if (response.statusCode() < HTTP_SUCCESS_MIN || response.statusCode() >= HTTP_SUCCESS_MAX_EXCLUSIVE) {
                throw unavailable();
            }
            return json.readTree(response.body());
        } catch (IOException | RuntimeException failure) {
            throw unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private PhotoFailure unavailable() {
        return new PhotoFailure(Reason.STORAGE_UNAVAILABLE);
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {

        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int received;

        @Override
        public CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            delegate.onSubscribe(value);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                received += buffer.remaining();
                if (received > MAX_RESPONSE_BODY_BYTES) {
                    subscription.cancel();
                    delegate.onError(new IOException("Storage response exceeds limit"));
                    return;
                }
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }

        @Override
        public void onComplete() {
            delegate.onComplete();
        }
    }
}
