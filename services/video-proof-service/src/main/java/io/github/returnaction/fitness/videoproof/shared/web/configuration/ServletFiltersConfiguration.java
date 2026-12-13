package io.github.returnaction.fitness.videoproof.shared.web.configuration;

import io.github.returnaction.fitness.videoproof.shared.web.RequestIdFilter;
import io.github.returnaction.fitness.videoproof.shared.web.VideoProofRequestFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Назначает ID до Spring Security и применяет правила Video Proof после проверки доступа. */
@Configuration
public class ServletFiltersConfiguration {

    /** ID нужен и для ответов 401 и 403. */
    @Bean
    FilterRegistrationBean<RequestIdFilter> requestIdFilterRegistration() {
        FilterRegistrationBean<RequestIdFilter> registration = new FilterRegistrationBean<>(new RequestIdFilter());
        registration.setName("requestIdFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    /** До этого фильтра доходят только операции, явно разрешённые в SecurityConfiguration. */
    @Bean
    FilterRegistrationBean<VideoProofRequestFilter> videoProofRequestFilterRegistration(
            @Lazy @Qualifier("handlerExceptionResolver") HandlerExceptionResolver handlerExceptionResolver) {
        VideoProofRequestFilter filter = new VideoProofRequestFilter(handlerExceptionResolver);
        FilterRegistrationBean<VideoProofRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setName("videoProofRequestFilter");
        registration.addUrlPatterns("/api/v1/video-proof/*");
        registration.setOrder(0);
        return registration;
    }
}
