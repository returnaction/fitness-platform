package io.github.returnaction.fitness.identity.session.model;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/** Refresh-токен формата UUID.secret. В базу записывается только хеш секрета. */
public final class RefreshToken {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final int SECRET_BYTES = 32;

    private final UUID id;
    private final byte[] secret;

    private RefreshToken(UUID id, byte[] secret) {
        this.id = id;
        this.secret = secret;
    }

    /** Создаёт независимый секрет и идентификатор нового токена. */
    public static RefreshToken generate() {
        byte[] secret = new byte[SECRET_BYTES];
        RANDOM.nextBytes(secret);
        return new RefreshToken(UUID.randomUUID(), secret);
    }

    /** Возвращает null при неверном формате, чтобы вызывающий сервис выбрал ответ. */
    public static RefreshToken parse(String value) {
        if (value == null || value.length() != 80 || value.charAt(36) != '.') {
            return null;
        }
        try {
            UUID id = UUID.fromString(value.substring(0, 36));
            byte[] secret = Base64.getUrlDecoder().decode(value.substring(37));
            RefreshToken token = new RefreshToken(id, secret);
            return secret.length == SECRET_BYTES && token.encoded().equals(value) ? token : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public UUID id() {
        return id;
    }

    /** Возвращает значение токена для передачи клиенту. */
    public String encoded() {
        return id + "." + ENCODER.encodeToString(secret);
    }

    /** Вычисляет SHA-256 секрета для записи или сверки с базой. */
    public byte[] hash() {
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
