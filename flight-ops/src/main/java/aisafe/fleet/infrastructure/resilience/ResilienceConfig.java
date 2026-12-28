package aisafe.fleet.infrastructure.resilience;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ResilienceConfig {

    @Bean
    public FilterRegistrationBean<StaleDataHeaderFilter> staleDataHeaderFilter(AirportsRoutesResilience resilience) {
        FilterRegistrationBean<StaleDataHeaderFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new StaleDataHeaderFilter(resilience));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(1);
        return registration;
    }
}
