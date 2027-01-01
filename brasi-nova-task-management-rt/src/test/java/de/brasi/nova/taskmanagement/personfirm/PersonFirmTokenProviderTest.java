package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class PersonFirmTokenProviderTest {
  @Test
  void own_client_credentials_token_is_cached_and_errors_are_sanitized() {
    final var template = new RestTemplate();
    final var server = MockRestServiceServer.bindTo(template).build();
    final var oauth = new PersonFirmSyncProperties.OAuth2("https://identity.example.test/token",
        "synthetic-client", "synthetic-secret", PersonFirmSyncProperties.SCOPE);
    final var properties = new PersonFirmSyncProperties(true, "https://identity.example.test", oauth,
        Duration.ofMinutes(10), 50, Duration.ofSeconds(5), Duration.ofSeconds(30));
    final var provider = new PersonFirmTokenProvider(properties, template,
        Clock.fixed(Instant.parse("2027-01-01T10:00:00Z"), ZoneOffset.UTC));
    server.expect(requestTo(oauth.tokenUrl())).andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Basic c3ludGhldGljLWNsaWVudDpzeW50aGV0aWMtc2VjcmV0"))
        .andExpect(content().string("grant_type=client_credentials&scope=identity%3Aeffective-permissions%3Aread"))
        .andRespond(withSuccess("{\"access_token\":\"synthetic-token\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
    assertThat(provider.accessToken()).isEqualTo("synthetic-token");
    assertThat(provider.accessToken()).isEqualTo("synthetic-token");
    server.verify();
    server.reset();
    final var failed = new PersonFirmTokenProvider(properties, template, Clock.systemUTC());
    server.expect(requestTo(oauth.tokenUrl())).andRespond(withStatus(HttpStatus.BAD_REQUEST)
        .body("synthetic-token-response-body"));
    assertThatThrownBy(failed::accessToken).isInstanceOf(PersonFirmFetchException.class)
        .hasMessage("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.").hasNoCause();
    server.verify();
  }
}
