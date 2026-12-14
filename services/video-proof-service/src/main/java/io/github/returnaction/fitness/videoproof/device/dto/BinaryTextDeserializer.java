package io.github.returnaction.fitness.videoproof.device.dto;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/** Запрещает автоматическое преобразование чисел и логических значений JSON в строки Base64URL. */
public final class BinaryTextDeserializer extends ValueDeserializer<String> {
    /** Читает строку без преобразований типа или содержимого. */
    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            return context.reportInputMismatch(String.class, "Expected string");
        }
        return parser.getString();
    }
}
