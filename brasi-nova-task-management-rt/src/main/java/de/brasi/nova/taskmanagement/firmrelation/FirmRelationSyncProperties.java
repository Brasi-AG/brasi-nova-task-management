package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Konfiguration des Firmenbeziehungs-Abgleichs (Intake #153, Thema 2), gebunden an {@code
 * task-management.firm-relation-sync}.
 *
 * <p>Die Vorgaben stehen in {@code application.properties}. Basis-URL und OAuth-Zugang kommen aus
 * {@code task-management.division-sync} (Entscheid 2: derselbe S2S-Client, keine neuen Secrets);
 * deshalb prueft {@link #requireCompleteWhenEnabled} diese Schluessel mit. Mit {@code
 * enabled=false} (Vorgabe) wird nichts geprueft, kein Listener und kein Nachtlauf gestartet.
 *
 * @param enabled schaltet Listener, Pflichtpruefung und Nachtlauf ein
 * @param providerDestination JMS-Topic von {@code FirmProviderChanged}
 * @param providerSubscriptionName geteilte, dauerhafte Subscription dazu; broker-weiter Queue-Name,
 *     traegt deshalb das Profil
 * @param groupEdgeDestination JMS-Topic von {@code CorporateGroupEdgeChanged}
 * @param groupEdgeSubscriptionName geteilte, dauerhafte Subscription dazu, mit Profil
 * @param maxDeliveryAttempts Zustellversuche bis zur {@code DEAD}-Quittung
 * @param resync Nachtlauf
 * @param receiptRetention Aufbewahrung der Firmen-Quittungen
 */
@ConfigurationProperties(FirmRelationSyncProperties.PREFIX)
public record FirmRelationSyncProperties(
    boolean enabled,
    String providerDestination,
    String providerSubscriptionName,
    String groupEdgeDestination,
    String groupEdgeSubscriptionName,
    @DefaultValue("5") int maxDeliveryAttempts,
    @DefaultValue Resync resync,
    @DefaultValue("P30D") Duration receiptRetention) {

  /** Praefix der Konfigurationsschluessel. */
  public static final String PREFIX = "task-management.firm-relation-sync";

  /**
   * Prueft bei eingeschaltetem Abgleich alle Pflichtwerte, auch die genutzten division-sync-Werte.
   * Die Meldung nennt nur Schluessel, nie Werte.
   *
   * @param eventProfile Wert von {@code ksf.event.profile}
   * @param divisionSync Konfiguration des Abteilungs-Abgleichs (Basis-URL, OAuth)
   * @throws IllegalStateException wenn {@code enabled=true} und ein Wert fehlt oder ungueltig ist
   */
  public void requireCompleteWhenEnabled(
      final String eventProfile, final DivisionSyncProperties divisionSync) {
    if (!enabled) {
      return;
    }
    final List<String> missing = new ArrayList<>();
    addIfBlank(missing, providerDestination, PREFIX + ".provider-destination");
    addIfBlank(missing, providerSubscriptionName, PREFIX + ".provider-subscription-name");
    addIfBlank(missing, groupEdgeDestination, PREFIX + ".group-edge-destination");
    addIfBlank(missing, groupEdgeSubscriptionName, PREFIX + ".group-edge-subscription-name");
    addIfBlank(missing, resync == null ? null : resync.cron(), PREFIX + ".resync.cron");
    final String div = DivisionSyncProperties.PREFIX;
    final DivisionSyncProperties.OAuth2 oauth2 =
        divisionSync == null ? null : divisionSync.oauth2();
    addIfBlank(
        missing,
        divisionSync == null ? null : divisionSync.applicationBaseUrl(),
        div + ".application-base-url");
    addIfBlank(missing, oauth2 == null ? null : oauth2.tokenUrl(), div + ".oauth2.token-url");
    addIfBlank(missing, oauth2 == null ? null : oauth2.clientId(), div + ".oauth2.client-id");
    addIfBlank(
        missing, oauth2 == null ? null : oauth2.clientSecret(), div + ".oauth2.client-secret");
    addIfBlank(missing, oauth2 == null ? null : oauth2.scope(), div + ".oauth2.scope");
    addIfBlank(missing, eventProfile, "ksf.event.profile");

    final List<String> invalid = new ArrayList<>();
    if (providerSubscriptionName != null
        && providerSubscriptionName.equals(groupEdgeSubscriptionName)) {
      invalid.add(
          PREFIX
              + ".provider-subscription-name und .group-edge-subscription-name muessen sich"
              + " unterscheiden");
    }
    if (resync != null
        && (resync.pageSize() < 1 || resync.pageSize() > FirmRelationClient.MAX_PAGE_SIZE)) {
      invalid.add(PREFIX + ".resync.page-size ausserhalb 1.." + FirmRelationClient.MAX_PAGE_SIZE);
    }
    if (missing.isEmpty() && invalid.isEmpty()) {
      return;
    }
    final StringBuilder message =
        new StringBuilder("Firmenbeziehungs-Abgleich ist eingeschaltet (")
            .append(PREFIX)
            .append(".enabled=true), aber");
    if (!missing.isEmpty()) {
      message.append(" diese Schlüssel fehlen: ").append(String.join(", ", missing));
    }
    if (!invalid.isEmpty()) {
      message
          .append(missing.isEmpty() ? "" : ";")
          .append(" ungültig: ")
          .append(String.join(", ", invalid));
    }
    throw new IllegalStateException(message.toString());
  }

  private static void addIfBlank(final List<String> target, final String value, final String key) {
    if (value == null || value.isBlank()) {
      target.add(key);
    }
  }

  /**
   * Nachtlauf.
   *
   * @param cron Spring-Cron-Ausdruck
   * @param pageSize Seitengroesse des Gesamtabrufs (1 bis 1000)
   */
  public record Resync(String cron, @DefaultValue("500") int pageSize) {}
}
