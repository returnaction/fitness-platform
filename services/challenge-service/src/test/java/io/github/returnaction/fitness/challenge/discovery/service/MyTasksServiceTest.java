package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse;
import io.github.returnaction.fitness.challenge.discovery.repository.MyTasksRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Проверяет выбор единственного момента для запроса и ответа. */
class MyTasksServiceTest {

    @Test
    void readsClockOnceForQueryAndResponse() {
        Clock clock = mock(Clock.class);
        MyTasksRepository repository = mock(MyTasksRepository.class);
        UUID player = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-12T16:04:59.999999900Z");
        when(clock.instant()).thenReturn(now, now.plusNanos(100));
        MyTasksService service = new MyTasksService(clock, repository, mock(PublishedTaskReader.class));

        MyTasksResponse result = service.getMyTasks(player);

        assertThat(result.serverTime()).isEqualTo(now);
        verify(clock).instant();
        verify(repository).findCurrentTasks(player, now, Instant.parse("2026-12-11T16:04:59.999999Z"));
        verifyNoMoreInteractions(clock, repository);
    }
}
