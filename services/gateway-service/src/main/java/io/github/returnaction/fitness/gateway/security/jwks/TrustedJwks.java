package io.github.returnaction.fitness.gateway.security.jwks;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyOperation;
import com.nimbusds.jose.jwk.KeyUse;
import java.security.interfaces.ECPublicKey;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Проверяет набор ключей целиком до его публикации в Gateway.
 */
public final class TrustedJwks {

    private TrustedJwks() {
    }

    /** Подготавливает публичные ключи для проверки подписей и индексирует их по kid. */
    public static Map<String, ECPublicKey> parse(String json) throws Exception {
        var parsed = JWKSet.parse(json);
        var ids = new HashSet<String>();
        var usable = new HashMap<String, ECPublicKey>();
        for (var key : parsed.getKeys()) {
            String id = key.getKeyID();
            if (id == null || id.isBlank() || !ids.add(id) || key.isPrivate()) {
                throw new IllegalArgumentException("Invalid JWKS key identifiers or private material");
            }
            if (key instanceof ECKey ec && Curve.P_256.equals(ec.getCurve())
                    && (ec.getAlgorithm() == null || JWSAlgorithm.ES256.equals(ec.getAlgorithm()))
                    && (ec.getKeyUse() == null || KeyUse.SIGNATURE.equals(ec.getKeyUse()))
                    && (ec.getKeyOperations() == null || ec.getKeyOperations().equals(Set.of(KeyOperation.VERIFY)))) {
                usable.put(id, ec.toECPublicKey());
            }
        }
        if (usable.isEmpty()) {
            throw new IllegalArgumentException("No usable ES256 public keys");
        }
        return Map.copyOf(usable);
    }
}
