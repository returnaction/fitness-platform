package io.github.returnaction.fitness.videoproof.shared.grpc;

import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.VideoProofAnalysisGrpc;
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

/** Разрешает только сервису Moderation вызвать CountPushUps. */
final class ServiceAuthorizationInterceptor implements ServerInterceptor {

    private static final String MODERATION = "spiffe://fitness.local/moderation-service";
    private static final String COUNT_PUSH_UPS = VideoProofAnalysisGrpc.getCountPushUpsMethod().getFullMethodName();

    /** Отказывает до передачи запроса в обработчик анализа. */
    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                                                               Metadata headers,
                                                               ServerCallHandler<ReqT, RespT> next) {
        SSLSession session = call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
        if (!COUNT_PUSH_UPS.equals(call.getMethodDescriptor().getFullMethodName()) || !isModeration(session)) {
            call.close(Status.PERMISSION_DENIED, new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        return next.startCall(call, headers);
    }

    /** Проверяет URI SAN конечного сертификата клиента из проверенной цепочки mTLS. */
    private static boolean isModeration(SSLSession session) {
        if (session == null) {
            return false;
        }
        try {
            Certificate[] chain = session.getPeerCertificates();
            if (chain.length == 0 || !(chain[0] instanceof X509Certificate certificate)) {
                return false;
            }
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            return names != null && names.stream().anyMatch(name -> name.size() >= 2
                && Integer.valueOf(6).equals(name.get(0)) && MODERATION.equals(name.get(1)));
        } catch (SSLPeerUnverifiedException | CertificateParsingException exception) {
            return false;
        }
    }
}
