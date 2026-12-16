package io.github.returnaction.fitness.videoproof.shared.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Настраивает доступ к Video Proof API и служебным маршрутам при запуске приложения.
 */
@Configuration
public class SecurityConfiguration {

    /**
     * Собирает цепочку безопасности.
     *
     * <ol>
     *   <li>Включает обработку каждого запроса без HTTP-сессии и подключает фильтр игрока.</li>
     *   <li>Открывает перечисленные служебные маршруты, а для операций Video Proof требует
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
                new VideoProofAuthenticationFilter(securityExceptionHandler),
                UsernamePasswordAuthenticationFilter.class
            )
            .authorizeHttpRequests(requests -> requests
                .requestMatchers(
                    "/actuator/health",
                    "/actuator/health/**",
                    "/actuator/info",
                    "/actuator/prometheus")
                .permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/video-proof/tasks/{taskId}/preparation").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/devices/registration-challenges").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/devices").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/capture-attempts").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/capture-attempts/{attemptId}/start").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/capture-attempts/{attemptId}/prompts/{promptId}/complete").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/capture-attempts/{attemptId}/commitments").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/capture-attempts/{attemptId}/final-prompt").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/capture-attempts/{attemptId}/finish").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/capture-attempts/{attemptId}/abort").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/video-proof/capture-attempts/{attemptId}").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/submissions/{submissionId}/upload-urls").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/video-proof/submissions/{submissionId}/confirm-parts").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/video-proof/submissions/{submissionId}").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/video-proof/assets/{assetId}/playback")
                    .hasAuthority("MODERATOR")
                .anyRequest().denyAll()
            )
            .build();
    }
}
