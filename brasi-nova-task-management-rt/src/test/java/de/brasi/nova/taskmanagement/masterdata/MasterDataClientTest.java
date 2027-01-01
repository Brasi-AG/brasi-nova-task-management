package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import java.net.SocketTimeoutException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/** Der Client nimmt nur vollstaendige, passende Antworten mit HTTP 200 an. */
class MasterDataClientTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID REF = UUID.randomUUID();
  private MockRestServiceServer server;
  private MasterDataClient client;

  @BeforeEach
  void setUp() {
    final RestTemplate template = new RestTemplate();
    server = MockRestServiceServer.bindTo(template).build();
    client =
        new MasterDataClient(
            template,
            new DivisionSyncProperties(
                false, null, null, "https://application.example.test", null, 5, null, null, null));
  }

  @Test
  void firm_uses_only_snapshot_fields_and_preserves_inactive_status() {
    respond(
        "firms",
        "{\"id\":\""
            + REF
            + "\",\"name\":\"Testfirma\","
            + "\"processingFirmId\":999,\"modelState\":{\"key\":\"DEACTIVE\"}}");
    final var firm = client.fetchFirm(TENANT, REF);
    assertThat(firm.id()).isEqualTo(REF);
    assertThat(firm.state().key()).isEqualTo("DEACTIVE");
    server.verify();
  }

  @Test
  void employee_joins_first_name_and_last_name() {
    respond(
        "employees",
        "{\"id\":\""
            + REF
            + "\",\"name\":\"Test\","
            + "\"firstName\":\"Anna\",\"loginName\":\"test-login\","
            + "\"modelState\":{\"key\":\"ACTIVE\"}}");
    assertThat(client.fetchEmployee(TENANT, REF).fullName()).isEqualTo("Anna Test");
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(ints = {201, 204, 301, 401, 403, 404, 500, 503})
  void every_status_other_than_200_is_a_failure(final int status) {
    server.expect(requestTo(url("firms"))).andRespond(withStatus(HttpStatusCode.valueOf(status)));
    assertThatThrownBy(() -> client.fetchFirm(TENANT, REF))
        .isInstanceOf(MasterDataFetchException.class);
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"id\":\"%s\",\"name\":\"Firma\"}",
        "{\"id\":\"%s\",\"modelState\":{\"key\":\"ACTIVE\"}}",
        "{\"id\":\"%s\",\"name\":\"Firma\",\"modelState\":{\"key\":\"UNKNOWN\"}}",
        "{\"id\":\"00000000-0000-0000-0000-000000000001\",\"name\":\"Firma\","
            + "\"modelState\":{\"key\":\"ACTIVE\"}}"
      })
  void invalid_firm_payload_never_becomes_a_snapshot(final String json) {
    respond("firms", json.formatted(REF));
    assertThatThrownBy(() -> client.fetchFirm(TENANT, REF))
        .isInstanceOf(MasterDataFetchException.class);
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(strings = {"name", "loginName", "modelState"})
  void missing_employee_field_is_rejected(final String field) {
    final String json =
        "{\"id\":\""
            + REF
            + "\",\"name\":\"Test\","
            + "\"firstName\":\"Anna\",\"loginName\":\"test-login\","
            + "\"modelState\":{\"key\":\"ACTIVE\"}}";
    final String missing =
        json.replaceAll("\\\"" + field + "\\\":(?:\\\"[^\\\"]*\\\"|\\{[^}]*}),?", "")
            .replace(",}", "}");
    respond("employees", missing);
    assertThatThrownBy(() -> client.fetchEmployee(TENANT, REF))
        .isInstanceOf(MasterDataFetchException.class);
    server.verify();
  }

  @Test
  void timeout_is_reported_without_response_or_connection_details() {
    server
        .expect(requestTo(url("firms")))
        .andRespond(
            request -> {
              throw new SocketTimeoutException("synthetischer Verbindungsfehler");
            });
    assertThatThrownBy(() -> client.fetchFirm(TENANT, REF))
        .isInstanceOf(MasterDataFetchException.class)
        .hasMessage("TRANSPORT_ERROR");
    server.verify();
  }

  @Test
  void optional_first_name_may_be_absent() {
    respond(
        "employees",
        "{\"id\":\""
            + REF
            + "\",\"name\":\"Test\","
            + "\"loginName\":\"test-login\",\"modelState\":{\"key\":\"ACTIVE\"}}");
    assertThat(client.fetchEmployee(TENANT, REF).fullName()).isEqualTo("Test");
    server.verify();
  }

  private String url(final String resource) {
    return "https://application.example.test/api/v1/application/"
        + TENANT
        + "/masterdata/"
        + resource
        + "/"
        + REF;
  }

  private void respond(final String resource, final String json) {
    server
        .expect(requestTo(url(resource)))
        .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
  }
}
