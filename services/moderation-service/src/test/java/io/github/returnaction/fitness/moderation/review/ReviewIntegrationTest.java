package io.github.returnaction.fitness.moderation.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessRequest;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessResponse;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.PlaybackDenialCode;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryResult;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ModerationReviewDecided;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.moderation.PostgresIntegrationTest;
import io.github.returnaction.fitness.moderation.review.grpc.PlaybackAccessService;
import io.github.returnaction.fitness.moderation.review.scheduler.ReviewDeliveryJob;
import io.github.returnaction.fitness.moderation.shared.grpc.ReviewClients;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Реальные HTTP, Spring Security, Liquibase и PostgreSQL. Внешние зависимости тестовые. */
class ReviewIntegrationTest extends PostgresIntegrationTest {
    private static final UUID ACTOR = UUID.randomUUID();
    private static final String APPROVE = """
        {"caseVersion":1,"verdict":"APPROVE","reason":null}
        """;
    private static final String OBSERVED = """
        {"exerciseId":2,"variationId":2,"value":30,"unit":"REP","technique":"CORRECT"}
        """;
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static HttpServer catalog;

    @Autowired PlaybackAccessService playbackAccessService;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired ReviewClients reviewClients;
    @Autowired ReviewDeliveryJob reviewDeliveryJob;
    @LocalServerPort int port;

    @DynamicPropertySource
    static void catalog(DynamicPropertyRegistry registry) throws IOException {
        catalog = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        catalog.createContext("/api/v1/exercise-catalog", exchange -> {
            try (exchange) {
                byte[] data = """
                    {"categories":[{"exercises":[{"id":2,"metric":"REPETITIONS","variations":[{"id":2}]},
                        {"id":6,"metric":"DURATION","variations":[{"id":12}]}]}]}
                    """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(exchange.getRequestHeaders().containsKey("Authorization") ? 200 : 401,
                    data.length);
                exchange.getResponseBody().write(data);
            }
        });
        catalog.start();
        registry.add("moderation.catalog.base-url", () -> "http://127.0.0.1:" + catalog.getAddress().getPort());
    }

    @AfterAll
    static void close() {
        catalog.stop(0);
        HTTP.close();
    }

    @BeforeEach
    void reset() {
        jdbc.execute("""
            truncate moderation_review_cases, moderation_review_decisions, moderation_outbox,
                     moderation_idempotency_requests, moderation_audit
            """);
        when(reviewClients.active(any(), anyLong(), any(), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return true;
        });
    }

    @Test
    void deniedBeforeReadingOrSavingEvenWithSpoofedRoleHeader() throws Exception {
        UUID id = open("SUCCESS");
        for (String path : List.of("", "/" + id, "/" + id + "/decisions")) {
            for (String role : List.of("", "USER", "ADMIN")) {
                HttpResponse<String> reply = request(path, role, UUID.randomUUID(),
                    path.endsWith("decisions") ? APPROVE : null);
                assertThat(reply.statusCode()).isEqualTo(role.isEmpty() ? 401 : 403);
                assertThat(reply.body()).contains("requestId").doesNotContain(id.toString());
            }
        }
        verifyNoInteractions(reviewClients);
        assertThat(count("moderation_review_decisions")).isZero();
    }

