package io.github.returnaction.fitness.videoproof.shared.web.configuration;

import io.github.returnaction.fitness.videoproof.shared.web.ControlRequestFilter;
import io.github.returnaction.fitness.videoproof.shared.web.RequestIdFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Назначает идентификатор до Spring Security и проверяет размер тела после проверки доступа. */
@Configuration
public class ServletFiltersConfiguration {

    @Bean
    FilterRegistrationBean<RequestIdFilter> requestIdFilterRegistration() {
        FilterRegistrationBean<RequestIdFilter> registration = new FilterRegistrationBean<>(new RequestIdFilter());
        registration.setName("requestIdFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    FilterRegistrationBean<ControlRequestFilter> controlRequestFilterRegistration(
            @Lazy @Qualifier("handlerExceptionResolver") HandlerExceptionResolver handlerExceptionResolver) {
        ControlRequestFilter filter = new ControlRequestFilter(handlerExceptionResolver);
        FilterRegistrationBean<ControlRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setName("controlRequestFilter");
        registration.addUrlPatterns("/api/v1/video-proof/*");
        registration.setOrder(0);
        return registration;
    }
}
