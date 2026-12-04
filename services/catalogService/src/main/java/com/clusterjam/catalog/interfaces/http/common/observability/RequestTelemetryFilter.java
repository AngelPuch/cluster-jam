package com.clusterjam.catalog.interfaces.http.common.observability;

import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestTelemetryFilter extends OncePerRequestFilter {

    public static final String TRACE_ID_ATTRIBUTE = RequestTelemetryFilter.class.getName() + ".traceId";
    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private static final Logger LOG = LoggerFactory.getLogger(RequestTelemetryFilter.class);
    private static final int MAX_TRACE_HEADER_LENGTH = 512;
    private static final int CLIENT_ERROR_THRESHOLD = HttpStatus.BAD_REQUEST.value();
    private static final int SERVER_ERROR_THRESHOLD = HttpStatus.INTERNAL_SERVER_ERROR.value();
    private static final int SERVICE_UNAVAILABLE_STATUS = HttpStatus.SERVICE_UNAVAILABLE.value();
    private static final Set<String> HEALTH_ROUTES = Set.of("/health/live", "/health/ready");
    private static final String SPAN_NAME_DEFAULT = "HTTP request";
    private static final String WILDCARD_ROUTE = "/**";
    private static final String UNMATCHED_ROUTE = "unmatched";
    private static final String OTHER_METHOD = "OTHER";
    private static final String ERROR_TYPE_UNAVAILABLE = "ServiceUnavailable";
    private static final String ERROR_TYPE_SERVER = "ServerError";

    private static final TextMapGetter<HttpServletRequest> TRACE_HEADERS = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(HttpServletRequest request) {
            return Collections.list(request.getHeaderNames());
        }

        @Override
        public String get(HttpServletRequest request, String key) {
            var values = request.getHeaders(key);
            if (!values.hasMoreElements()) {
                return null;
            }
            String value = values.nextElement();
            return !values.hasMoreElements() && value.length() <= MAX_TRACE_HEADER_LENGTH ? value : null;
        }
    };

    private final Tracer tracer;

    public RequestTelemetryFilter(Tracer tracer) {
        this.tracer = tracer;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain chain
    ) throws ServletException, IOException {
        long start = System.nanoTime();
        String requestId = UUID.randomUUID().toString();
        Context parent = W3CTraceContextPropagator.getInstance().extract(Context.root(), request, TRACE_HEADERS);
        Span span = tracer.spanBuilder(SPAN_NAME_DEFAULT).setSpanKind(SpanKind.SERVER).setParent(parent).startSpan();
        String traceId = span.getSpanContext().getTraceId();
        request.setAttribute(TRACE_ID_ATTRIBUTE, traceId);
        response.setHeader(TRACE_ID_HEADER, traceId);
        response.setHeader(REQUEST_ID_HEADER, requestId);

        boolean failed = true;
        try (Scope scope = span.makeCurrent()) {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            try {
                int status = failed ? SERVER_ERROR_THRESHOLD : response.getStatus();
                complete(request, span, requestId, status, start);
            } finally {
                span.end();
            }
        }
    }

    private void complete(HttpServletRequest request, Span span, String requestId, int status, long start) {
        String method = safeMethod(request.getMethod());
        String route = routeTemplate(request);
        span.updateName(method + " " + route);
        span.setAttribute("http.request.method", method);
        span.setAttribute("http.route", route);
        span.setAttribute("http.response.status_code", status);
        if (status >= SERVER_ERROR_THRESHOLD) {
            span.setStatus(StatusCode.ERROR);
        }
        if (status < CLIENT_ERROR_THRESHOLD && HEALTH_ROUTES.contains(route)) {
            return;
        }

        LoggingEventBuilder entry = status >= SERVER_ERROR_THRESHOLD && status != SERVICE_UNAVAILABLE_STATUS
            ? LOG.atError()
            : status >= CLIENT_ERROR_THRESHOLD ? LOG.atWarn() : LOG.atInfo();
        entry.addKeyValue("event", "http.request.completed")
            .addKeyValue("trace_id", span.getSpanContext().getTraceId())
            .addKeyValue("span_id", span.getSpanContext().getSpanId())
            .addKeyValue("request_id", requestId)
            .addKeyValue("http_method", method)
            .addKeyValue("http_route", route)
            .addKeyValue("status_code", status)
            .addKeyValue("duration_ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        if (status >= SERVER_ERROR_THRESHOLD) {
            entry.addKeyValue("error_type",
                status == SERVICE_UNAVAILABLE_STATUS ? ERROR_TYPE_UNAVAILABLE : ERROR_TYPE_SERVER);
        }
        entry.log("HTTP request completed");
    }

    private String routeTemplate(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern instanceof String route && !WILDCARD_ROUTE.equals(route)) {
            return route;
        }
        return UNMATCHED_ROUTE;
    }

    private String safeMethod(String method) {
        return switch (method) {
            case "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS" -> method;
            default -> OTHER_METHOD;
        };
    }
}
