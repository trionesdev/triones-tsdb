package com.trionesdev.tsdb.influxdb3;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** 一组可互相替代的节点。请求在各节点间轮询，连不上的节点暂时排到最后。 */
final class InfluxNodes {
    /** 节点连不上之后，这段时间内优先使用其他节点。 */
    private static final long AVOID_NANOS = Duration.ofSeconds(30).toNanos();

    static final class Node {
        final String baseUrl;
        /** 最近一次连接失败的时间，正常时为 null。 */
        private volatile Long failedAt;

        private Node(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        void succeeded() {
            failedAt = null;
        }

        void failed() {
            failedAt = System.nanoTime();
        }

        private boolean isAvoided() {
            Long time = failedAt;
            return time != null && System.nanoTime() - time < AVOID_NANOS;
        }
    }

    private final List<Node> nodes;
    private final AtomicInteger next = new AtomicInteger();

    private InfluxNodes(List<Node> nodes) {
        this.nodes = nodes;
    }

    /**
     * @param urls          逗号分隔的地址
     * @param defaultScheme 第一个地址没写协议时使用的协议；其余没写协议的地址沿用第一个的，以免误用明文发送 token
     */
    static InfluxNodes parse(String urls, String defaultScheme) {
        List<Node> nodes = new ArrayList<>();
        String scheme = defaultScheme;
        for (String url : urls.split(",", -1)) {
            URI uri = uri(url.strip().replaceAll("/+$", ""), scheme);
            if (nodes.isEmpty()) {
                scheme = uri.getScheme();
            }
            nodes.add(new Node(uri.toString()));
        }
        return new InfluxNodes(List.copyOf(nodes));
    }

    private static URI uri(String address, String defaultScheme) {
        try {
            URI uri = URI.create(address.contains("://") ? address : defaultScheme + "://" + address);
            if (uri.getHost() != null && uri.getUserInfo() == null
                    && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                return uri;
            }
        } catch (IllegalArgumentException e) {
            // 与其他不合法的地址一样，在下面报告；不输出地址，其中可能含有敏感信息
        }
        throw new IllegalArgumentException("Expected InfluxDB URLs such as host:8181 or https://host:8181,"
                + " separated by commas");
    }

    /** 第一个节点的协议。 */
    String scheme() {
        return URI.create(nodes.get(0).baseUrl).getScheme();
    }

    /** 本次请求依次尝试的节点，包含全部节点：都连不上时仍会尝试，以便及时发现恢复。 */
    List<Node> candidates() {
        int start = Math.floorMod(next.getAndIncrement(), nodes.size());
        List<Node> healthy = new ArrayList<>(nodes.size());
        List<Node> avoided = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            Node node = nodes.get((start + i) % nodes.size());
            (node.isAvoided() ? avoided : healthy).add(node);
        }
        healthy.addAll(avoided);
        return healthy;
    }
}