    @Test
    void pagingAndOpeningLeaveAllFourKindsInQueue() throws Exception {
        for (String status : new String[]{"SUCCESS", "NOT_RECOGNIZED", "DISABLED", null}) {
            UUID id = open(status);
            JsonNode detail = get("/" + id);
            assertThat(detail.get("aiStatus").asString(null)).isEqualTo(status);
            assertThat(detail.get("task").get("target").get("value").isIntegralNumber()).isTrue();
            if ("SUCCESS".equals(status)) {
                assertThat(detail.at("/ai/value").asInt()).isEqualTo(28);
                assertThat(detail.at("/ai/exerciseId").isNull()).isTrue();
            } else {
                assertThat(detail.get("ai").isNull()).isTrue();
            }
        }
        jdbc.update("update moderation_review_cases set created_at=timestamp '2026-12-01 01:01:01.123456'");
        JsonNode all = get("").get("items");
        assertThat(all.size()).isEqualTo(4);
        String query = "?limit=1";
        for (JsonNode item : all) {
            JsonNode page = get(query);
            assertThat(page.get("items").size()).isEqualTo(1);
            assertThat(page.at("/items/0")).isEqualTo(item);
            assertThat(item.get("aiStatus")).isEqualTo(get("/" + item.get("caseId").asString()).get("aiStatus"));
            assertThat(item.get("state").asString()).isEqualTo("OPEN");
            query = "?limit=1&cursor=" + page.get("nextCursor").asString(null);
        }
        assertThat(query).endsWith("=null");
        assertThat(request("?cursor=bad", "MODERATOR", null, null).statusCode()).isEqualTo(400);
        assertThat(request("?limit=101", "MODERATOR", null, null).statusCode()).isEqualTo(400);
        assertThat(count("moderation_review_decisions")).isZero();
    }

    @Test
    void unavailableInactiveAndRevokedFailClosed() throws Exception {
        UUID id = open("DISABLED");
        doReturn(false).when(reviewClients).active(any(), anyLong(), any(), any());
        assertThat(request("/" + id, "MODERATOR", null, null).statusCode()).isEqualTo(404);
        assertThat(post(id, UUID.randomUUID(), APPROVE).statusCode()).isEqualTo(409);
        when(reviewClients.active(any(), anyLong(), any(), any())).thenThrow(Status.UNAVAILABLE.asRuntimeException());
        assertThat(request("/" + id, "MODERATOR", null, null).statusCode()).isEqualTo(503);
        assertThat(post(id, UUID.randomUUID(), APPROVE).statusCode()).isEqualTo(503);
        doReturn(true).when(reviewClients).active(any(), anyLong(), any(), any());
        jdbc.update("update moderation_review_cases set state='CANCELLED',version=2");
        assertThat(post(id, UUID.randomUUID(), APPROVE).statusCode()).isEqualTo(409);
        assertThat(get("").get("items").size()).isZero();
        assertThat(count("moderation_outbox")).isZero();
    }

