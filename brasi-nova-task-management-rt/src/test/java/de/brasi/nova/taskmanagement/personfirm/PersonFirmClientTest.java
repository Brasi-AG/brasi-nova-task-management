package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class PersonFirmClientTest {
  private static final String BASE =
      "https://identity.example.test/api/v1/security/effective-permissions";
  private final UUID person = UUID.randomUUID();
  private MockRestServiceServer server;
  private PersonFirmClient client;

  @BeforeEach
  void setUp() {
    final var template = new RestTemplate();
    server = MockRestServiceServer.bindTo(template).build();
    client =
        new PersonFirmClient(
            template,
            new PersonFirmSyncProperties(
                true,
                "https://identity.example.test",
                null,
                Duration.ofMinutes(10),
                50,
                Duration.ofSeconds(5),
                Duration.ofSeconds(30)));
  }

  @Test
  void empty_page_ends_bulk_and_only_single_404_means_absent_person() {
    server
        .expect(requestTo(BASE + "?page=2&size=50"))
        .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/" + person))
        .andRespond(withStatus(HttpStatusCode.valueOf(404)));
    assertThat(client.fetchPage(2)).isEmpty();
    assertThat(client.fetchPerson(person)).isEmpty();
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(ints = {204, 301, 401, 403, 404, 500})
  void non_200_page_is_not_an_empty_page(final int status) {
    server
        .expect(requestTo(BASE + "?page=0&size=50"))
        .andRespond(withStatus(HttpStatusCode.valueOf(status)).body("synthetic-response-body"));
    assertThatThrownBy(() -> client.fetchPage(0))
        .isInstanceOfSatisfying(
            PersonFirmFetchException.class,
            failure -> {
              assertThat(failure.kind()).isEqualTo(PersonFirmFetchException.Kind.HTTP);
              assertThat(failure.httpStatus()).isEqualTo(status);
            })
        .hasNoCause()
        .hasMessage("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.");
    server.verify();
  }

  @Test
  void wrong_person_is_rejected_without_exposing_response() {
    server
        .expect(requestTo(BASE + "/" + person))
        .andRespond(
            withSuccess(
                "{\"userExternalId\":\""
                    + UUID.randomUUID()
                    + "\",\"global\":[],\"members\":[],\"grantsByTenant\":{}}",
                MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client.fetchPerson(person))
        .isInstanceOf(PersonFirmFetchException.class);
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "null", "{", "{}"})
  void empty_or_malformed_bulk_is_a_failure(final String body) {
    server
        .expect(requestTo(BASE + "?page=0&size=50"))
        .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client.fetchPage(0))
        .isInstanceOfSatisfying(
            PersonFirmFetchException.class,
            failure -> assertThat(failure.kind()).isEqualTo(PersonFirmFetchException.Kind.FORMAT))
        .hasNoCause();
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(ints = {204, 301, 401, 403, 500})
  void single_fetch_errors_are_never_unknown_person(final int status) {
    server
        .expect(requestTo(BASE + "/" + person))
        .andRespond(withStatus(HttpStatusCode.valueOf(status)).body("synthetic-response-body"));
    assertThatThrownBy(() -> client.fetchPerson(person))
        .isInstanceOfSatisfying(
            PersonFirmFetchException.class,
            failure -> {
              assertThat(failure.kind()).isEqualTo(PersonFirmFetchException.Kind.HTTP);
              assertThat(failure.httpStatus()).isEqualTo(status);
            })
        .hasNoCause()
        .hasMessage("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.");
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(strings = {"application/json", "text/html", "application/octet-stream"})
  void redirect_status_precedes_body_decoding_for_page_and_single_fetch(final String contentType) {
    server
        .expect(requestTo(BASE + "?page=0&size=50"))
        .andRespond(
            withStatus(HttpStatusCode.valueOf(301))
                .contentType(MediaType.parseMediaType(contentType))
                .body("synthetic-invalid-response-body"));
    server
        .expect(requestTo(BASE + "/" + person))
        .andRespond(
            withStatus(HttpStatusCode.valueOf(301))
                .contentType(MediaType.parseMediaType(contentType))
                .body("synthetic-invalid-response-body"));
    for (final Runnable fetch :
        new Runnable[] {() -> client.fetchPage(0), () -> client.fetchPerson(person)}) {
      assertThatThrownBy(fetch::run)
          .isInstanceOfSatisfying(
              PersonFirmFetchException.class,
              failure -> {
                assertThat(failure.kind()).isEqualTo(PersonFirmFetchException.Kind.HTTP);
                assertThat(failure.httpStatus()).isEqualTo(301);
              })
          .hasNoCause()
          .hasMessage("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.");
    }
    server.verify();
  }

  @Test
  void transport_failure_has_no_connection_details_or_cause() {
    server
        .expect(requestTo(BASE + "?page=0&size=50"))
        .andRespond(
            request -> {
              throw new java.net.SocketTimeoutException("synthetic-connection-detail");
            });
    assertThatThrownBy(() -> client.fetchPage(0))
        .isInstanceOfSatisfying(
            PersonFirmFetchException.class,
            failure -> assertThat(failure.kind()).isEqualTo(PersonFirmFetchException.Kind.TIMEOUT))
        .hasNoCause()
        .hasMessage("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.");
    server.verify();
  }

  @Test
  void connection_failure_is_distinguishable_without_connection_details() {
    server
        .expect(requestTo(BASE + "?page=0&size=50"))
        .andRespond(
            request -> {
              throw new java.net.ConnectException("synthetic-connection-detail");
            });
    assertThatThrownBy(() -> client.fetchPage(0))
        .isInstanceOfSatisfying(
            PersonFirmFetchException.class,
            failure -> {
              assertThat(failure.kind()).isEqualTo(PersonFirmFetchException.Kind.CONNECTION);
              assertThat(failure.httpStatus()).isNull();
            })
        .hasNoCause()
        .hasMessage("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.");
    server.verify();
  }
}
