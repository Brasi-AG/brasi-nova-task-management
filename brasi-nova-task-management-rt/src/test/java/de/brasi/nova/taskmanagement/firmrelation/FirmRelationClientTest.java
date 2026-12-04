package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.TenantFirmRelationsPayload;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/**
 * Prueft {@link FirmRelationClient} (Intake #153, Thema 2) gegen einen {@link
 * MockRestServiceServer}: Pfade aus der Basis-URL, 404 als NotFound, technische Fehler und
 * unbrauchbare Antworten als {@link FirmRelationFetchException}.
 */
class FirmRelationClientTest {

  private static final String BASE_URL = "https://application.example.test";
  private static final UUID TENANT = UUID.fromString("00000153-0000-0000-0000-000000000561");
  private static final UUID FIRM = UUID.fromString("00000153-0000-0000-aaaa-000000000001");
  private static final UUID PARENT = UUID.fromString("00000153-0000-0000-aaaa-000000000002");
  private static final UUID EDGE = UUID.fromString("00000153-0000-0000-eeee-000000000001");

  private MockRestServiceServer server;
  private FirmRelationClient client;

  @BeforeEach
  void setUp() {
    final RestTemplate restTemplate = new RestTemplate();
    server = MockRestServiceServer.bindTo(restTemplate).build();
    client = new FirmRelationClient(restTemplate, properties());
  }

  @Test
  @DisplayName("Einzelabruf 200: Pfad je Firma, Stand mit Kante")
  void fetch_firm_200_maps_state() {
    server
        .expect(once(), requestTo(firmUrl()))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess(firmJson(FIRM), MediaType.APPLICATION_JSON));

    final FirmRelationFetchResult result = client.fetchFirm(TENANT, FIRM);

