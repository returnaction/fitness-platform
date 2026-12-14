package io.github.returnaction.fitness.videoproof.device.dto;

import java.util.UUID;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.jdk.UUIDDeserializer;

/** По умолчанию Jackson также принимает UUID в Base64 и отбрасывает пробелы. */
public final class ChallengeIdDeserializer extends UUIDDeserializer {
    /** Передаёт штатному разбору UUID только полную строковую запись. */
    @Override
    public UUID deserialize(JsonParser parser, DeserializationContext context) {
        if (!parser.hasToken(JsonToken.VALUE_STRING) || parser.getString().length() != 36) {
            return context.reportInputMismatch(UUID.class, "Expected UUID");
        }
        return super._deserialize(parser.getString(), context);
    }
}
