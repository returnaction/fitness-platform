package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.ATTESTATION_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;

import io.github.returnaction.fitness.videoproof.device.security.AndroidRevocationClient.Snapshot;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** Проверяет цепочку по общему для экземпляра сервиса снимку статусов Google. */
public class AndroidRevocationList implements AutoCloseable {
    private final AndroidRevocationClient client;
    private final Clock clock;
    private Snapshot cached;
    private CompletableFuture<Snapshot> pending;

    public AndroidRevocationList(Clock clock, Duration timeout) {
        this(new AndroidRevocationClient(clock, timeout), clock);
    }

    AndroidRevocationList(AndroidRevocationClient client, Clock clock) {
        this.client = client;
        this.clock = clock;
    }

    /** Отклоняет REVOKED и SUSPENDED, отличая их от недоступного или повреждённого списка. */
    public void check(List<X509Certificate> chain) {
        Snapshot snapshot;
        try {
            snapshot = current().get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
        } catch (ExecutionException unavailable) {
            throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
        }
        for (X509Certificate certificate : chain) {
            if (snapshot.serials().contains(certificate.getSerialNumber().toString(16))) {
                throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
            }
        }
    }

    /** Параллельные проверки одного экземпляра ждут одну загрузку, включая получение всего тела. */
    private synchronized CompletableFuture<Snapshot> current() {
        Instant now = clock.instant();
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return CompletableFuture.completedFuture(cached);
        }
        if (pending != null) {
            return pending;
        }
        pending = client.fetch(now);
        return pending.whenComplete(this::finish);
    }

    /** Не сохраняет просроченные ответы. После ошибки следующий вызов снова обращается к Google. */
    private synchronized void finish(Snapshot snapshot, Throwable failure) {
        cached = failure == null && clock.instant().isBefore(snapshot.expiresAt()) ? snapshot : null;
        pending = null;
    }

    @Override
    public void close() {
        client.close();
    }
}
