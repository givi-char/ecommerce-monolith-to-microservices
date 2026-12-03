package com.givi.ecommerce.productservice.config;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.data.redis.cache.BatchStrategies;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;

@Configuration(proxyBeanMethods = false)
@EnableCaching(order = Ordered.HIGHEST_PRECEDENCE)
public class CacheConfig implements CachingConfigurer {
    private static final Logger log = LoggerFactory.getLogger(CacheConfig.class);
    private final AtomicLong nextWarning = new AtomicLong();

    @Bean
    @ConditionalOnProperty(name = "spring.cache.type", havingValue = "redis")
    public RedisCacheManager catalogCacheManager(
            RedisConnectionFactory factory,
            @Value("${catalog.cache.ttl:5m}") Duration ttl) {
        var config = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(ttl)
                .disableCachingNullValues()
                .computePrefixWith(name -> "catalog:v1:" + name + "::");
        return RedisCacheManager.builder(RedisCacheWriter.nonLockingRedisCacheWriter(
                        factory, BatchStrategies.scan(1000)))
                .cacheDefaults(config)
                .initialCacheNames(java.util.Set.of("products", "productPages", "categoryLists", "categoryDetails", "brandLists", "brandDetails"))
                .withInitialCacheConfigurations(java.util.Map.of("productPages", config.entryTtl(Duration.ofSeconds(30))))
                .transactionAware()
                .enableStatistics()
                .build();
    }

    @Override
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            private void report(RuntimeException exception, Cache cache) {
                long now = System.currentTimeMillis();
                long next = nextWarning.get();
                if (now >= next && nextWarning.compareAndSet(next, now + 10_000)) {
                    log.warn("Cache {} unavailable; using database: {}", cache.getName(),
                            exception.getClass().getSimpleName());
                }
            }
            public void handleCacheGetError(RuntimeException ex, Cache cache, Object key) {
                report(ex, cache);
            }
            public void handleCachePutError(RuntimeException ex, Cache cache, Object key, Object value) {
                report(ex, cache);
            }
            public void handleCacheEvictError(RuntimeException ex, Cache cache, Object key) {
                report(ex, cache);
            }
            public void handleCacheClearError(RuntimeException ex, Cache cache) {
                report(ex, cache);
            }
        };
    }
}
