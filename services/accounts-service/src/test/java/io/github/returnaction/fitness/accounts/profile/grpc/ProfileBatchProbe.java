package io.github.returnaction.fitness.accounts.profile.grpc;

import io.github.returnaction.fitness.accounts.AccountsServiceApplication;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.PublicProfileServiceGrpc;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.PublicProfileResult;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.ResolvePublicProfileIdsRequest;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.ResolvePublicProfileIdsResponse;
import io.grpc.ForwardingServerCall;
import io.grpc.ForwardingServerCallListener;
import io.grpc.InternalConfigurator;
import io.grpc.InternalConfiguratorRegistry;
import io.grpc.Metadata;
import io.grpc.ServerBuilder;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/** Test-only Accounts launcher for gateway_challenge_detail.py. */
public final class ProfileBatchProbe implements InternalConfigurator, ServerInterceptor {
    private final Path directory;

    private ProfileBatchProbe(Path directory) {
        this.directory = directory;
    }

    public static void main(String[] args) {
        var probe = new ProfileBatchProbe(Path.of(System.getenv("PROFILE_PROBE_DIR")));
        InternalConfiguratorRegistry.setConfigurators(List.of(probe));
        AccountsServiceApplication.main(args);
    }

    @Override
    public void configureServerBuilder(ServerBuilder<?> builder) {
        builder.intercept(this);
    }

    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                                                      ServerCallHandler<Q, R> next) {
        if (!call.getMethodDescriptor().getFullMethodName().equals(
                PublicProfileServiceGrpc.getResolvePublicProfileIdsMethod().getFullMethodName())) {
            return next.startCall(call, headers);
        }
        String fault;
        try {
            fault = Files.readString(directory.resolve("fault")).trim();
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        var replies = new ForwardingServerCall.SimpleForwardingServerCall<Q, R>(call) {
            @Override
            @SuppressWarnings("unchecked")
            public void sendMessage(R message) {
                var response = (ResolvePublicProfileIdsResponse) message;
                switch (fault) {
                    case "missing-row" -> super.sendMessage((R) response.toBuilder().removeItems(0).build());
                    case "extra-row" -> super.sendMessage((R) response.toBuilder().addItems(response.getItems(0)).build());
                    case "wrong-id", "unknown-status", "contradictory-fields", "own-internal-id", "other-internal-id" -> {
                        var changed = response.toBuilder();
                        var first = changed.getItemsBuilder(0);
                        switch (fault) {
                            case "wrong-id" -> first.setUserId(response.getItems(1).getUserId());
                            case "own-internal-id" -> first.setPublicProfileId(response.getItems(0).getUserId());
                            case "other-internal-id" -> first.setPublicProfileId(response.getItems(1).getUserId());
                            case "unknown-status" -> first.setStatusValue(99);
                            default -> first.setStatus(PublicProfileResult.Status.NOT_FOUND);
                        }
                        super.sendMessage((R) changed.build());
                    }
                    default -> super.sendMessage(message);
                }
            }
        };
        var listener = next.startCall(replies, headers);
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<Q>(listener) {
            @Override
            public void onMessage(Q message) {
                var request = (ResolvePublicProfileIdsRequest) message;
                try {
                    var expected = Files.readAllLines(directory.resolve("expected"));
                    String result = request.getUserIdsCount() + " " + expected.equals(request.getUserIdsList());
                    Files.writeString(directory.resolve("observations"), result + "\n",
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
                super.onMessage(message);
            }

            @Override
            public void onHalfClose() {
                if (fault.equals("unavailable")) {
                    call.close(Status.UNAVAILABLE, new Metadata());
                } else if (!fault.equals("deadline")) {
                    super.onHalfClose();
                }
                // In the deadline scenario leave the RPC pending until Challenge cancels it.
            }
        };
    }
}
