package com.adaptivecache;

import com.adaptivecache.classifier.TrafficClass;
import com.adaptivecache.classifier.TrafficClassifier;
import com.adaptivecache.origin.OriginServer;
import com.adaptivecache.policy.AdaptivePolicyEngine;
import com.adaptivecache.proxy.ProxyServer;
import com.adaptivecache.stats.CostModel;
import com.adaptivecache.stats.RequestStats;
import com.adaptivecache.stats.RequestStatsRegistry;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies rolling p50/p95/p99 latency percentiles and the structured
 * {@code /_stats.json} telemetry endpoint.
 */
class TelemetryJsonAndPercentilesTest {

    @Test
    void registryComputesExactRollingLatencyPercentiles() {
        RequestStatsRegistry reg = new RequestStatsRegistry(64);
        assertEquals(0L, reg.p50LatencyMs());
        assertEquals(0L, reg.p95LatencyMs());
        assertEquals(0L, reg.p99LatencyMs());

        for (long ms = 1; ms <= 100; ms++) {
            reg.record("GET /k", RequestStats.Outcome.HIT,
                    TrafficClass.HOT, ms, 128L, true);
        }
        assertEquals(50L, reg.p50LatencyMs());
        assertEquals(95L, reg.p95LatencyMs());
        assertEquals(99L, reg.p99LatencyMs());
        assertTrue(reg.snapshot().get(0).getP95LatencyMs() >= 60L);
    }

    @Test
    void statsJsonEndpointExposesStructuredSnapshotAndPercentiles() throws Exception {
        OriginServer origin = new OriginServer(0).start();
        ProxyServer proxy = new ProxyServer(0,
                "http://localhost:" + origin.port(),
                64, new AdaptivePolicyEngine(5, 5, 5, 10, 60),
                new TrafficClassifier(), new RequestStatsRegistry(256),
                new CostModel(), 2000).start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            String base = "http://localhost:" + proxy.port();

            client.send(HttpRequest.newBuilder()
                    .uri(URI.create(base + "/hot/json-1")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            client.send(HttpRequest.newBuilder()
                    .uri(URI.create(base + "/hot/json-1")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());

            HttpResponse<String> jsonResp = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(base + "/_stats.json")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, jsonResp.statusCode());
            assertTrue(jsonResp.headers().firstValue("Content-Type")
                    .orElse("").contains("application/json"));

            String body = jsonResp.body();
            assertTrue(body.contains("\"status\": \"OK\""));
            assertTrue(body.contains("\"totalRequests\": 2"));
            assertTrue(body.contains("\"hits\": 1"));
            assertTrue(body.contains("\"latencyMs\":"));
            assertTrue(body.contains("\"p95\":"));
            assertTrue(body.contains("\"cache\":"));

            HttpResponse<String> promResp = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(base + "/metrics")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertTrue(promResp.body().contains("adaptcache_latency_p95_ms"));
            assertTrue(promResp.body().contains("adaptcache_latency_p99_ms"));
        } finally {
            proxy.stop();
            origin.stop();
        }
    }
}
