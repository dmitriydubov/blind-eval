package com.example.billing.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
 * JSON type handling of the credit and plan change endpoints over HTTP: a value of another JSON type becomes text in
 * a string field or is coerced into the integer seat count; objects, arrays and unreadable bodies answer 400 body.
 */
@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditApiContractTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Value("${local.server.port}")
    private int port;

    @Test
    void creditGrantReadsJsonTypesLikeTheRestOfTheApi() throws Exception {
        String accountId = post("/api/accounts", "{\"externalRef\":\"org-" + UUID.randomUUID() + "\",\"name\":\"Org\"}")
                .json().get("id").asString();
        String credits = "/api/accounts/" + accountId + "/credits";

        Reply number = post(credits, "{\"idempotencyKey\":\"grant-1\",\"amount\":50,\"reason\":true}");
        assertEquals(201, number.status());
        assertEquals("50.00", number.json().get("amount").asString());
        assertEquals("true", number.json().get("reason").asString());
        assertEquals("50.00", number.json().get("balanceAfter").asString());

        assertRefused(post(credits, "{\"idempotencyKey\":\"grant-2\",\"amount\":true,\"reason\":\"R\"}"), "amount");
        assertRefused(post(credits, "{\"idempotencyKey\":\"grant-2\",\"amount\":{},\"reason\":\"R\"}"), "body");
        assertRefused(post(credits, "{\"idempotencyKey\":\"grant-2\",\"amount\":[],\"reason\":\"R\"}"), "body");
        assertRefused(post(credits, "{\"idempotencyKey\":\"grant-2\""), "body");
        assertRefused(post(credits, "{\"idempotencyKey\":\"grant-2\",\"amount\":\"abc\",\"reason\":\"R\"}"), "amount");
        assertEquals(1, get(credits).json().size());
    }

    @Test
    void planChangeCoercesSeatsAndRefusesOtherJsonTypes() throws Exception {
        String quote = "/api/subscriptions/sub-" + UUID.randomUUID() + "/plan-change/quote";
        assertRefused(post(quote, body("\"4\"")), "NOT_FOUND", 404);
        assertRefused(post(quote, body("4.5")), "NOT_FOUND", 404);
        assertRefused(post(quote, body("\"\"")), "targetSeats");
        assertRefused(post(quote, body("\"abc\"")), "body");
        assertRefused(post(quote, body("true")), "body");
        assertRefused(post(quote, body("{}")), "body");
        assertRefused(post(quote, body("[]")), "body");
        assertRefused(post(quote, "{\"targetPlanCode\":\"PRO_M\",\"targetSeats\":4,\"effectiveAt\":true}"), "effectiveAt");
        assertRefused(post(quote, "{\"targetPlanCode\":\"PRO_M\",\"targetSeats\":4,\"effectiveAt\":20270317}"), "effectiveAt");
        assertRefused(post(quote, "{\"targetPlanCode\":\"PRO_M\",\"targetSeats\":4,\"effectiveAt\":{}}"), "body");
    }

    private static String body(String seats) {
        return "{\"targetPlanCode\":\"PRO_M\",\"targetSeats\":" + seats + ",\"effectiveAt\":\"2027-03-17T10:00:00Z\"}";
    }

    private static void assertRefused(Reply reply, String detail) {
        assertRefused(reply, detail, 400);
    }

    private static void assertRefused(Reply reply, String detailOrError, int status) {
        assertEquals(status, reply.status());
        JsonNode json = reply.json();
        String actual = status == 400 ? json.get("detail").asString() : json.get("error").asString();
        assertEquals(detailOrError, actual);
    }

    private Reply get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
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
