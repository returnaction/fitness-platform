package io.github.returnaction.fitness.videoproof.shared.web.configuration;

import io.github.returnaction.fitness.videoproof.shared.web.interceptor.NoQueryParametersInterceptor;
import io.github.returnaction.fitness.videoproof.shared.web.interceptor.NoStoreResponseInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Задаёт правила кеширования и параметров запроса для управляющих операций Video Proof. */
@Configuration
public class VideoProofWebConfiguration implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new NoStoreResponseInterceptor())
            .order(0)
            .addPathPatterns(
                "/api/v1/video-proof/tasks/{taskId}/preparation",
                "/api/v1/video-proof/devices/registration-challenges",
                "/api/v1/video-proof/devices",
                "/api/v1/video-proof/capture-attempts",
                "/api/v1/video-proof/capture-attempts/{attemptId}/start",
                "/api/v1/video-proof/capture-attempts/{attemptId}/prompts/{promptId}/complete",
                "/api/v1/video-proof/capture-attempts/{attemptId}/commitments",
                "/api/v1/video-proof/capture-attempts/{attemptId}/final-prompt",
                "/api/v1/video-proof/capture-attempts/{attemptId}/finish",
                "/api/v1/video-proof/capture-attempts/{attemptId}/abort",
                "/api/v1/video-proof/capture-attempts/{attemptId}",
                "/api/v1/video-proof/submissions/{submissionId}/upload-urls",
                "/api/v1/video-proof/submissions/{submissionId}/confirm-parts",
                "/api/v1/video-proof/submissions/{submissionId}"
            );

        registry.addInterceptor(new NoQueryParametersInterceptor())
            .order(1)
            .addPathPatterns(
                "/api/v1/video-proof/tasks/{taskId}/preparation",
                "/api/v1/video-proof/devices/registration-challenges",
                "/api/v1/video-proof/devices",
                "/api/v1/video-proof/capture-attempts",
                "/api/v1/video-proof/capture-attempts/{attemptId}/start",
                "/api/v1/video-proof/capture-attempts/{attemptId}/prompts/{promptId}/complete",
                "/api/v1/video-proof/capture-attempts/{attemptId}/commitments",
                "/api/v1/video-proof/capture-attempts/{attemptId}/final-prompt",
                "/api/v1/video-proof/capture-attempts/{attemptId}/finish",
                "/api/v1/video-proof/capture-attempts/{attemptId}/abort",
                "/api/v1/video-proof/capture-attempts/{attemptId}",
                "/api/v1/video-proof/submissions/{submissionId}/upload-urls",
                "/api/v1/video-proof/submissions/{submissionId}/confirm-parts",
                "/api/v1/video-proof/submissions/{submissionId}"
            );
    }
}
