package io.github.returnaction.fitness.videoproof.shared.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Даёт MVC прочитать исходное тело запроса, если фильтр уже прочитал его для проверки размера.
 * Байты передаются без преобразования JSON, чтобы сохранить подпись устройства.
 */
final class BufferedBodyRequest extends HttpServletRequestWrapper {

    private final ByteArrayInputStream body;

    BufferedBodyRequest(HttpServletRequest request, byte[] bytes) {
        super(request);
        body = new ByteArrayInputStream(bytes);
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
