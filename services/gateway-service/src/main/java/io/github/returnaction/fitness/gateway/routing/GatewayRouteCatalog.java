package io.github.returnaction.fitness.gateway.routing;

import java.util.List;

import static io.github.returnaction.fitness.gateway.routing.RouteAccess.AUTHENTICATED;
import static io.github.returnaction.fitness.gateway.routing.RouteAccess.PUBLIC;
import static io.github.returnaction.fitness.gateway.routing.UpstreamId.ACCOUNT;
import static io.github.returnaction.fitness.gateway.routing.UpstreamId.COINS;
import static io.github.returnaction.fitness.gateway.routing.UpstreamId.EXERCISE_CATALOG;
import static io.github.returnaction.fitness.gateway.routing.UpstreamId.IDENTITY;
import static io.github.returnaction.fitness.gateway.routing.UpstreamId.VIDEO_PROOF;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

public final class GatewayRouteCatalog {

    private static final List<GatewayRoute> ROUTES = List.of(
            new GatewayRoute(POST, "/api/v1/auth/register", IDENTITY, PUBLIC),
            new GatewayRoute(POST, "/api/v1/auth/login", IDENTITY, PUBLIC),
            new GatewayRoute(POST, "/api/v1/auth/refresh", IDENTITY, PUBLIC),
            new GatewayRoute(POST, "/api/v1/auth/logout", IDENTITY, PUBLIC),
            new GatewayRoute(POST, "/api/v1/auth/logout-all", IDENTITY, AUTHENTICATED),

            new GatewayRoute(GET, "/api/v1/accounts/me", ACCOUNT, AUTHENTICATED),
            new GatewayRoute(PUT, "/api/v1/accounts/me", ACCOUNT, AUTHENTICATED),

            new GatewayRoute(GET, "/api/v1/coins/me", COINS, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/coins/daily-reward/status", COINS, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/coins/daily-reward/claims", COINS, AUTHENTICATED),

            new GatewayRoute(GET, "/api/v1/challenges", UpstreamId.CHALLENGE, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/challenges/me", UpstreamId.CHALLENGE, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/challenges/me/tasks", UpstreamId.CHALLENGE, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/challenges/{challengeId}", UpstreamId.CHALLENGE, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/challenges", UpstreamId.CHALLENGE, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/challenges/{challengeId}/joins", UpstreamId.CHALLENGE, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/challenge-operations/{operationId}", UpstreamId.CHALLENGE, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/exercise-catalog", EXERCISE_CATALOG, AUTHENTICATED),

            new GatewayRoute(GET, "/api/v1/video-proof/tasks/{taskId}/preparation", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/devices/registration-challenges", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/devices", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/capture-attempts", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/capture-attempts/{attemptId}/start", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/capture-attempts/{attemptId}/prompts/{promptId}/complete", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/capture-attempts/{attemptId}/commitments", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/capture-attempts/{attemptId}/final-prompt", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/capture-attempts/{attemptId}/finish", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/capture-attempts/{attemptId}/abort", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/video-proof/capture-attempts/{attemptId}", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/submissions/{submissionId}/upload-urls", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(POST, "/api/v1/video-proof/submissions/{submissionId}/confirm-parts", VIDEO_PROOF, AUTHENTICATED),
            new GatewayRoute(GET, "/api/v1/video-proof/submissions/{submissionId}", VIDEO_PROOF, AUTHENTICATED));

    private GatewayRouteCatalog() {
    }

    public static List<GatewayRoute> routes() {
        return ROUTES;
    }
}
