package dev.meteredbilling.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.meteredbilling.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP contract: status codes, problem details, decimals as strings, idempotency headers. */
class ApiIT extends IntegrationTest {

    @LocalServerPort
    int port;
    @Autowired
    JsonMapper json;

    private RestClient http;

    record Response(int status, String contentType, JsonNode body) {
    }

    @BeforeEach
    void client() {
        http = RestClient.create("http://localhost:" + port);
    }

    private Response call(HttpMethod method, String path, String body, String... headers) {
        RestClient.RequestBodySpec request = http.method(method).uri(path);
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        return request.exchange((req, res) -> {
            byte[] bytes = res.getBody().readAllBytes();
            MediaType type = res.getHeaders().getContentType();
            return new Response(res.getStatusCode().value(), type == null ? null : type.toString(),
                    bytes.length == 0 ? null : json.readTree(bytes));
        });
    }

    private Response post(String path, String body, String... headers) {
        return call(HttpMethod.POST, path, body, headers);
    }

    private Response get(String path) {
        return call(HttpMethod.GET, path, null);
    }

    @Test
    @DisplayName("the README walkthrough, end to end over HTTP")
    void walkthrough() {
        Response tariff = post("/api/v1/tariffs", """
                {"code": "HOME-2026", "name": "Home tiered", "currency": "EUR", "timeZone": "Europe/Berlin",
                 "version": {"effectiveFrom": "2026-01-01", "standingChargePerDay": "0.45",
                             "energy": {"model": "TIERED", "tiers": [{"upToKwh": "100", "unitPrice": "0.28"},
                                                                    {"unitPrice": "0.34"}]}}}
                """);
        assertThat(tariff.status()).isEqualTo(201);
        assertThat(tariff.body().at("/versions/0/standingChargePerDay").isString()).isTrue();
        String tariffId = tariff.body().get("id").asString();

        Response account = post("/api/v1/accounts", "{\"name\": \"Flat 3B\", \"tariffId\": \"" + tariffId + "\"}");
        assertThat(account.status()).isEqualTo(201);
        assertThat(account.body().get("currency").asString()).isEqualTo("EUR");
        String accountId = account.body().get("id").asString();

        Response meter = post("/api/v1/accounts/" + accountId + "/meters", "{\"serialNumber\": \"SN-0001\"}");
        assertThat(meter.status()).isEqualTo(201);
        String meterId = meter.body().get("id").asString();

        String reading = "{\"deviceReadingId\": \"r-1\", \"readAt\": \"2026-01-01T00:00:00+01:00\", \"value\": 1000}";
        assertThat(post("/api/v1/meters/" + meterId + "/readings", reading).status()).isEqualTo(201);
        Response replay = post("/api/v1/meters/" + meterId + "/readings", reading);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("value").asString()).isEqualTo("1000");
        Response conflict = post("/api/v1/meters/" + meterId + "/readings",
                "{\"deviceReadingId\": \"r-1\", \"readAt\": \"2026-01-01T00:00:00+01:00\", \"value\": 1001}");
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.contentType()).isEqualTo("application/problem+json");
        assertThat(conflict.body().get("code").asString()).isEqualTo("IDEMPOTENCY_CONFLICT");

        Response batch = post("/api/v1/readings/batch", """
                {"readings": [
                  {"meterId": "%1$s", "deviceReadingId": "r-3", "readAt": "2026-02-01T00:00:00+01:00", "value": "1186"},
                  {"meterId": "%1$s", "deviceReadingId": "r-2", "readAt": "2026-01-16T00:00:00+01:00", "value": "1090.5"},
                  {"meterId": "%1$s", "deviceReadingId": "r-x", "readAt": "2026-01-20T00:00:00+01:00", "value": "12"}
                ]}""".formatted(meterId));
        assertThat(batch.status()).isEqualTo(200);
        assertThat(batch.body().get("created").asInt()).isEqualTo(3);
        assertThat(batch.body().at("/results/2/reading/anomaly").asString()).isEqualTo("BELOW_PREVIOUS");

        Response consumption = get("/api/v1/meters/" + meterId
                + "/consumption?from=2025-12-31T23:00:00Z&to=2026-01-31T23:00:00Z");
        assertThat(consumption.body().get("quantity").asString()).isEqualTo("186.000000");

        Response run = post("/api/v1/accounts/" + accountId + "/invoices",
                "{\"periodStart\": \"2026-01-01\", \"periodEnd\": \"2026-02-01\"}");
        assertThat(run.status()).isEqualTo(201);
        assertThat(run.body().at("/total/amount").asString()).isEqualTo("71.19");
        assertThat(run.body().at("/total/currency").asString()).isEqualTo("EUR");
        String invoiceId = run.body().get("id").asString();
        assertThat(post("/api/v1/accounts/" + accountId + "/invoices",
                "{\"periodStart\": \"2026-01-01\", \"periodEnd\": \"2026-02-01\"}").status()).isEqualTo(200);

        assertThat(post("/api/v1/invoices/" + invoiceId + "/issue", null).body().get("status").asString())
                .isEqualTo("ISSUED");

        Response noKey = post("/api/v1/invoices/" + invoiceId + "/payments", "{\"amount\": \"10.00\", \"currency\": \"EUR\"}");
        assertThat(noKey.status()).isEqualTo(400);
        assertThat(noKey.contentType()).isEqualTo("application/problem+json");

        Response paid = post("/api/v1/invoices/" + invoiceId + "/payments",
                "{\"amount\": \"50.00\", \"currency\": \"EUR\"}", "Idempotency-Key", "pay-1");
        assertThat(paid.status()).isEqualTo(201);
        assertThat(paid.body().at("/invoice/amountPaid/amount").asString()).isEqualTo("50.00");
        assertThat(post("/api/v1/invoices/" + invoiceId + "/payments",
                "{\"amount\": \"50.00\", \"currency\": \"EUR\"}", "Idempotency-Key", "pay-1").status()).isEqualTo(200);

        Response over = post("/api/v1/invoices/" + invoiceId + "/payments",
                "{\"amount\": \"30.00\", \"currency\": \"EUR\"}", "Idempotency-Key", "pay-2");
        assertThat(over.status()).isEqualTo(409);
        assertThat(over.body().get("code").asString()).isEqualTo("OVERPAYMENT");
        assertThat(over.body().get("outstanding").asString()).isEqualTo("21.19");

        Response balance = get("/api/v1/accounts/" + accountId + "/balance");
        assertThat(balance.body().at("/receivable/amount").asString()).isEqualTo("21.19");
        assertThat(balance.body().at("/cash/amount").asString()).isEqualTo("50.00");

        Response events = get("/api/v1/outbox/events");
        assertThat(events.body().get(0).get("eventType").asString()).isEqualTo("invoice.issued");
        assertThat(events.body().get(0).at("/payload/total").asString()).isEqualTo("71.19");

        Response trial = get("/api/v1/ledger/trial-balance");
        assertThat(trial.body().at("/currencies/0/balanced").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("errors are problem details: 400 with field errors, 404, 409 with a code")
    void problemDetails() {
        Response invalid = post("/api/v1/accounts", "{\"name\": \"\"}");
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.contentType()).isEqualTo("application/problem+json");
        assertThat(invalid.body().get("errors").toString()).contains("name").contains("tariffId");

        Response missing = get("/api/v1/accounts/00000000-0000-0000-0000-000000000000");
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.body().get("detail").asString()).contains("not found");

        Response badTariff = post("/api/v1/tariffs", """
                {"code": "BAD", "name": "overlapping bands", "currency": "EUR", "timeZone": "Europe/Berlin",
                 "version": {"effectiveFrom": "2026-01-01", "standingChargePerDay": "0",
                   "energy": {"model": "TIME_OF_USE", "bands": [
                     {"name": "PEAK", "unitPrice": "0.4", "windows": [{"from": "07:00", "to": "22:00"}]},
                     {"name": "OFF", "unitPrice": "0.2", "windows": [{"from": "21:00", "to": "07:00"}]}]}}}
                """);
        assertThat(badTariff.status()).isEqualTo(400);
        assertThat(badTariff.body().get("detail").asString()).contains("overlap at 21:00");

        Response precise = post("/api/v1/readings/batch", """
                {"readings": [{"meterId": "00000000-0000-0000-0000-000000000000", "deviceReadingId": "x",
                               "readAt": "2026-01-01T00:00:00Z", "value": "1.0005"}]}
                """);
        assertThat(precise.status()).as("a malformed batch is rejected whole").isEqualTo(400);
    }

    @Test
    @DisplayName("OpenAPI document and health endpoint are served")
    void operability() {
        Response docs = get("/v3/api-docs");
        assertThat(docs.status()).isEqualTo(200);
        assertThat(docs.body().get("paths").has("/api/v1/invoices/{invoiceId}/payments")).isTrue();

        Response health = get("/actuator/health");
        assertThat(health.body().get("status").asString()).isEqualTo("UP");
    }
}
