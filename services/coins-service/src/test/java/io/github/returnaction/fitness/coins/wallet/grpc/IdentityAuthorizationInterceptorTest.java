package io.github.returnaction.fitness.coins.wallet.grpc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.coins.shared.grpc.ServiceAuthorizationInterceptor;
import io.grpc.Attributes;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.Status;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class IdentityAuthorizationInterceptorTest {

    private final ServiceAuthorizationInterceptor interceptor = new ServiceAuthorizationInterceptor("spiffe://fitness.local/identity-service");

    @Test
    void rejectsMissingTls() {
        ServerCall<String, String> call = call();
        ServerCallHandler<String, String> handler = handler();
        when(call.getAttributes()).thenReturn(Attributes.EMPTY);
        interceptor.interceptCall(call, new Metadata(), handler);
        ArgumentCaptor<Status> status = ArgumentCaptor.forClass(Status.class);
        verify(call).close(status.capture(), any());
        org.assertj.core.api.Assertions.assertThat(status.getValue().getCode())
                .isEqualTo(Status.Code.PERMISSION_DENIED);
        verify(handler, never()).startCall(any(), any());
    }

    @Test
    void acceptsOnlyIdentityUriSan() throws Exception {
        ServerCall<String, String> call = call();
        ServerCallHandler<String, String> handler = handler();
        SSLSession session = mock(SSLSession.class);
        X509Certificate certificate = mock(X509Certificate.class);
        when(session.getPeerCertificates()).thenReturn(new java.security.cert.Certificate[]{certificate});
        when(certificate.getSubjectAlternativeNames())
                .thenReturn(List.of(List.of(6, "spiffe://fitness.local/identity-service")));
        when(call.getAttributes())
                .thenReturn(Attributes.newBuilder().set(Grpc.TRANSPORT_ATTR_SSL_SESSION, session).build());
        interceptor.interceptCall(call, new Metadata(), handler);
        verify(handler).startCall(any(), any());
    }

    @Test
    void rejectsDifferentServiceIdentity() throws Exception {
        ServerCall<String, String> call = call();
        ServerCallHandler<String, String> handler = handler();
        SSLSession session = mock(SSLSession.class);
        X509Certificate certificate = mock(X509Certificate.class);
        when(session.getPeerCertificates()).thenReturn(new java.security.cert.Certificate[]{certificate});
        when(certificate.getSubjectAlternativeNames())
                .thenReturn(List.of(List.of(6, "spiffe://fitness.local/coins-service")));
        when(call.getAttributes())
                .thenReturn(Attributes.newBuilder().set(Grpc.TRANSPORT_ATTR_SSL_SESSION, session).build());
        interceptor.interceptCall(call, new Metadata(), handler);
        verify(call).close(any(), any());
        verify(handler, never()).startCall(any(), any());
    }

    @Test
    void challengeInterceptorAcceptsChallengeAndRejectsIdentity() throws Exception {
        var challengeInterceptor = new ServiceAuthorizationInterceptor("spiffe://fitness.local/challenge-service");
        SSLSession session = mock(SSLSession.class);
        X509Certificate certificate = mock(X509Certificate.class);
        when(session.getPeerCertificates()).thenReturn(new java.security.cert.Certificate[]{certificate});
        ServerCall<String, String> call = call();
        ServerCallHandler<String, String> handler = handler();
        when(call.getAttributes()).thenReturn(
            Attributes.newBuilder().set(Grpc.TRANSPORT_ATTR_SSL_SESSION, session).build());
        when(certificate.getSubjectAlternativeNames())
            .thenReturn(List.of(List.of(6, "spiffe://fitness.local/challenge-service")));
        challengeInterceptor.interceptCall(call, new Metadata(), handler);
        verify(handler).startCall(any(), any());

        ServerCall<String, String> identityCall = call();
        ServerCallHandler<String, String> identityHandler = handler();
        when(identityCall.getAttributes()).thenReturn(
            Attributes.newBuilder().set(Grpc.TRANSPORT_ATTR_SSL_SESSION, session).build());
        when(certificate.getSubjectAlternativeNames())
            .thenReturn(List.of(List.of(6, "spiffe://fitness.local/identity-service")));
        challengeInterceptor.interceptCall(identityCall, new Metadata(), identityHandler);
        verify(identityCall).close(any(), any());
        verify(identityHandler, never()).startCall(any(), any());
    }

    @SuppressWarnings("unchecked")
    private ServerCall<String, String> call() {
        return mock(ServerCall.class);
    }

    @SuppressWarnings("unchecked")
    private ServerCallHandler<String, String> handler() {
        return mock(ServerCallHandler.class);
    }
}
