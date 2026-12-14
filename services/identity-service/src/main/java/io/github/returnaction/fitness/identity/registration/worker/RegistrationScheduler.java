package io.github.returnaction.fitness.identity.registration.worker;

import io.github.returnaction.fitness.identity.registration.repository.RegistrationLeaseRepository;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Запускает создание профилей и кошельков в общем ограниченном пуле. */
@Component
@EnableScheduling
public final class RegistrationScheduler {

    private final UUID profileOwner = UUID.randomUUID();
    private final UUID walletOwner = UUID.randomUUID();
    private final RegistrationLeaseRepository leases;
    private final ProfileCreationProcessor profiles;
    private final WalletCreationProcessor wallets;
    private final RegistrationTaskRunner batchRunner;
    private final int leaseSeconds;

    public RegistrationScheduler(RegistrationLeaseRepository leases, ProfileCreationProcessor profiles,
        WalletCreationProcessor wallets, RegistrationTaskRunner batchRunner,
        @Value("${identity.registration.worker.lease-seconds}") int leaseSeconds) {
        if (leaseSeconds < 16) {
            throw new IllegalArgumentException("Invalid worker lease");
        }
        this.leases = leases;
        this.profiles = profiles;
        this.wallets = wallets;
        this.batchRunner = batchRunner;
        this.leaseSeconds = leaseSeconds;
    }

    /** Запускает обработку регистраций, ожидающих создания профиля. */
    @Scheduled(fixedDelayString = "${identity.registration.worker.poll-ms}")
    public void createProfiles() {
        batchRunner.runPass(() -> leases.claimProfileCreation(profileOwner, 1, leaseSeconds), profiles::process);
    }

    /** Создаёт кошельки для регистраций с готовым профилем. */
    @Scheduled(fixedDelayString = "${identity.registration.worker.poll-ms}")
    public void createWallets() {
        batchRunner.runPass(() -> leases.claimWalletCreation(walletOwner, 1, leaseSeconds), wallets::process);
    }
}
