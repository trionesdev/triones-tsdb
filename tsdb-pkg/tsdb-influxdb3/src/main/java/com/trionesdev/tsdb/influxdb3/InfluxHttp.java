package com.trionesdev.tsdb.influxdb3;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.trionesdev.tsdb.api.TsdbConfig;
import com.trionesdev.tsdb.api.exception.TsdbException;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/** 收发 HTTP 请求，并把网络错误和状态码转换为统一异常。 */
final class InfluxHttp {
    static final ObjectMapper JSON = new ObjectMapper();

    record Response(int status, byte[] body) {
        boolean isSuccess() {
            return status / 100 == 2;
        }

        /** 不是 JSON 时返回 null。 */
        JsonNode json() {
            try {
                return JSON.readTree(body);
            } catch (IOException e) {
                return null;
            }
        }
    }

    private final HttpClient client;
    private final String baseUrl;
    private final String token;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    /** JDK 客户端不限制连接数；HTTP/1.1 下限制并发请求数即限制连接数。 */
    private final Semaphore permits;

    InfluxHttp(TsdbConfig config) {
        this.baseUrl = baseUrl(config.getUrl());
        this.token = config.getToken();
        this.connectTimeout = config.getConnectTimeout();
        this.requestTimeout = config.getRequestTimeout();
        this.permits = new Semaphore(config.getMaxPoolSize(), true);
        this.client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout).build();
    }

    private static String baseUrl(String url) {
        String address = url.strip().replaceAll("/+$", "");
        if (!address.contains("://")) {
            address = "http://" + address;
        }
        try {
            URI uri = URI.create(address);
            if (uri.getHost() != null && uri.getUserInfo() == null
                    && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                return address;
            }
        } catch (IllegalArgumentException e) {
            // 与其他不合法的地址一样，在下面报告；不输出地址，其中可能含有敏感信息
        }
        throw new IllegalArgumentException("Expected an InfluxDB URL such as host:8181 or https://host:8181");
    }

    HttpClient client() {
        return client;
    }

    Response post(String path, Map<String, String> query, String contentType, byte[] body) {
        return send(request(path, query).header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build());
    }

    Response postJson(String path, Object body) {
        try {
            return post(path, Map.of(), "application/json", JSON.writeValueAsBytes(body));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    Response delete(String path, Map<String, String> query) {
        return send(request(path, query).DELETE().build());
    }

    private HttpRequest.Builder request(String path, Map<String, String> query) {
        String parameters = query.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).collect(Collectors.joining("&"));
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create(baseUrl + path + (parameters.isEmpty() ? "" : "?" + parameters)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request;
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    private Response send(HttpRequest request) {
        try {
            if (!permits.tryAcquire(connectTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new TsdbException("InfluxDB: no connection available within " + connectTimeout, null, true);
            }
        } catch (InterruptedException e) {
            throw interrupted(e);
        }
        // HttpRequest.timeout 只计到收到响应头为止，因此在这里限制包括响应体在内的总时间
        CompletableFuture<HttpResponse<byte[]>> future =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            HttpResponse<byte[]> response = future.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return new Response(response.statusCode(), response.body());
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            // 证书等 TLS 问题重试无益
            boolean retryable = cause instanceof IOException && !(cause instanceof SSLException);
            throw new TsdbException("InfluxDB: " + cause, cause, retryable);
        } catch (TimeoutException e) {
            throw new TsdbException("InfluxDB: no response within " + requestTimeout, e, true);
        } catch (InterruptedException e) {
            throw interrupted(e);
        } finally {
            // 已完成时不起作用；超时或中断时中止请求
            future.cancel(true);
            permits.release();
        }
    }

    private static TsdbException interrupted(InterruptedException e) {
        Thread.currentThread().interrupt();
        return new TsdbException("InfluxDB: interrupted", e, false);
    }

    /** 错误正文可能是纯文本，也可能是 {@code {"error": "..."}}；认证失败时为空。 */
    static TsdbException error(Response response) {
        JsonNode json = response.json();
        String message = json != null && json.path("error").isTextual()
                ? json.path("error").asText() + detail(json.path("data"))
                : new String(response.body(), StandardCharsets.UTF_8).strip();
        boolean retryable = switch (response.status()) {
            case 429, 502, 503, 504 -> true;
            default -> false;
        };
        String reason = switch (response.status()) {
            case 401 -> " (missing or invalid token)";
            case 403 -> " (token lacks permission)";
            default -> "";
        };
        return new TsdbException("InfluxDB: HTTP " + response.status() + reason
                + (message.isEmpty() ? "" : ": " + message), null, retryable);
    }

    private static String detail(JsonNode data) {
        String message = data.path("error_message").asText("");
        return message.isEmpty() ? "" : ": " + message;
    }
}
