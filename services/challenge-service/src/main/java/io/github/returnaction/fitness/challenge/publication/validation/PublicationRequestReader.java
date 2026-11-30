package io.github.returnaction.fitness.challenge.publication.validation;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

@Component
public class PublicationRequestReader {
    private final JsonMapper mapper;

    public PublicationRequestReader(JsonMapper mapper) {
        this.mapper = mapper.rebuild()
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Enum, config -> config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
            .build();
    }

    public CreateChallengeRequest read(JsonNode body) {
        if (!body.isObject()) {
            throw new InvalidProgramException("program", "invalid_value");
        }
        var start = body.path("start");
        var date = start.path("scheduledAt");
        if (!date.isMissingNode() && !date.isNull() && !(date.isString()
            && (date.asString().endsWith("Z") || date.asString().endsWith("+00:00")))) {
            throw new InvalidProgramException("start.scheduledAt", "invalid_format");
        }
        var extension = start.path("extension");
        if (extension.isObject() && !extension.has("intervalSeconds")) {
            throw new InvalidProgramException("start.extension.intervalSeconds", "required");
        }
        try {
            return mapper.treeToValue(body, CreateChallengeRequest.class);
        } catch (JacksonException exception) {
            var path = new StringBuilder();
            for (var part : exception.getPath()) {
                if (part.getPropertyName() == null) {
                    path.append('[').append(part.getIndex()).append(']');
                } else {
                    if (!path.isEmpty()) {
                        path.append('.');
                    }
                    path.append(part.getPropertyName());
                }
            }
            throw new InvalidProgramException(path.isEmpty() ? "program" : path.toString(), "invalid_value");
        }
    }
}
