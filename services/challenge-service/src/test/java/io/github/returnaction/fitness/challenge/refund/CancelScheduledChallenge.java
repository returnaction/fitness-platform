package io.github.returnaction.fitness.challenge.refund;

import io.github.returnaction.fitness.challenge.ChallengeServiceApplication;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/** Вызывает решение T004 в тестовом Challenge до появления планировщика турниров из T007. */
public class CancelScheduledChallenge {
    public static void main(String[] args) {
        UUID group = UUID.fromString(args[0]);
        try (ConfigurableApplicationContext context = SpringApplication.run(ChallengeServiceApplication.class,
                "--server.port=0", "--challenge.resume-pending-operations.cron=-", "--challenge.refunds.cron=-")) {
            context.getBean(ChallengeStartService.class).startOrCancelChallenge(group);
        }
    }
}
