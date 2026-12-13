package io.github.returnaction.fitness.videoproof.shared.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ContentTooLargeException;
import org.springframework.web.server.ServerWebInputException;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Проверяет управляющие запросы Video Proof после Spring Security. Видео загружается отдельно в S3. */
public final class VideoProofRequestFilter extends OncePerRequestFilter {

    private static final int DEVICE_REGISTRATION_LIMIT = 65_536;
    private static final int DEFAULT_LIMIT = 16_384;

    private final HandlerExceptionResolver exceptionResolver;

    public VideoProofRequestFilter(HandlerExceptionResolver exceptionResolver) {
        this.exceptionResolver = exceptionResolver;
    }

    /** Проверяет размер тела и отсутствие параметров в URL до вызова контроллера. */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        int limit = "/api/v1/video-proof/devices".equals(request.getServletPath())
            ? DEVICE_REGISTRATION_LIMIT : DEFAULT_LIMIT;
        long size = request.getContentLengthLong();
        HttpServletRequest requestForController = request;

        if (size < 0) {
            // Без Content-Length первый байт сверх лимита уже доказывает превышение.
            byte[] body = request.getInputStream().readNBytes(limit + 1);
            size = body.length;
            requestForController = new BufferedBodyRequest(request, body);
        }

        if (size > limit) {
            exceptionResolver.resolveException(request, response, null, new ContentTooLargeException(null));
            return;
        }

        if (request.getQueryString() != null) {
            exceptionResolver.resolveException(request, response, null,
                new ServerWebInputException("Query parameters are not allowed."));
            return;
        }

        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        filterChain.doFilter(requestForController, response);
    }
}
