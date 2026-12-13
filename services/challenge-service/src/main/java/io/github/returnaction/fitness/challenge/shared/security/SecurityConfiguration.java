package io.github.returnaction.fitness.challenge.shared.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Настраивает доступ к Challenge API и служебным маршрутам при запуске приложения.
 */
@Configuration
public class SecurityConfiguration {

    /**
     * Собирает цепочку безопасности.
     *
     * <ol>
     *   <li>Включает обработку каждого запроса без HTTP-сессии и подключает фильтр автора.</li>
     *   <li>Открывает перечисленные служебные маршруты, а для публикации и чтения заявки требует
     *       аутентификацию.</li>
     *   <li>Закрывает остальные маршруты и передаёт ошибки доступа общему обработчику.</li>
     * </ol>
     */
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
                new ChallengeAuthenticationFilter(securityExceptionHandler),
                UsernamePasswordAuthenticationFilter.class
            )
            .authorizeHttpRequests(requests -> requests
                .requestMatchers(
                    "/actuator/health",
                    "/actuator/health/**",
                    "/actuator/info",
                    "/actuator/prometheus")
                .permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/challenges").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/challenges/me").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/challenges/me/tasks").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/challenges/{challengeId}").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/challenges").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/challenges/{challengeId}/joins").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/challenge-operations/{operationId}").authenticated()
                .anyRequest().denyAll()
            )
            .build();
    }
}
