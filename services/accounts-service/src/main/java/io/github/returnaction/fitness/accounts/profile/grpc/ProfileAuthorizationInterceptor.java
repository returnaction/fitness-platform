package io.github.returnaction.fitness.accounts.profile.grpc;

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

/** Назначает право на конкретный RPC по URI SAN удостоверения, проверенного mTLS. */
final class ProfileAuthorizationInterceptor implements ServerInterceptor {
    private final String permittedUri;
    private final Status unauthenticated;

    ProfileAuthorizationInterceptor(String permittedUri, Status unauthenticated) {
        this.permittedUri = permittedUri;
        this.unauthenticated = unauthenticated;
    }

    /** Открывает вызов после проверки удостоверения и права на метод. */
    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                                                      ServerCallHandler<Q, R> next) {
        Status status = authorize(call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION));
        if (status.isOk()) {
            return next.startCall(call, headers);
        }
        call.close(status, new Metadata());
        return new ServerCall.Listener<>() {};
    }

    /** Сверяет URI вызывающего сервиса с правом зарегистрированного обработчика. */
    private Status authorize(SSLSession session) {
        if (session == null) {
            return unauthenticated;
        }
        try {
            Certificate[] chain = session.getPeerCertificates();
            if (chain.length == 0 || !(chain[0] instanceof X509Certificate certificate)) {
                return unauthenticated;
            }
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            if (names == null || names.stream().noneMatch(ProfileAuthorizationInterceptor::isUri)) {
                return unauthenticated;
            }
            return names.stream().filter(ProfileAuthorizationInterceptor::isUri)
                .anyMatch(name -> permittedUri.equals(name.get(1))) ? Status.OK : Status.PERMISSION_DENIED;
        } catch (SSLPeerUnverifiedException | CertificateParsingException invalid) {
            return unauthenticated;
        }
    }

    /** Определяет запись URI SAN в сертификате. */
    private static boolean isUri(List<?> name) {
        return name.size() >= 2 && Integer.valueOf(6).equals(name.getFirst());
    }
}
