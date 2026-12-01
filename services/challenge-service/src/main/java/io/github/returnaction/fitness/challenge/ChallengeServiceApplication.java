package io.github.returnaction.fitness.challenge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Запускает Challenge Service и включает планировщик восстановления публикаций.
 */
@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class ChallengeServiceApplication {

    /**
     * Задаёт для публикации системные часы UTC. По ним сервис проверяет время старта и рассчитывает время
     * следующей попытки.
     */
    @org.springframework.context.annotation.Bean
    java.time.Clock publicationClock() {
        return java.time.Clock.systemUTC();
    }

    /**
     * Запускает приложение Spring Boot с переданными параметрами.
     */
    public static void main(String[] args) {
        SpringApplication.run(ChallengeServiceApplication.class, args);
    }
}
