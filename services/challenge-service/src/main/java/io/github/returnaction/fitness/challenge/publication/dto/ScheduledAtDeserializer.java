package io.github.returnaction.fitness.challenge.publication.dto;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdScalarDeserializer;

/**
 * Читает из JSON время назначенного старта в UTC, сохраняя единый формат для всех заявок.
 */
public final class ScheduledAtDeserializer extends StdScalarDeserializer<Instant> {
    /**
     * Указывает Jackson, что результат разбора даты старта имеет тип {@link java.time.Instant}.
     */
    public ScheduledAtDeserializer() {
        super(Instant.class);
    }

    /**
     * Принимает строку с датой в UTC и окончанием {@code Z} или {@code +00:00}. Передаёт ошибку формата
     * Jackson, чтобы API мог указать поле времени старта.
     */
    @Override
    public Instant deserialize(JsonParser parser, DeserializationContext context) {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            return (Instant) context.handleUnexpectedToken(Instant.class, parser);
        }
        String text = parser.getString();
        if (text.endsWith("Z") || text.endsWith("+00:00")) {
            try {
                return Instant.parse(text);
            } catch (DateTimeParseException ignored) {
                // Return the same field error for all invalid dates.
            }
        }
        return (Instant) context.handleWeirdStringValue(Instant.class, text, "Expected a UTC timestamp.");
    }
}
