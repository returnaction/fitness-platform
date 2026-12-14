package io.github.returnaction.fitness.gateway.security.session;

import io.github.returnaction.fitness.gateway.error.GatewayErrorCode;
import io.github.returnaction.fitness.gateway.error.GatewayErrorWriter;
import io.github.returnaction.fitness.gateway.error.SecurityErrorHandler;
import io.github.returnaction.fitness.gateway.request.RequestIdResolver;
import io.github.returnaction.fitness.gateway.routing.RouteAccessPolicy;
import io.github.returnaction.fitness.gateway.timeout.RequestDeadlineFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@RequiredArgsConstructor
public final class SessionVerificationFilter extends OncePerRequestFilter {

    private final RouteAccessPolicy accessPolicy;
    private final SessionVerificationClient sessionClient;
    private final SecurityErrorHandler securityErrors;
    private final GatewayErrorWriter errorWriter;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !accessPolicy.protectedRequests().matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
        FilterChain chain) throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuth) || !jwtAuth.isAuthenticated()) {
            rejectAuthentication(request, response);
            return;
        }
        var token = jwtAuth.getToken();
        String requestId = RequestIdResolver.getOrCreate(request);
        final boolean active;
        try {
            active = sessionClient.isActive(token.getSubject(), token.getClaimAsString("sid"), requestId,
                    RequestDeadlineFilter.requireDeadline(request));
        } catch (SessionVerificationUnavailableException exception) {
            SecurityContextHolder.clearContext();
            errorWriter.write(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    GatewayErrorCode.IDENTITY_UNAVAILABLE, requestId);
            return;
        }
        if (!active) {
            rejectAuthentication(request, response);
            return;
        }
        chain.doFilter(request, response);
    }

    private void rejectAuthentication(HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException {
        SecurityContextHolder.clearContext();
        securityErrors.commence(request, response, new BadCredentialsException("Invalid access token"));
    }
}
