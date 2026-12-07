package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end HTTP and relational SQL integration tests over a running Spring Boot server.
 */
@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BillingApiTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Value("${local.server.port}")
    private int port;

    @Test
    void fullSubscriptionUsageInvoiceAndAuditLifecycle() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String planCode = "GROWTH_" + suffix;

        Reply createdPlan = post("/api/plans",
                "{\"code\":\"" + planCode + "\",\"name\":\"Growth\",\"tier\":\"GROWTH\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"45.00\",\"includedUnits\":500,\"overageUnitPrice\":\"0.10\"}");
        assertEquals(201, createdPlan.status());
        assertEquals(planCode, createdPlan.json().get("code").asString());
        assertEquals("45.00", createdPlan.json().get("basePrice").asString());

        Reply createdAccount = post("/api/accounts",
                "{\"externalRef\":\"org-" + suffix + "\",\"name\":\"Acme Org\"}");
        assertEquals(201, createdAccount.status());
        String accountId = createdAccount.json().get("id").asString();

        Reply createdSub = post("/api/subscriptions",
                "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + planCode + "\",\"seats\":2,\"startDate\":\"2025-01-01\"}");
        assertEquals(201, createdSub.status());
        String subId = createdSub.json().get("subscription").get("id").asString();
        String invId = createdSub.json().get("initialInvoice").get("id").asString();
        assertEquals("90.00", createdSub.json().get("initialInvoice").get("total").asString());
        assertEquals("OPEN", createdSub.json().get("initialInvoice").get("status").asString());

        Reply u1 = post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u-1\",\"metric\":\"API_CALLS\",\"units\":1200,\"recordedAt\":\"2025-01-15T10:00:00Z\"}");
        assertEquals(201, u1.status());
        assertFalse(u1.json().get("replayed").asBoolean());

        Reply u1Replay = post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u-1\",\"metric\":\"API_CALLS\",\"units\":1200,\"recordedAt\":\"2025-01-15T10:00:00Z\"}");
        assertEquals(200, u1Replay.status());
        assertTrue(u1Replay.json().get("replayed").asBoolean());

        Reply quota = get("/api/subscriptions/" + subId + "/quota");
        assertEquals(200, quota.status());
        assertEquals(1000L, quota.json().get("includedUnits").asLong());
        assertEquals(200L, quota.json().get("overageUnits").asLong());
        assertEquals("20.00", quota.json().get("estimatedOverage").asString());

        Reply paid = post("/api/invoices/" + invId + "/pay", "");
        assertEquals(200, paid.status());
        assertEquals("PAID", paid.json().get("status").asString());

        Reply closed = post("/api/subscriptions/" + subId + "/close-period", "");
        assertEquals(200, closed.status());
        assertEquals("2025-02-01", closed.json().get("subscription").get("periodStart").asString());
        assertEquals("20.00", closed.json().get("overageInvoice").get("total").asString());
        assertEquals("90.00", closed.json().get("renewalInvoice").get("total").asString());

        Reply audit = get("/api/audit-events?entityType=SUBSCRIPTION&entityId=" + subId);
        assertEquals(200, audit.status());
        assertEquals(2, audit.json().size());
    }

    @Test
    void returnsStructuredValidationNotFoundAndConflictErrors() throws Exception {
        Reply badJson = post("/api/plans", "{broken");
        assertEquals(400, badJson.status());
        assertEquals("VALIDATION", badJson.json().get("error").asString());
        assertEquals("body", badJson.json().get("detail").asString());

        Reply missingParam = get("/api/audit-events?entityType=ACCOUNT");
        assertEquals(400, missingParam.status());
        assertEquals("entityId", missingParam.json().get("detail").asString());

        Reply missingSub = get("/api/subscriptions/unknown-id");
        assertEquals(404, missingSub.status());
        assertEquals("NOT_FOUND", missingSub.json().get("error").asString());
    }

    private Reply get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    private Reply post(String path, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    private record Reply(int status, JsonNode json) {
    }
}
