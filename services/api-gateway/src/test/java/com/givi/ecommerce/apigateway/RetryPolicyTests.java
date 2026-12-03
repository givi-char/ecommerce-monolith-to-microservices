package com.givi.ecommerce.apigateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.context.properties.source.*;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.filter.factory.RetryGatewayFilterFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import static org.assertj.core.api.Assertions.assertThat;

class RetryPolicyTests {
    @Test void onlySafeGetRequestsAndExplicitTransientStatusesAreRetried() throws Exception {
        var source=new YamlPropertySourceLoader().load("performance",new ClassPathResource("application-performance.yaml")).getFirst();
        var definitions=new Binder(ConfigurationPropertySources.from(source))
                .bind("spring.cloud.gateway.server.webflux.default-filters",Bindable.listOf(FilterDefinition.class)).orElseThrow(()->new IllegalStateException("Missing filter config"));
        assertThat(definitions).anySatisfy(filter->{
            assertThat(filter.getName()).isEqualTo("RemoveRequestHeader");
            assertThat(filter.getArgs()).containsValue("X-Service-Key");
        });
        var args=definitions.stream().filter(d->d.getName().equals("Retry")).findFirst().orElseThrow().getArgs();
        var policy=new Binder(new MapConfigurationPropertySource(args))
                .bind("",Bindable.of(RetryGatewayFilterFactory.RetryConfig.class)).orElseThrow(()->new IllegalStateException("Missing retry config"));
        assertThat(policy.getRetries()).isEqualTo(1);
        assertThat(policy.getMethods()).containsExactly(HttpMethod.GET);
        assertThat(policy.getStatuses()).containsExactly(HttpStatus.BAD_GATEWAY,HttpStatus.SERVICE_UNAVAILABLE,HttpStatus.GATEWAY_TIMEOUT);
        assertThat(policy.getSeries()).isEmpty();
    }
}
