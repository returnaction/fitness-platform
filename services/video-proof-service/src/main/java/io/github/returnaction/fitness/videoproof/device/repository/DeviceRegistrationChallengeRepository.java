package io.github.returnaction.fitness.videoproof.device.repository;

import io.github.returnaction.fitness.videoproof.device.entity.DeviceRegistrationChallengeEntity;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegistrationAttempt;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegistrationChallengeRow;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Сериализует выдачи одного игрока и удаляет значения по окончании хранения. */
public interface DeviceRegistrationChallengeRepository extends Repository<DeviceRegistrationChallengeEntity, UUID> {

    /** Отдельная команда позволяет следующему SELECT увидеть выдачу предыдущей транзакции. */
    @Query(value = "select 1 from pg_advisory_xact_lock(:key)", nativeQuery = true)
    int lockPlayer(@Param("key") long key);

    /**
     * Старейшая из последних N выдач определяет освобождение квоты даже после уменьшения лимита.
     * Агрегат всегда даёт одну строку. От погашения защищаем только найденную выдачу.
     */
    @Query(value = """
        select quota.total as "requestCount", quota.oldest as "oldestRequestAt",
               issued.id, issued.challenge, issued.expires_at as "expiresAt", issued.consumed_at as "consumedAt"
          from (
              select count(*) as total, min(created_at) as oldest
                from (
                    select created_at
                      from device_registration_challenges
                     where user_id = :userId and created_at > :windowStart
                     order by created_at desc
                     limit :maxRequests
                ) recent
          ) quota
          left join (
              select id, challenge, expires_at, consumed_at
                from device_registration_challenges
               where user_id = :userId and idempotency_key = :idempotencyKey
               for share
          ) issued on true
        """, nativeQuery = true)
    RegistrationChallengeRow findChallengeAndQuota(@Param("userId") UUID userId,
                                                    @Param("idempotencyKey") UUID idempotencyKey,
                                                    @Param("windowStart") Instant windowStart,
                                                    @Param("maxRequests") int maxRequests);

    DeviceRegistrationChallengeEntity save(DeviceRegistrationChallengeEntity challenge);

    /** Чтение до проверки сертификатов не удерживает блокировку строки. */
    @Query("""
        select c.challenge as challenge, c.expiresAt as expiresAt, c.deviceId as deviceId
          from DeviceRegistrationChallengeEntity c
         where c.id = :id and c.userId = :userId
        """)
    Optional<RegistrationAttempt> findForRegistration(@Param("id") UUID id, @Param("userId") UUID userId);

    /** Блокирует только ту выдачу игрока, для которой проверена подпись. */
    @Query(value = """
        select * from device_registration_challenges
         where id = :id and user_id = :userId and challenge = :challenge
         for update
        """, nativeQuery = true)
    Optional<DeviceRegistrationChallengeEntity> lockForRegistration(@Param("id") UUID id,
                                                                   @Param("userId") UUID userId,
                                                                   @Param("challenge") byte[] challenge);

    /** Удаляет одну партию, пропуская строки, занятые другим экземпляром. */
    @Transactional
    @Modifying
    @Query(value = """
        delete from device_registration_challenges
         where id in (
             select id
               from device_registration_challenges
              where expires_at <= :cutoff
              order by expires_at, id
              limit :batchSize
              for update skip locked
         )
        """, nativeQuery = true)
    int deleteExpiredBatch(@Param("cutoff") Instant cutoff, @Param("batchSize") int batchSize);
}
