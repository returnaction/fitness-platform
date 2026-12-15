package io.github.returnaction.fitness.videoproof.upload.storage;

import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.Map;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;

/** Подписывает чтение истории и конкретной версии для внутреннего адреса S3. */
@Component
final class S3ReadClient {
    private final AwsV4HttpSigner signer = AwsV4HttpSigner.create();
    private final AwsCredentialsIdentity credentials;
    private final S3Properties properties;
    private final String baseUrl;

    S3ReadClient(S3Properties properties) throws IOException {
        this.properties = properties;
        this.baseUrl = properties.bucketUrl(properties.endpoint());
        this.credentials = S3UploadSigner.loadCredentials(properties);
    }

    HttpURLConnection history(Map<String, String> query) throws IOException {
        SdkHttpRequest.Builder request = SdkHttpRequest.builder().method(SdkHttpMethod.GET).uri(baseUrl + "/");
        query.forEach(request::putRawQueryParameter);
        return execute(request.build());
    }

    HttpURLConnection version(String key, String version, SdkHttpMethod method) throws IOException {
        SdkHttpRequest.Builder request = SdkHttpRequest.builder().method(method).uri(baseUrl + "/" + key)
            .putRawQueryParameter("versionId", version);
        if (method == SdkHttpMethod.HEAD) {
            request.putHeader("x-amz-checksum-mode", "ENABLED");
        }
        return execute(request.build());
    }

    private HttpURLConnection execute(SdkHttpRequest request) throws IOException {
        if (credentials == null) {
            throw new IOException("S3 credentials unavailable");
        }
        SdkHttpRequest signed = signer.sign(builder -> builder.request(request).identity(credentials)
            .putProperty(AwsV4HttpSigner.SERVICE_SIGNING_NAME, "s3")
            .putProperty(AwsV4HttpSigner.REGION_NAME, properties.region())
            .putProperty(AwsV4HttpSigner.DOUBLE_URL_ENCODE, false)
            .putProperty(AwsV4HttpSigner.NORMALIZE_PATH, false)
        ).request();
        HttpURLConnection connection = (HttpURLConnection) signed.getUri().toURL().openConnection();
        connection.setRequestMethod(request.method().name());
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(properties.timeoutMillis());
        connection.setReadTimeout(properties.timeoutMillis());
        signed.headers().forEach((name, values) -> {
            if (!name.equalsIgnoreCase("host")) {
                connection.setRequestProperty(name, String.join(",", values));
            }
        });
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("S3 read failed");
            }
            return connection;
        } catch (IOException error) {
            connection.disconnect();
            throw error;
        }
    }
}
