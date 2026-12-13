package io.github.returnaction.fitness.videoproof.shared.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Сохраняет для MVC исходные байты, прочитанные при проверке запроса без Content-Length. */
final class ControlRequest extends HttpServletRequestWrapper {

    private static final int REGISTRATION_LIMIT = 65_536;
    private static final int CONTROL_LIMIT = 16_384;
    private final ByteArrayInputStream body;

    private ControlRequest(HttpServletRequest request, byte[] bytes) {
        super(request);
        body = new ByteArrayInputStream(bytes);
    }

    /**
     * Возвращает null при превышении лимита. Если контейнер уже знает длину,
     * оставляет поток нетронутым. Для chunked достаточно прочитать один лишний байт.
     */
    static HttpServletRequest withinLimit(HttpServletRequest request) throws IOException {
        int limit = "/api/v1/video-proof/devices".equals(request.getServletPath())
                ? REGISTRATION_LIMIT : CONTROL_LIMIT;
        long length = request.getContentLengthLong();
        if (length >= 0) {
            return length <= limit ? request : null;
        }
        byte[] bytes = request.getInputStream().readNBytes(limit + 1);
        return bytes.length <= limit ? new ControlRequest(request, bytes) : null;
    }

    /** Возвращает поток тех же байтов для синхронного Spring MVC. */
    @Override
    public ServletInputStream getInputStream() {
        return new ServletInputStream() {
            @Override
            public int read() {
                return body.read();
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                return body.read(buffer, offset, length);
            }

            @Override
            public boolean isFinished() {
                return body.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("Only blocking reads are supported.");
            }
        };
    }

    /** Чтение JSON как текста использует тот же поток. */
    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
    }
}
