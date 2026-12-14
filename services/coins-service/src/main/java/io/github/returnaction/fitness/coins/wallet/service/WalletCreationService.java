package io.github.returnaction.fitness.coins.wallet.service;

import java.util.UUID;
import io.github.returnaction.fitness.coins.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Создаёт кошелёк только при отсутствии и не меняет существующий баланс. */
@Service
@RequiredArgsConstructor
public class WalletCreationService {

    private final WalletRepository walletRepository;

    @Transactional
    public void createWalletIfAbsent(UUID userId) {
        walletRepository.insertIfAbsent(userId);
    }
}
