package io.github.returnaction.fitness.challenge.shared.grpc;

import io.grpc.Context;
import io.grpc.Contexts;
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
import java.util.Set;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

/** Проверяет право сервиса из клиентского сертификата на конкретный RPC. */
public final class ServiceAuthorizationInterceptor implements ServerInterceptor {

    public static final String VIDEO_PROOF = "spiffe://fitness.local/video-proof-service";
    public static final String MODERATION = "spiffe://fitness.local/moderation-service";
    private static final Context.Key<String> CALLER = Context.key("challenge.grpc.caller");

    /** Возвращает URI вызывающего сервиса из проверенного mTLS-сертификата. */
    public static String caller() {
        return CALLER.get();
    }

    private final Set<String> allowedIdentities;
    private final Set<String> allowedMethods;

    /** Фиксирует список разрешённых методов при запуске сервера. */
    ServiceAuthorizationInterceptor(Set<String> allowedIdentities, Set<String> allowedMethods) {
        this.allowedIdentities = Set.copyOf(allowedIdentities);
        this.allowedMethods = Set.copyOf(allowedMethods);
    }

    /** Отклоняет остальные методы того же proto-сервиса до вызова обработчика. */
    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                                                               Metadata headers,
                                                               ServerCallHandler<ReqT, RespT> next) {
        SSLSession session = call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
        String identity = identity(session);
        if (identity == null || !allowedIdentities.contains(identity)
            || !allowedMethods.contains(call.getMethodDescriptor().getFullMethodName())) {
            call.close(Status.PERMISSION_DENIED.withDescription("Service is not authorized for this RPC"), new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        return Contexts.interceptCall(Context.current().withValue(CALLER, identity), call, headers, next);
    }

    /** Сопоставляет URI SAN только конечного сертификата из проверенной цепочки mTLS. */
    private static String identity(SSLSession session) {
        if (session == null) {
            return null;
        }
        try {
            Certificate[] chain = session.getPeerCertificates();
            if (chain.length == 0 || !(chain[0] instanceof X509Certificate certificate)) {
                return null;
            }
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            String identity = null;
            if (names != null) {
                for (List<?> name : names) {
                    if (name.size() >= 2 && Integer.valueOf(6).equals(name.get(0))
                        && name.get(1) instanceof String uri) {
                        if (identity != null) {
                            return null;
                        }
                        identity = uri;
                    }
                }
            }
            return identity;
        } catch (SSLPeerUnverifiedException | CertificateParsingException exception) {
            return null;
        }
    }
}