    assertThat(result).isInstanceOf(FirmRelationFetchResult.Found.class);
    final var state = ((FirmRelationFetchResult.Found) result).state();
    assertThat(state.firmId()).isEqualTo(FIRM);
    assertThat(state.version()).isEqualTo(3);
    assertThat(state.asChild())
        .singleElement()
        .satisfies(e -> assertThat(e.edgeId()).isEqualTo(EDGE));
    server.verify();
  }

  @Test
  @DisplayName("Einzelabruf 404: NotFound")
  void fetch_firm_404_is_not_found() {
    server.expect(once(), requestTo(firmUrl())).andRespond(withStatus(HttpStatus.NOT_FOUND));

    assertThat(client.fetchFirm(TENANT, FIRM)).isInstanceOf(FirmRelationFetchResult.NotFound.class);
    server.verify();
  }

  @Test
  @DisplayName("Einzelabruf 503: technischer Fehler mit Status")
  void fetch_firm_503_is_failure() {
    server
        .expect(once(), requestTo(firmUrl()))
        .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

    assertThatThrownBy(() -> client.fetchFirm(TENANT, FIRM))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("503");
    server.verify();
  }

  @Test
  @DisplayName("Einzelabruf: Antwort fuer eine andere Firma ist ein Fehler")
  void fetch_firm_mismatch_is_failure() {
    server
        .expect(once(), requestTo(firmUrl()))
        .andRespond(withSuccess(firmJson(PARENT), MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.fetchFirm(TENANT, FIRM))
        .isInstanceOf(FirmRelationFetchException.class);
    server.verify();
  }

  @Test
  @DisplayName("Einzelabruf: fehlende Kantenliste ist keine leere")
  void fetch_firm_missing_edges_is_failure() {
    server
        .expect(once(), requestTo(firmUrl()))
        .andRespond(
            withSuccess(
                "{\"firmId\":\"" + FIRM + "\",\"version\":3,\"status\":\"ACTIVE\",\"asParent\":[]}",
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.fetchFirm(TENANT, FIRM))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("asChild");
    server.verify();
  }

  @Test
  @DisplayName("Gesamtabruf: Pfad mit page und size, Seite gelesen")
  void fetch_tenant_page_maps_page() {
    server
        .expect(once(), requestTo(BASE_URL + tenantPath() + "?page=1&size=200"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                "{\"tenantId\":\""
                    + TENANT
                    + "\",\"firms\":["
                    + firmJson(FIRM)
                    + "],\"page\":{\"number\":1,\"size\":200,\"totalFirms\":201,\"totalPages\":2}}",
                MediaType.APPLICATION_JSON));

    final TenantFirmRelationsPayload page = client.fetchTenantPage(TENANT, 1, 200);

    assertThat(page.firms()).singleElement().satisfies(f -> assertThat(f.firmId()).isEqualTo(FIRM));
    assertThat(page.page().totalPages()).isEqualTo(2);
    server.verify();
  }

  @Test
  @DisplayName("Gesamtabruf 404: Fehler, kein leerer Mandant")
  void fetch_tenant_page_404_is_failure() {
    server
        .expect(once(), requestTo(BASE_URL + tenantPath() + "?page=0&size=500"))
        .andRespond(withStatus(HttpStatus.NOT_FOUND));

    assertThatThrownBy(() -> client.fetchTenantPage(TENANT, 0, 500))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("404");
    server.verify();
  }

  @Test
  @DisplayName("Gesamtabruf: Seitengroesse ausserhalb 1 bis 1000 wird abgewiesen")
  void fetch_tenant_page_rejects_size() {
    assertThatThrownBy(() -> client.fetchTenantPage(TENANT, 0, 1001))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> client.fetchTenantPage(TENANT, 0, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("Gesamtabruf: fehlendes Feld der Seiteninfo ist ein Fehler, kein Ende")
  void fetch_tenant_page_missing_page_field_is_failure() {
    final String[] pages = {
      "{\"size\":500,\"totalFirms\":1,\"totalPages\":1}",
      "{\"number\":0,\"totalFirms\":1,\"totalPages\":1}",
      "{\"number\":0,\"size\":500,\"totalPages\":1}",
      "{\"number\":0,\"size\":500,\"totalFirms\":1}",
    };
    final String[] fields = {"page.number", "page.size", "page.totalFirms", "page.totalPages"};
    for (int i = 0; i < pages.length; i++) {
      final String field = fields[i];
      server.reset();
      respondPage(pages[i], 0);
      assertThatThrownBy(() -> client.fetchTenantPage(TENANT, 0, 500))
          .isInstanceOf(FirmRelationFetchException.class)
          .hasMessageContaining(field);
    }
  }

  @Test
  @DisplayName("Gesamtabruf: negatives Feld oder falsche Seitennummer ist ein Fehler")
  void fetch_tenant_page_negative_or_wrong_number_is_failure() {
    respondPage("{\"number\":0,\"size\":500,\"totalFirms\":1,\"totalPages\":-1}", 0);
    assertThatThrownBy(() -> client.fetchTenantPage(TENANT, 0, 500))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("negativ");

    server.reset();
    respondPage("{\"number\":0,\"size\":500,\"totalFirms\":600,\"totalPages\":2}", 1);
    assertThatThrownBy(() -> client.fetchTenantPage(TENANT, 1, 500))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("Seite 0 statt 1");
  }

  @Test
  @DisplayName("Gesamtabruf: keine Seiten bei positiver Firmenzahl ist ein Fehler, kein Ende")
  void fetch_tenant_page_zero_pages_with_firms_is_failure() {
    respondPage("{\"number\":0,\"size\":500,\"totalFirms\":3,\"totalPages\":0}", 0);

    assertThatThrownBy(() -> client.fetchTenantPage(TENANT, 0, 500))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("0 Seiten bei 3 Firmen");
  }

  @Test
  @DisplayName("Gesamtabruf: keine Seiten bei null Firmen (leerer Mandant) bleibt gueltig")
  void fetch_tenant_page_zero_pages_without_firms_is_valid() {
    respondPage("{\"number\":0,\"size\":500,\"totalFirms\":0,\"totalPages\":0}", 0);

    assertThat(client.fetchTenantPage(TENANT, 0, 500).page().totalPages()).isZero();
  }

  private void respondPage(final String pageJson, final int page) {
    server
        .expect(once(), requestTo(BASE_URL + tenantPath() + "?page=" + page + "&size=500"))
        .andRespond(
            withSuccess(
                "{\"tenantId\":\""
                    + TENANT
                    + "\",\"firms\":["
                    + firmJson(FIRM)
                    + "],\"page\":"
                    + pageJson
                    + "}",
                MediaType.APPLICATION_JSON));
  }

  private static String tenantPath() {
    return "/api/v1/application/" + TENANT + "/masterdata/firm-relations";
  }

  private static String firmUrl() {
    return BASE_URL + tenantPath() + "/" + FIRM;
  }

  private static String firmJson(final UUID firmId) {
    return "{\"firmId\":\""
        + firmId
        + "\",\"version\":3,\"status\":\"ACTIVE\",\"providerFirmId\":null,\"asParent\":[],"
        + "\"asChild\":[{\"edgeId\":\""
        + EDGE
        + "\",\"version\":1,\"status\":\"ACTIVE\",\"parentFirmId\":\""
        + PARENT
        + "\",\"childFirmId\":\""
        + firmId
        + "\",\"validFrom\":\"2026-01-01\",\"validTo\":null}],"
        + "\"links\":{\"self\":\"/x\"}}";
  }

  private static DivisionSyncProperties properties() {
    return new DivisionSyncProperties(
        true,
        "jms.topic.brasi-nova.dev-ui.divisions.DivisionMembershipChanged",
        "task-management.division-membership",
        BASE_URL,
        new DivisionSyncProperties.OAuth2(
            "https://identity.example.test/oauth2/token",
            "tm-test-client",
            "test-secret-value",
            "masterdata.sync.read"),
        5,
        new DivisionSyncProperties.Http(Duration.ofSeconds(5), Duration.ofSeconds(15)),
        new DivisionSyncProperties.Resync("0 30 3 * * *"),
        Duration.ofDays(30));
  }
}
