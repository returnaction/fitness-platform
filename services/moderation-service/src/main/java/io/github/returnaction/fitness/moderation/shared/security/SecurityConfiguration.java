package io.github.returnaction.fitness.moderation.shared.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Настраивает доступ к Moderation API и служебным маршрутам при запуске приложения.
 */
@Configuration
public class SecurityConfiguration {

    /** Для stateless Bearer API без cookie отключает CSRF и требует роль модератора. */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            SecurityExceptionHandler securityExceptionHandler) throws Exception {
        return http
            .csrf(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .sessionManagement(sessions ->
                sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint(securityExceptionHandler)
                .accessDeniedHandler(securityExceptionHandler)
            )
            .addFilterBefore(
                new ModerationAuthenticationFilter(securityExceptionHandler),
                UsernamePasswordAuthenticationFilter.class
            )
            .authorizeHttpRequests(requests -> requests
                .requestMatchers(
                    "/actuator/health",
                    "/actuator/health/**",
                    "/actuator/info",
                    "/actuator/prometheus")
                .permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/moderation/review-cases",
                    "/api/v1/moderation/review-cases/{id}").hasRole("MODERATOR")
                .requestMatchers(HttpMethod.POST, "/api/v1/moderation/review-cases/{id}/decisions")
                    .hasRole("MODERATOR")
                .anyRequest().denyAll()
            )
            .build();
    }
}
