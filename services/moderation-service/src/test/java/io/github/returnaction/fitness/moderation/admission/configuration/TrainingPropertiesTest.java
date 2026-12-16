package io.github.returnaction.fitness.moderation.admission.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;

/** Проверяет регистрацию списка только для локального стенда. */
class TrainingPropertiesTest {
    private static final String PROPERTY = "moderation.training.submissions=";
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(Settings.class);

    @Test
    void noTrainingInServerProfilesEvenIfLocalIsAlsoActive() {
        for (String profile : new String[]{"production", "dev", "local,production", "local,dev"}) {
            runner.withPropertyValues("spring.profiles.active=" + profile, PROPERTY + UUID.randomUUID())
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(TrainingProperties.class));
        }
    }

    @Test
    void bindsLocalYamlWithEmptyAndExplicitTestPermissions() throws IOException {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-local.yaml"));
        ResourcePropertySource testEnvironment = new ResourcePropertySource("classpath:test-environment.properties");
        String key = "MODERATION_TRAINING_SUBMISSIONS";
        assertThat(testEnvironment.getProperty(key)).isEqualTo("");
        ApplicationContextRunner local = runner.withPropertyValues("spring.profiles.active=local")
            .withInitializer(context -> context.getEnvironment().getPropertySources()
                .addFirst(new PropertiesPropertySource("localYaml", yaml.getObject())));
        local.withPropertyValues(key + "=" + testEnvironment.getProperty(key))
            .run(context -> assertThat(context.getBean(TrainingProperties.class).submissions()).isEmpty());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        local.withPropertyValues(key + "=" + first + "," + second)
            .run(context -> assertThat(context.getBean(TrainingProperties.class).submissions())
                .containsExactlyInAnyOrder(first, second));
    }

    @Test
    void localRequiresExplicitIdentifiersAndRejectsConfigurationErrors() {
        ApplicationContextRunner local = runner.withPropertyValues("spring.profiles.active=local");
        local.run(context -> assertThat(context.getBean(TrainingProperties.class).submissions()).isEmpty());
        local.withPropertyValues(PROPERTY)
            .run(context -> assertThat(context.getBean(TrainingProperties.class).submissions()).isEmpty());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        local.withPropertyValues(PROPERTY + first + "," + second + "," + first)
            .run(context -> assertThat(context.getBean(TrainingProperties.class).submissions())
                .containsExactlyInAnyOrder(first, second));
        local.withPropertyValues(PROPERTY + "invalid").run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @ConfigurationPropertiesScan(basePackageClasses = TrainingProperties.class)
    static class Settings {
    }
}
