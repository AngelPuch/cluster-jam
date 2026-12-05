package com.clusterjam.catalog.interfaces.http.common.security;

import com.clusterjam.catalog.application.security.CatalogAuthority;
import com.clusterjam.catalog.infrastructure.config.CatalogSecurityProperties;
import com.clusterjam.catalog.infrastructure.security.CatalogJwtAuthorities;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class HttpSecurityConfiguration {

    private static final String API_PREFIX = "/api/v1";
    private static final String INTERNAL = API_PREFIX + "/internal";
    private static final String ADMIN = API_PREFIX + "/admin";
    private static final String PRODUCTS = API_PREFIX + "/products";
    private static final String REFERENCES = API_PREFIX + "/catalog/references";
    private static final int ORDER_INTERNAL = 1;
    private static final int ORDER_HUMAN = 2;
    private static final int ORDER_TECHNICAL = 3;

    private final SecurityProblemHandlers problems;
    private final WriteQuotaFilter writeQuota;
    private final InternalApiKeyFilter internalApiKey;

    public HttpSecurityConfiguration(
        SecurityProblemHandlers problems,
        CatalogSecurityProperties settings
    ) {
        this.problems = problems;
        this.writeQuota = new WriteQuotaFilter(settings.writesPerMinute(), settings.maxJsonBytes(), problems);
        this.internalApiKey = new InternalApiKeyFilter(settings.internalApiKey());
    }

    @Bean
    @Order(ORDER_INTERNAL)
    SecurityFilterChain internalApi(HttpSecurity http) throws Exception {
        base(http);
        return http.securityMatcher(INTERNAL, INTERNAL + "/**")
            .authorizeHttpRequests(access -> access
                .requestMatchers(HttpMethod.GET,
                    INTERNAL + "/variants/{variantId}",
                    INTERNAL + "/products/{productId}/sizes/{sizeId}")
                .hasAuthority(CatalogAuthority.INTERNAL)
                .anyRequest().denyAll())
            .addFilterBefore(internalApiKey, AnonymousAuthenticationFilter.class)
            .build();
    }

    @Bean
    @Order(ORDER_HUMAN)
    SecurityFilterChain humanApi(
        HttpSecurity http,
        @Qualifier("humanJwtDecoder") JwtDecoder decoder
    ) throws Exception {
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(CatalogJwtAuthorities::human);

        base(http);
        return http.securityMatcher(API_PREFIX, API_PREFIX + "/**")
            .authorizeHttpRequests(access -> access
                .requestMatchers(HttpMethod.GET, PRODUCTS, PRODUCTS + "/**", REFERENCES)
                .hasAnyAuthority(CatalogAuthority.CLIENT, CatalogAuthority.ADMIN)
                .requestMatchers(HttpMethod.HEAD, PRODUCTS, PRODUCTS + "/**", REFERENCES)
                .hasAnyAuthority(CatalogAuthority.CLIENT, CatalogAuthority.ADMIN)
                .requestMatchers(ADMIN, ADMIN + "/**").hasAuthority(CatalogAuthority.ADMIN)
                .anyRequest().denyAll())
            .oauth2ResourceServer(oauth -> oauth.authenticationEntryPoint(problems)
                .withObjectPostProcessor(bearerFailures())
                .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter)))
            .addFilterAfter(writeQuota, AuthorizationFilter.class)
            .build();
    }

    @Bean
    @Order(ORDER_TECHNICAL)
    SecurityFilterChain technicalEndpoints(HttpSecurity http) throws Exception {
        base(http);
        return http.authorizeHttpRequests(access -> access
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers("/health/live", "/health/ready", "/docs", "/docs/**", "/swagger-ui/**",
                    "/openapi.json", "/openapi.json/swagger-config", "/openapi.json.yaml")
                .permitAll()
                .anyRequest().denyAll())
            .build();
    }

    private ObjectPostProcessor<BearerTokenAuthenticationFilter> bearerFailures() {
        return new ObjectPostProcessor<>() {
            @Override
            public <T extends BearerTokenAuthenticationFilter> T postProcess(T filter) {
                filter.setAuthenticationFailureHandler(problems::commence);
                return filter;
            }
        };
    }

    // Stateless REST API authenticated exclusively via Bearer JWT / X-Api-Key headers (no session cookies).
    @SuppressWarnings("java:S4502")
    private void base(HttpSecurity http) {
        http.csrf(AbstractHttpConfigurer::disable)
            .cors(AbstractHttpConfigurer::disable)
            .requestCache(AbstractHttpConfigurer::disable)
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems));
    }
}
