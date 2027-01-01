package de.brasi.nova.taskmanagement.personfirm;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Eigener S2S-Zugang; deaktiviert ohne Pflichtwerte und ohne Abruf. */
@ConfigurationProperties(PersonFirmSyncProperties.PREFIX)
public record PersonFirmSyncProperties(
    @DefaultValue("false") boolean enabled,
    String identityBaseUrl,
    OAuth2 oauth2,
    @DefaultValue("10m") Duration interval,
    @DefaultValue("50") int pageSize,
    @DefaultValue("5s") Duration connectTimeout,
    @DefaultValue("30s") Duration readTimeout) {

  public static final String PREFIX = "task-management.person-firm-sync";
  public static final String SCOPE = "identity:effective-permissions:read";

  /** Nennt ausschliesslich unvollstaendige Schluessel, niemals deren Werte. */
  public void requireCompleteWhenEnabled() {
    if (!enabled) {
      return;
    }
    final List<String> invalid = new ArrayList<>();
    if (!validUrl(identityBaseUrl)) invalid.add("identity-base-url");
    if (oauth2 == null || !validUrl(oauth2.tokenUrl())) invalid.add("oauth2.token-url");
    if (oauth2 == null || blank(oauth2.clientId())) invalid.add("oauth2.client-id");
    if (oauth2 == null || blank(oauth2.clientSecret())) invalid.add("oauth2.client-secret");
    if (oauth2 == null || !SCOPE.equals(oauth2.scope())) invalid.add("oauth2.scope");
    if (!positive(interval)) invalid.add("interval");
    if (pageSize < 1 || pageSize > 200) invalid.add("page-size");
    if (!positive(connectTimeout)) invalid.add("connect-timeout");
    if (!positive(readTimeout)) invalid.add("read-timeout");
    if (!invalid.isEmpty()) {
      throw new IllegalStateException(
          "Personen-Firmen-Abgleich ist eingeschaltet; unvollstaendige"
              + " oder ungueltige Schluessel unter "
              + PREFIX
              + ": "
              + String.join(", ", invalid));
    }
  }

  private static boolean positive(final Duration value) {
    return value != null
        && value.compareTo(Duration.ofMillis(1)) >= 0
        && value.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0;
  }

  private static boolean blank(final String value) {
    return value == null || value.isBlank();
  }

  private static boolean validUrl(final String value) {
    if (blank(value)) return false;
    try {
      final URI uri = URI.create(value);
      return ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
          && uri.getHost() != null
          && uri.getUserInfo() == null
          && uri.getQuery() == null
          && uri.getFragment() == null;
    } catch (final IllegalArgumentException ignored) {
      return false;
    }
  }

  @Override
  public String toString() {
    return "PersonFirmSyncProperties[enabled=" + enabled + "]";
  }

  /** Eigener OAuth-Client; alle Verbindungswerte sind von der Textdarstellung ausgeschlossen. */
  public record OAuth2(String tokenUrl, String clientId, String clientSecret, String scope) {
    @Override
    public String toString() {
      return "OAuth2[geschuetzt]";
    }
  }
}
