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
import java.util.function.UnaryOperator;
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
    private final InfluxNodes nodes;
    private final InfluxNodes queryNodes;
    private final String token;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    /** JDK 客户端不限制连接数；HTTP/1.1 下限制并发请求数即限制连接数。 */
    private final Semaphore permits;

    InfluxHttp(TsdbConfig config) {
        this.nodes = InfluxNodes.parse(config.getUrl(), "http");
        String queryUrls = config.getProperties().get(DriverProvider.QUERY_NODES);
        this.queryNodes = queryUrls == null ? nodes : InfluxNodes.parse(queryUrls, nodes.scheme());
        this.token = config.getToken();
        this.connectTimeout = config.getConnectTimeout();
        this.requestTimeout = config.getRequestTimeout();
        this.permits = new Semaphore(config.getMaxPoolSize(), true);
        this.client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout).build();
    }

    HttpClient client() {
        return client;
    }

    Response post(String path, Map<String, String> query, String contentType, byte[] body) {
        return send(nodes, path, query, request -> request.header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)));
    }

    Response postJson(String path, Object body) {
        return post(path, Map.of(), "application/json", toJson(body));
    }

    /** 发往负责查询的节点。 */
    Response query(String path, Object body) {
        byte[] json = toJson(body);
        return send(queryNodes, path, Map.of(), request -> request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json)));
    }

    Response delete(String path, Map<String, String> query) {
        return send(nodes, path, query, HttpRequest.Builder::DELETE);
    }

    private static byte[] toJson(Object body) {
        try {
            return JSON.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    /** 连接失败时立即换下一个节点。所有请求重复执行的结果都相同，因此断线时即使服务端可能已执行，也可以重发。 */
    private Response send(InfluxNodes targets, String path, Map<String, String> query,
                          UnaryOperator<HttpRequest.Builder> content) {
        String parameters = query.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).collect(Collectors.joining("&"));
        String target = path + (parameters.isEmpty() ? "" : "?" + parameters);
        try {
            if (!permits.tryAcquire(connectTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new TsdbException("InfluxDB: no connection available within " + connectTimeout, null, true);
            }
        } catch (InterruptedException e) {
            throw interrupted(e);
        }
        try {
            IOException failure = null;
            for (InfluxNodes.Node node : targets.candidates()) {
                HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(node.baseUrl + target));
                if (token != null) {
                    request.header("Authorization", "Bearer " + token);
                }
                try {
                    Response response = exchange(content.apply(request).build());
                    node.succeeded();
                    return response;
                } catch (SSLException e) {
                    // 证书等 TLS 问题是配置错误，重试无益，也不应被其他节点掩盖
                    throw new TsdbException("InfluxDB: " + e, e, false);
                } catch (IOException e) {
                    node.failed();
                    failure = e;
                } catch (TimeoutException e) {
                    // 已等待较长时间，不在这里换节点，由 core 重试时再换
                    node.failed();
                    throw new TsdbException("InfluxDB: no response within " + requestTimeout, e, true);
                }
            }
            throw new TsdbException("InfluxDB: " + failure, failure, true);
        } finally {
            permits.release();
        }
    }

    private Response exchange(HttpRequest request) throws IOException, TimeoutException {
        // HttpRequest.timeout 只计到收到响应头为止，因此在这里限制包括响应体在内的总时间
        CompletableFuture<HttpResponse<byte[]>> future =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            HttpResponse<byte[]> response = future.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return new Response(response.statusCode(), response.body());
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new TsdbException("InfluxDB: " + e.getCause(), e.getCause());
        } catch (InterruptedException e) {
            throw interrupted(e);
        } finally {
            // 已完成时不起作用；超时或中断时中止请求
            future.cancel(true);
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
            case 405 -> " (this node may not accept queries, see property '" + DriverProvider.QUERY_NODES + "')";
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
