package io.github.returnaction.fitness.identity.registration.worker;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.identity.registration.model.RegistrationLease;
import io.github.returnaction.fitness.identity.registration.repository.RegistrationLeaseRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RegistrationSchedulerTest {

    @Test
    void claimsOneProfileAtATimeWithinBatch() {
        var repository = mock(RegistrationLeaseRepository.class);
        var processor = mock(ProfileCreationProcessor.class);
        var lease = new RegistrationLease(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1);
        when(repository.claimProfileCreation(any(), eq(1), eq(30))).thenReturn(List.of(lease));
        try (var runner = new RegistrationTaskRunner(4, 4)) {
            new RegistrationScheduler(repository, processor, mock(WalletCreationProcessor.class), runner, 30)
                    .createProfiles();
        }
        verify(repository, times(4)).claimProfileCreation(any(), eq(1), eq(30));
        verify(processor, times(4)).process(lease);
    }

    @Test
    void claimsOneWalletAtATimeWithinBatch() {
        var repository = mock(RegistrationLeaseRepository.class);
        var processor = mock(WalletCreationProcessor.class);
        var lease = new RegistrationLease(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1);
        when(repository.claimWalletCreation(any(), eq(1), eq(30))).thenReturn(List.of(lease));
        try (var runner = new RegistrationTaskRunner(4, 4)) {
            new RegistrationScheduler(repository, mock(ProfileCreationProcessor.class), processor, runner, 30)
                    .createWallets();
        }
        verify(repository, times(4)).claimWalletCreation(any(), eq(1), eq(30));
        verify(processor, times(4)).process(lease);
    }
}
