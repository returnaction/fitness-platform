package io.github.returnaction.fitness.videoproof.shared.web;

import io.github.returnaction.fitness.videoproof.shared.web.error.RequestTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Проверяет управляющий запрос после разрешения доступа и до чтения тела в MVC. */
public final class ControlRequestFilter extends OncePerRequestFilter {

    private final HandlerExceptionResolver handlerExceptionResolver;

    public ControlRequestFilter(HandlerExceptionResolver handlerExceptionResolver) {
        this.handlerExceptionResolver = handlerExceptionResolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        HttpServletRequest controlRequest = ControlRequest.withinLimit(request);
        if (controlRequest == null) {
            handlerExceptionResolver.resolveException(request, response, null, new RequestTooLargeException());
            return;
        }

        chain.doFilter(controlRequest, response);
    }
}