    @Test
    void revocationCommittedWhileCheckingAccessPreventsReadPlaybackAndDecision() throws Exception {
        when(reviewClients.active(any(), anyLong(), any(), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.update("""
                update moderation_review_cases set state='CANCELLED',version=version+1
                 where state='OPEN' and admission_id=?
                """, call.getArgument(0, UUID.class))).isOne();
            return true;
        });
        UUID first = open("DISABLED");
        assertThat(request("/" + first, "MODERATOR", null, null).statusCode()).isEqualTo(404);
        UUID second = open("DISABLED");
        UUID asset = jdbc.queryForObject("select asset_id from moderation_review_cases where id=?", UUID.class, second);
        CompletableFuture<CheckPlaybackAccessResponse> response = new CompletableFuture<>();
        playbackAccessService.checkPlaybackAccess(CheckPlaybackAccessRequest.newBuilder()
            .setCaseId(second.toString()).setAssetId(asset.toString()).setAssetGeneration(1)
            .setSubjectUserId(ACTOR.toString()).setRequestId(UUID.randomUUID().toString())
            .setSessionId(UUID.randomUUID().toString()).build(), new StreamObserver<>() {
                @Override
                public void onNext(CheckPlaybackAccessResponse grant) {
                    response.complete(grant);
                }

                @Override
                public void onCompleted() {
                }

                @Override
                public void onError(Throwable error) {
                    response.completeExceptionally(error);
                }
            });
        assertThat(response.get(5, TimeUnit.SECONDS).getDeny()).isEqualTo(PlaybackDenialCode.CASE_CLOSED);
        assertThat(post(open("DISABLED"), UUID.randomUUID(), APPROVE).statusCode()).isEqualTo(409);
        assertThat(count("moderation_review_decisions")).isZero();
        assertThat(count("moderation_outbox")).isZero();
    }

    @Test
    void correctionAndReplayAreIndependentOfDependenciesAndProtectTargetAndActor() throws Exception {
        UUID id = open("SUCCESS");
        UUID key = UUID.randomUUID();
        String command = withObservation(OBSERVED);
        HttpResponse<String> first = post(id, key, command);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
        assertThat(first.body()).contains("RECORDED", "DECIDED").doesNotContain("observed");
        assertThat(jdbc.queryForObject("""
            select ai_count || '/' || (observed->>'value') from moderation_review_cases c
            join moderation_review_decisions d on d.case_id=c.id
            """, String.class)).isEqualTo("28/30");
        assertThat(get("").get("items").size()).isZero();
        when(reviewClients.active(any(), anyLong(), any(), any())).thenThrow(Status.UNAVAILABLE.asRuntimeException());
        String reordered = command.replace("\"caseVersion\":1,", "").replace("\"reason\":", "\"caseVersion\":1,\"reason\":");
        assertThat(post(id, key, reordered).body()).isEqualTo(first.body());
        assertThat(post(id, key, APPROVE).statusCode()).isEqualTo(409);
        assertThat(post(UUID.randomUUID(), key, command).statusCode()).isEqualTo(409);
        assertThat(post(id, UUID.randomUUID(), command).statusCode()).isEqualTo(409);
        assertThat(request("/" + id + "/decisions", "USER", key, command).statusCode()).isEqualTo(403);
        assertThat(count("moderation_review_decisions")).isOne();
        assertThat(count("moderation_audit")).isOne();
        assertThat(count("moderation_outbox")).isOne();
    }

    @Test
    void verdictNeverDerivedFromMeasurementAndNonRecognitionHasNoInventedCount() throws Exception {
        Map<String, JsonNode> commands = new HashMap<>();
        for (String choice : List.of("\"APPROVE\",\"reason\":null",
                "\"DISAPPROVE_TECHNIQUE\",\"reason\":\"Нарушена техника\"",
                "\"DISAPPROVE_WRONG_EXERCISE_OR_REPS\",\"reason\":\"Мало повторений\"",
                "\"REJECT_UNSUITABLE_CONTENT\",\"reason\":\"Неподходящее видео\"")) {
            boolean reject = choice.contains("REJECT");
            for (String observed : List.of("null", OBSERVED, OBSERVED.replace("30", "28"),
                    seconds(55), seconds(6000), OBSERVED.replace("30", "0"))) {
                if (reject && !observed.equals("null")) {
                    continue;
                }
                UUID id = open("NOT_RECOGNIZED");
                String command = "{\"caseVersion\":1,\"verdict\":" + choice + ",\"observed\":" + observed + "}";
                HttpResponse<String> reply = post(id, UUID.randomUUID(), command);
                assertThat(reply.statusCode()).as(reply.body()).isEqualTo(201);
                JsonNode receipt = mapper.readTree(reply.body());
                JsonNode expected = mapper.readTree(command);
                String decisionId = receipt.get("decisionId").asString();
                commands.put(decisionId, expected);
                assertThat(receipt.get("verdict")).isEqualTo(expected.get("verdict"));
                JsonNode saved = mapper.readTree(jdbc.queryForObject("""
                    select jsonb_build_object('verdict',d.verdict,'reason',d.reason,'payload',o.payload)::text
                      from moderation_review_decisions d join moderation_outbox o on o.payload->>'decisionId'=d.id::text
                     where d.id=? and d.case_id=?
                    """, String.class, UUID.fromString(decisionId), id));
                assertThat(saved.get("verdict")).isEqualTo(expected.get("verdict"));
                assertThat(saved.get("reason")).isEqualTo(expected.get("reason"));
                assertThat(saved.get("payload").propertyNames()).containsOnlyOnce("verdict", "decisionId")
                    .doesNotContain("observed", "ai", "aiStatus", "moderatorUserId", "durationMs");
            }
        }
        when(reviewClients.deliverBatch(any())).thenAnswer(call -> {
            DeliverBatchRequest request = call.getArgument(0);
            DeliverBatchResponse.Builder results = DeliverBatchResponse.newBuilder();
            for (ReviewEvent event : request.getEventsList()) {
                ModerationReviewDecided delivered = event.getData().getModerationReviewDecided();
                JsonNode expected = commands.remove(delivered.getDecisionId());
                assertThat(delivered.getVerdict().name()).isEqualTo(expected.get("verdict").asString());
                assertThat(delivered.hasReason()).isEqualTo(!expected.get("reason").isNull());
                if (delivered.hasReason()) {
                    assertThat(delivered.getReason()).isEqualTo(expected.get("reason").asString());
                }
                results.addResults(DeliveryResult.newBuilder().setEventId(event.getEventId()).setStatus(DeliveryStatus.ACCEPTED));
            }
            return results.build();
        });
        reviewDeliveryJob.deliver();
        assertThat(commands).isEmpty();
        assertThat(jdbc.queryForObject("""
            select count(*) from moderation_review_cases c join moderation_review_decisions d on d.case_id=c.id
            where c.ai_count is null and c.counter_version='v1' and c.candidate_counts is null
              and d.observed->>'value'='30' and d.observed->>'unit'='REP'
            """, Integer.class)).isEqualTo(3);
    }

    @Test
    void shortUuidDoesNotAliasAnExistingCaseOrIdempotencyKey() throws Exception {
        UUID id = open("SUCCESS");
        assertThat(request("/1-1-1-1-1", "MODERATOR", null, null).statusCode()).isEqualTo(400);
        assertThat(send("/" + id + "/decisions", "MODERATOR", "1-1-1-1-1", APPROVE).statusCode()).isEqualTo(400);
        verifyNoInteractions(reviewClients);
        assertThat(count("moderation_idempotency_requests")).isZero();
        assertThat(count("moderation_review_decisions")).isZero();
        assertThat(count("moderation_outbox")).isZero();
    }

    @Test
    void invalidMeasurementReasonAndClientSuppliedAiCannotWrite() throws Exception {
        UUID id = open("SUCCESS");
        for (String invalid : List.of(OBSERVED.replace("REP", "SECOND"), OBSERVED.replace("30", "-1"),
                OBSERVED.replace("30", "1.5"), OBSERVED.replace("30", "\"5\""), OBSERVED.replace("30", "null"),
                OBSERVED.replace("CORRECT", "UNKNOWN"), OBSERVED.replace("variationId\":2", "variationId\":12"),
                OBSERVED.replace("exerciseId\":2", "exerciseId\":null"))) {
            assertThat(post(id, UUID.randomUUID(), withObservation(invalid)).statusCode()).as(invalid).isEqualTo(422);
        }
        assertThat(post(id, UUID.randomUUID(), APPROVE.replace("APPROVE","DISAPPROVE_TECHNIQUE")).statusCode())
            .isEqualTo(422);
        assertThat(post(id, UUID.randomUUID(), APPROVE.replace("\"reason\"", "\"ai\":null,\"reason\"")).statusCode())
            .isEqualTo(400);
        assertThat(post(id, UUID.randomUUID(), APPROVE.replace("1", "2")).statusCode()).isEqualTo(409);
        assertThat(count("moderation_review_decisions")).isZero();
    }

    @Test
    void concurrentRequestsUseOneReceiptAndOutboxFailureRollsBackEverything() throws Exception {
        UUID id = open("DISABLED");
        UUID key = UUID.randomUUID();
        jdbc.execute("alter table moderation_outbox add constraint simulated_failure check (false)");
        try {
            assertThat(post(id, key, APPROVE).statusCode()).isEqualTo(500);
            assertThat(count("moderation_review_decisions")).isZero();
            assertThat(count("moderation_idempotency_requests")).isZero();
            assertThat(count("moderation_audit")).isZero();
            assertThat(get("/" + id).get("state").asString()).isEqualTo("OPEN");
        } finally {
            jdbc.execute("alter table moderation_outbox drop constraint simulated_failure");
        }
        CyclicBarrier barrier = new CyclicBarrier(2);
        when(reviewClients.active(any(), anyLong(), any(), any())).thenAnswer(call -> {
            barrier.await(10, TimeUnit.SECONDS);
            return true;
        });
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<HttpResponse<String>> first = executor.submit(() -> post(id, key, APPROVE));
            HttpResponse<String> second = post(id, key, APPROVE);
            assertThat(second.statusCode()).isEqualTo(201);
            assertThat(first.get().body()).isEqualTo(second.body());
        }
        assertThat(count("moderation_outbox")).isOne();
    }

    @Test
    void acknowledgesOnlyExplicitUniqueSuccessAndRetriesSameIds() throws Exception {
        for (int i = 0; i < 4; i++) {
            assertThat(post(open("SUCCESS"), UUID.randomUUID(), APPROVE).statusCode()).isEqualTo(201);
        }
        List<List<ReviewEvent>> sent = new ArrayList<>();
        when(reviewClients.deliverBatch(any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            DeliverBatchRequest request = call.getArgument(0);
            sent.add(request.getEventsList());
            DeliverBatchResponse.Builder reply = DeliverBatchResponse.newBuilder();
            for (int i = 0; i < request.getEventsCount(); i++) {
                ReviewEvent event = request.getEvents(i);
                assertThat(event.getProducer()).isEqualTo("moderation");
                assertThat(event.getData().getModerationReviewDecided().hasReason()).isFalse();
                if (sent.size() == 1 && i == 3) {
                    continue;
                }
                DeliveryResult result = DeliveryResult.newBuilder().setEventId(event.getEventId())
                    .setStatus(sent.size() == 1 && i == 1 ? DeliveryStatus.RETRY : DeliveryStatus.ACCEPTED).build();
                reply.addResults(result);
                if (sent.size() == 1 && i == 2) {
                    reply.addResults(result);
                }
            }
            return reply.build();
        });
        reviewDeliveryJob.deliver();
        reviewDeliveryJob.deliver();
        reviewDeliveryJob.deliver();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1)).isEqualTo(sent.getFirst().subList(1, 4));
        assertThat(jdbc.queryForObject("select count(*) from moderation_outbox where published_at is null", Integer.class))
            .isZero();
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private String seconds(int seconds) {
        return """
            {"exerciseId":6,"variationId":12,"value":%d,"unit":"SECOND","technique":null}
            """.formatted(seconds);
    }

    private String withObservation(String observed) {
        return APPROVE.trim().replace("}", ",\"observed\":" + observed + "}");
    }

    private UUID open(String status) {
        boolean supported = status != null;
        return jdbc.queryForObject("""
            insert into moderation_review_cases
              (id,submission_id,task_id,admission_id,admission_version,asset_id,asset_generation,
               task_snapshot,state,version,created_at,updated_at,ai_status,ai_count,counter_version)
            values (gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),1,gen_random_uuid(),1,
                jsonb_build_object('schemaVersion',1,'exerciseId',?,'variationId',?,'exerciseName','Push-ups',
                  'variationName','Standard','description','Exercise','instructions','Go',
                  'target',jsonb_build_object('metric','REPETITIONS','value',30,'unit','REP')),
                'OPEN',1,now(),now(),?,?,?) returning id
            """, UUID.class, supported ? 2 : 1, supported ? 2 : 1, status,
            "SUCCESS".equals(status) ? 28 : null, "DISABLED".equals(status) || !supported ? null : "v1");
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> reply = request(path, "MODERATOR", null, null);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(200);
        return mapper.readTree(reply.body());
    }

    private HttpResponse<String> post(UUID id, UUID key, String body) throws Exception {
        return request("/" + id + "/decisions", "MODERATOR", key, body);
    }

    private HttpResponse<String> request(String path, String role, UUID key, String body) throws Exception {
        return send(path, role, key == null ? null : key.toString(), body);
    }

    private HttpResponse<String> send(String path, String role, String key, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/api/v1/moderation/review-cases" + path))
            .header("X-Role", "MODERATOR");
        if (!role.isEmpty()) {
            SignedJWT token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder().subject(ACTOR.toString()).claim("roles", List.of(role)).build());
            token.sign(new MACSigner(new byte[32]));
            builder.header("Authorization", "Bearer " + token.serialize());
        }
        if (body != null) {
            builder.header("Idempotency-Key", key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
