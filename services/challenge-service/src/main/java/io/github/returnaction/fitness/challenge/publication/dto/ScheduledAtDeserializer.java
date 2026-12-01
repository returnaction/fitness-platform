package io.github.returnaction.fitness.challenge.publication.dto;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdScalarDeserializer;

public final class ScheduledAtDeserializer extends StdScalarDeserializer<Instant> {
    public ScheduledAtDeserializer() {
        super(Instant.class);
    }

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
