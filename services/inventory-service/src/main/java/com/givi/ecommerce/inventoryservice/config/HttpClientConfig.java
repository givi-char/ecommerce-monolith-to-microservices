package com.givi.ecommerce.inventoryservice.config;

import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;

@Configuration(proxyBeanMethods = false)
public class HttpClientConfig {

    @Bean
    public HttpComponentsClientHttpRequestFactory serviceRequestFactory(
            @Value("${services.http.connect-timeout-ms:1000}") long connectTimeout,
            @Value("${services.http.read-timeout-ms:3000}") long readTimeout,
            @Value("${services.http.acquire-timeout-ms:500}") long acquireTimeout,
            @Value("${services.http.max-connections:64}") int maxConnections,
            @Value("${services.http.max-connections-per-route:32}") int maxPerRoute) {
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(maxConnections)
                .setMaxConnPerRoute(maxPerRoute)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(connectTimeout))
                        .setSocketTimeout(Timeout.ofMilliseconds(readTimeout))
                        // Retire pooled connections before the 10-second Pod drain ends.
                        .setTimeToLive(TimeValue.ofSeconds(5))
                        .setValidateAfterInactivity(TimeValue.ofSeconds(1))
                        .build())
                .build();
        var client = HttpClients.custom()
                .setConnectionManager(manager)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofMilliseconds(acquireTimeout))
                        .setResponseTimeout(Timeout.ofMilliseconds(readTimeout))
                        .build())
                // A retry of an inventory mutation can reduce stock twice.
                .disableAutomaticRetries()
                .evictExpiredConnections()
                .evictIdleConnections(TimeValue.ofSeconds(2))
                .build();
        // Spring destroys the factory and closes its client/pool at shutdown.
        return new HttpComponentsClientHttpRequestFactory(client);
    }
}

