package io.github.returnaction.fitness.moderation.shared.web.configuration;

import io.github.returnaction.fitness.moderation.shared.web.RequestIdFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Назначает requestId до Spring Security, в том числе для ответов 401 и 403.
 */
@Configuration
public class ServletFiltersConfiguration {

    /**
     * Подключает фильтр ID ко всем путям с наивысшим приоритетом, чтобы ID попал даже в ответ на отказ
     * Spring Security.
     */
    @Bean
    FilterRegistrationBean<RequestIdFilter> requestIdFilterRegistration() {
        FilterRegistrationBean<RequestIdFilter> registration = new FilterRegistrationBean<>(new RequestIdFilter());
        registration.setName("requestIdFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
