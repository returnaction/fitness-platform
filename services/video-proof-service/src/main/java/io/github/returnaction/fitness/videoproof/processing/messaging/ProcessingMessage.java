package io.github.returnaction.fitness.videoproof.processing.messaging;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Единственный формат внутреннего сообщения. В очередь не передаются пути и данные передачи. */
final class ProcessingMessage {
    static final String QUEUE = "video.processing";
    private static final String TYPE = "video.processing.v1";
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    private ProcessingMessage() {
    }

    static Message create(UUID jobId) {
        MessageProperties properties = new MessageProperties();
        properties.setType(TYPE);
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        return new Message(JSON.writeValueAsBytes(Map.of("jobId", jobId)), properties);
    }

    static Optional<UUID> read(Message message) {
        MessageProperties properties = message.getMessageProperties();
        if (!TYPE.equals(properties.getType())
            || !MessageProperties.CONTENT_TYPE_JSON.equals(properties.getContentType())
            || properties.getReceivedDeliveryMode() != MessageDeliveryMode.PERSISTENT
            || message.getBody().length > 1024) {
            return Optional.empty();
        }
        try {
            String body = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(message.getBody())).toString();
            JsonNode root = JSON.readTree(body);
            if (root.size() != 1 || !root.path("jobId").isString()) {
                return Optional.empty();
            }
            String text = root.get("jobId").asString();
            UUID id = UUID.fromString(text);
            return id.toString().equalsIgnoreCase(text) ? Optional.of(id) : Optional.empty();
        } catch (CharacterCodingException | JacksonException | IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }
}
