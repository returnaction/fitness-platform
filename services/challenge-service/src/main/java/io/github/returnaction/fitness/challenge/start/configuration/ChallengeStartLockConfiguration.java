package io.github.returnaction.fitness.challenge.start.configuration;

import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Пока один экземпляр Challenge держит блокировку, только он проверяет по расписанию,
 * какие турниры пора запустить или отменить. Срок блокировки отсчитывается по времени PostgreSQL.
 */
@Configuration(proxyBeanMethods = false)
public class ChallengeStartLockConfiguration {
    @Bean
    public LockProvider challengeLockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
            .withJdbcTemplate(new JdbcTemplate(dataSource))
            .usingDbTime()
            .build());
    }
}
