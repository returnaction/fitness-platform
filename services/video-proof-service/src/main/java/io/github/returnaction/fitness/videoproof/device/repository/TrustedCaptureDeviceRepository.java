package io.github.returnaction.fitness.videoproof.device.repository;

import io.github.returnaction.fitness.videoproof.device.entity.TrustedCaptureDeviceEntity;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegisteredDevice;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Сохраняет ключ один раз и читает регистрацию только в пределах аккаунта. */
public interface TrustedCaptureDeviceRepository extends Repository<TrustedCaptureDeviceEntity, UUID> {

    Optional<RegisteredDevice> findByIdAndUserId(UUID id, UUID userId);

    /** Только конфликт отпечатка даёт ноль строк. Остальные ошибки БД прерывают транзакцию. */
    @Modifying
    @Query(value = """
        insert into trusted_capture_devices
            (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
        values (:id, :userId, :publicKey, :fingerprint, 'ACTIVE', :mode, :createdAt)
        on conflict on constraint trusted_capture_devices_fingerprint_uk do nothing
        """, nativeQuery = true)
    int insert(@Param("id") UUID id, @Param("userId") UUID userId, @Param("publicKey") byte[] publicKey,
               @Param("fingerprint") byte[] fingerprint, @Param("mode") String mode,
               @Param("createdAt") Instant createdAt);
}
