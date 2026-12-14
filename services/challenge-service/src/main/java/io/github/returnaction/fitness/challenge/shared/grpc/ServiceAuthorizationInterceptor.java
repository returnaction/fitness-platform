package io.github.returnaction.fitness.challenge.shared.grpc;

import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import java.security.cert.Certificate;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import lombok.RequiredArgsConstructor;

/** Проверяет право сервиса из клиентского сертификата на конкретный RPC. */
@RequiredArgsConstructor
final class ServiceAuthorizationInterceptor implements ServerInterceptor {

    private final String allowedIdentity;
    private final String allowedMethod;

    /** Отклоняет остальные методы того же proto-сервиса до вызова обработчика. */
    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                                                               Metadata headers,
                                                               ServerCallHandler<ReqT, RespT> next) {
        SSLSession session = call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
        if (!allowedMethod.equals(call.getMethodDescriptor().getFullMethodName()) || !authorized(session)) {
            call.close(Status.PERMISSION_DENIED.withDescription("Service is not authorized for this RPC"), new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        return next.startCall(call, headers);
    }

    /** Сопоставляет URI SAN только конечного сертификата из проверенной цепочки mTLS. */
    private boolean authorized(SSLSession session) {
        if (session == null) {
            return false;
        }
        try {
            Certificate[] chain = session.getPeerCertificates();
            if (chain.length == 0 || !(chain[0] instanceof X509Certificate certificate)) {
                return false;
            }
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            return names != null && names.stream()
                .anyMatch(name -> name.size() >= 2 && Integer.valueOf(6).equals(name.get(0))
                    && allowedIdentity.equals(name.get(1)));
        } catch (SSLPeerUnverifiedException | CertificateParsingException exception) {
            return false;
        }
    }
}
