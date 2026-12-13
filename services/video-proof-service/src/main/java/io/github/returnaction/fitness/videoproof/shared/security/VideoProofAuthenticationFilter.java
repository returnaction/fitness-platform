package io.github.returnaction.fitness.videoproof.shared.security;

import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.text.ParseException;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Получает игрока после проверки подписи, срока JWT и сессии на Gateway.
 * Разбор sub не доказывает подлинность JWT. На локальном стенде доверяем процессам на этом компьютере.
 */
final class VideoProofAuthenticationFilter extends OncePerRequestFilter {

    private final SecurityExceptionHandler securityExceptionHandler;

    VideoProofAuthenticationFilter(SecurityExceptionHandler securityExceptionHandler) {
        this.securityExceptionHandler = securityExceptionHandler;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getServletPath().startsWith("/api/v1/video-proof/");
    }

    /** Устанавливает UUID игрока только на время обработки запроса. */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        UUID userId = gatewaySubject(request);
        if (userId == null) {
            securityExceptionHandler.commence(request, response,
                new BadCredentialsException("Invalid authentication context."));
            return;
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of()));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** Только один Bearer с каноническим UUID. Заголовки игрока и ролей не участвуют. */
    private UUID gatewaySubject(HttpServletRequest request) {
        Enumeration<String> headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (!headers.hasMoreElements()) {
            return null;
        }
        String authorization = headers.nextElement();
        if (headers.hasMoreElements() || authorization.contains(",")
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        try {
            String subject = SignedJWT.parse(authorization.substring(7)).getJWTClaimsSet().getSubject();
            if (subject == null) {
                return null;
            }
            UUID userId = UUID.fromString(subject);
            return userId.toString().equals(subject) ? userId : null;
        } catch (ParseException | IllegalArgumentException exception) {
            return null;
        }
    }
}
