package io.github.returnaction.fitness.videoproof.shared.web;

import java.util.UUID;

/**
 * Выбирает ID для связи запроса с журналом. При отсутствии или ошибке разбора заголовка выдаёт новый
 * UUID, чтобы запрос можно было обработать.
 */
public final class RequestIdResolver {

    /**
     * Закрывает создание экземпляров: фильтр вызывает статический метод выбора ID.
     */
    private RequestIdResolver() {
    }

    /**
     * Пробует прочитать UUID из заголовка. Для пустого или неразбираемого значения создаёт случайный ID
     * запроса.
     */
    public static UUID parseOrGenerate(String requestIdHeader) {
        if (requestIdHeader == null || requestIdHeader.isBlank()) {
            return UUID.randomUUID();
        }

        try {
            return UUID.fromString(requestIdHeader);
        } catch (IllegalArgumentException exception) {
            return UUID.randomUUID();
        }
    }
}
