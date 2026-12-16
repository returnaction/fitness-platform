package io.github.returnaction.fitness.videoproof.shared.security;

import com.nimbusds.jwt.JWTClaimsSet;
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
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Получает игрока после проверки подписи, срока JWT и сессии на Gateway.
 * Разбор sub не доказывает подлинность JWT. На локальном стенде доверяем процессам на этом компьютере.
 */
final class VideoProofAuthenticationFilter extends OncePerRequestFilter {

    private static final String INVALID_CONTEXT = "Invalid authentication context.";

    private final SecurityExceptionHandler securityExceptionHandler;

    VideoProofAuthenticationFilter(SecurityExceptionHandler securityExceptionHandler) {
        this.securityExceptionHandler = securityExceptionHandler;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getServletPath().startsWith("/api/v1/video-proof/");
    }

    /** Устанавливает игрока из проверенного Gateway токена на время одного запроса. */
    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {

        UsernamePasswordAuthenticationToken authentication;
        try {
            authentication = readAuthentication(request);
        } catch (BadCredentialsException exception) {
            SecurityContextHolder.clearContext();
            securityExceptionHandler.commence(request, response, exception);
            return;
        } catch (ParseException | IllegalArgumentException exception) {
            SecurityContextHolder.clearContext();
            securityExceptionHandler.commence(request, response, new BadCredentialsException(INVALID_CONTEXT));
            return;
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);

        try {
            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** Берёт UUID из sub единственного Bearer-токена. Для операций игрока роли не требуются. */
    private UsernamePasswordAuthenticationToken readAuthentication(HttpServletRequest request) throws ParseException {
        Enumeration<String> headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (!headers.hasMoreElements()) {
            throw new BadCredentialsException(INVALID_CONTEXT);
        }

        String authorization = headers.nextElement();
        if (headers.hasMoreElements() || authorization.contains(",")
            || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new BadCredentialsException(INVALID_CONTEXT);
        }

        String token = authorization.substring(7);
        JWTClaimsSet claims = SignedJWT.parse(token).getJWTClaimsSet();
        String subject = claims.getSubject();
        if (subject == null) {
            throw new BadCredentialsException(INVALID_CONTEXT);
        }

        UUID userId = UUID.fromString(subject);
        if (!userId.toString().equals(subject)) {
            throw new BadCredentialsException(INVALID_CONTEXT);
        }

        List<String> roles = claims.getStringListClaim("roles");
        if (roles == null || !roles.contains("MODERATOR")) {
            return new UsernamePasswordAuthenticationToken(userId, null, List.of());
        }
        String session = claims.getStringClaim("sid");
        if (session == null) {
            throw new BadCredentialsException(INVALID_CONTEXT);
        }
        UsernamePasswordAuthenticationToken moderator = new UsernamePasswordAuthenticationToken(
            userId, null, List.of(new SimpleGrantedAuthority("MODERATOR"))
        );
        moderator.setDetails(UUID.fromString(session));
        return moderator;
    }
}
