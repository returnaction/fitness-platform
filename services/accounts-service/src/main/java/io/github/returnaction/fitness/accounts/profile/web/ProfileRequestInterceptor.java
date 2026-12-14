package io.github.returnaction.fitness.accounts.profile.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.HandlerInterceptor;

/** Запрещает кеширование ответов с личными данными профиля. */
public final class ProfileRequestInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) {

        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return true;
    }
}
