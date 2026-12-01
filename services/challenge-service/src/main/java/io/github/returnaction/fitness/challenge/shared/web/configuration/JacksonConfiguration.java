package io.github.returnaction.fitness.challenge.shared.web.configuration;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

/**
 * Задаёт правила чтения типов JSON в Challenge API, чтобы опечатка в типе поля стала ошибкой запроса.
 */
@Configuration
public class JacksonConfiguration {
    /**
     * Настраивает Jackson отклонять подмену типов, например дробь для целого поля, число вместо значения
     * перечисления или логическое значение вместо строки.
     */
    @Bean
    JsonMapperBuilderCustomizer publicationInputTypes() {
        return builder -> builder
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Enum, config ->
                config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
            .withCoercionConfig(LogicalType.Textual, config -> {
                config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
                config.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
                config.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
            });
    }
}
