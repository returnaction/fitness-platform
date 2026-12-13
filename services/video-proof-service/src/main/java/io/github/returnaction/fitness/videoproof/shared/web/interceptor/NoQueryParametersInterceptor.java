package io.github.returnaction.fitness.videoproof.shared.web.interceptor;

import io.github.returnaction.fitness.videoproof.shared.web.error.InvalidRequestException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.web.servlet.HandlerInterceptor;

/** Отклоняет запрос с параметрами после "?". Пути задаются в VideoProofWebConfiguration. */
public final class NoQueryParametersInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) {
        if (request.getQueryString() != null) {
            throw new InvalidRequestException();
        }
        return true;
    }
}
