package io.github.returnaction.fitness.challenge.discovery.dto;

import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.ServletRequestBindingException;

import java.util.Set;
import java.util.UUID;

/**
 * Размер страницы и исключительная граница по UUID из параметров GET.
 */
public record ChallengePageRequest(int limit, UUID cursor) {

    /**
     * Проверяет имена и значения параметров страницы. Без limit выдаётся до 20 карточек.
     */
    public static ChallengePageRequest parse(MultiValueMap<String, String> parameters)
        throws ServletRequestBindingException {

        if (!Set.of("limit", "cursor").containsAll(parameters.keySet())
            || parameters.values().stream().anyMatch(values -> values.size() != 1)) {
            throw new ServletRequestBindingException("Invalid page parameters");
        }
        String limitValue = parameters.getFirst("limit");
        String cursorValue = parameters.getFirst("cursor");
        try {
            int limit = limitValue == null ? 20 : Integer.parseInt(limitValue);
            UUID cursor = cursorValue == null ? null : UUID.fromString(cursorValue);
            if (limit < 1 || limit > 100 || (cursor != null && !cursor.toString().equalsIgnoreCase(cursorValue))) {
                throw new ServletRequestBindingException("Invalid page parameters");
            }
            return new ChallengePageRequest(limit, cursor);
        } catch (IllegalArgumentException invalidFormat) {
            throw new ServletRequestBindingException("Invalid page parameters");
        }
    }
}
