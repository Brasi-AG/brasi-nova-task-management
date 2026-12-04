package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.keel.framework.api.event.NovaEventDeliveryMode;
import io.keel.framework.api.event.NovaEventEnvelope;
import io.keel.framework.api.event.NovaEventLinks;
import io.keel.framework.api.event.NovaEventSemantics;
import io.keel.framework.integration.event.publish.NovaEventHeaders;
import io.keel.framework.integration.event.publish.NovaEventStandardHeaders;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.ObjectMessage;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Prueft {@link FirmRelationSignalGuard} (Intake #153, Thema 2) mit gemockten JMS-Nachrichten: nur
 * die JMS-Properties zaehlen, der Body wird nie gelesen. Die Header entstehen ueber KSF {@link
 * NovaEventStandardHeaders#assemble}, wie im {@code FirmRelationEventWriter} von application.
 */
class FirmRelationSignalGuardTest {

  private static final UUID EVT = UUID.fromString("00000153-0000-0000-eeee-000000000153");
  private static final UUID TEN = UUID.fromString("00000153-0000-0000-0000-000000000561");
  private static final UUID AGG = UUID.fromString("00000153-0000-0000-aaaa-000000000001");

  private final FirmRelationSignalGuard guard = new FirmRelationSignalGuard();

  @Test
  @DisplayName("FirmProviderChanged als ObjectMessage: Signal mit Zustellversuch, Body ungelesen")
  void provider_signal_accepted_without_body() throws JMSException {
    final Map<String, String> headers = headers(FirmRelationSignal.FIRM_PROVIDER_CHANGED);
    headers.put("JMSXDeliveryCount", "3");
    final ObjectMessage msg = message(headers);

    assertThat(guard.parse(msg, FirmRelationSignal.FIRM_PROVIDER_CHANGED))
        .contains(
            new FirmRelationSignal(
                FirmRelationSignal.FIRM_PROVIDER_CHANGED,
                EVT,
                TEN,
                AGG,
                FirmRelationSignal.FIRM_AGGREGATE,
                3));
    verify(msg, never()).getObject();
    verify(msg, never()).getBody(any());
  }

  @Test
  @DisplayName("CorporateGroupEdgeChanged: Signal mit Aggregattyp FirmAssociation, Versuch 1")
  void edge_signal_accepted() throws JMSException {
    final ObjectMessage msg = message(headers(FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED));

    assertThat(guard.parse(msg, FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED))
        .contains(
            new FirmRelationSignal(
                FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED,
                EVT,
                TEN,
                AGG,
                FirmRelationSignal.EDGE_AGGREGATE,
                1));
    verify(msg, never()).getObject();
  }

  @Test
  @DisplayName("fremder Ereignisname am Listener wird verworfen")
  void foreign_event_name_rejected() throws JMSException {
    final ObjectMessage msg = message(headers(FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED));

    assertThat(guard.parse(msg, FirmRelationSignal.FIRM_PROVIDER_CHANGED)).isEmpty();
  }

  @Test
  @DisplayName("je Pflicht-Property fehlend oder falsch: verworfen")
  void each_required_property_missing_or_wrong_rejected() throws JMSException {
    final String name = FirmRelationSignal.FIRM_PROVIDER_CHANGED;
    final String[] required = {
      NovaEventHeaders.EVENT_NAME,
      NovaEventHeaders.EVENT_ID,
      NovaEventHeaders.TENANT_ID,
      NovaEventHeaders.AGGREGATE_ID,
      NovaEventHeaders.AGGREGATE_TYPE,
      NovaEventHeaders.SEMANTICS,
    };
    for (final String key : required) {
      final Map<String, String> missing = headers(name);
      missing.remove(key);
      assertThat(guard.parse(message(missing), name)).as("fehlt: " + key).isEmpty();

      final Map<String, String> wrong = headers(name);
      wrong.put(key, "keine-uuid-und-falsch");
      assertThat(guard.parse(message(wrong), name)).as("falsch: " + key).isEmpty();
    }
    final Map<String, String> edgeType = headers(name);
    edgeType.put(NovaEventHeaders.AGGREGATE_TYPE, FirmRelationSignal.EDGE_AGGREGATE);
    assertThat(guard.parse(message(edgeType), name)).isEmpty();
    final Map<String, String> command = headers(name);
    command.put(NovaEventHeaders.SEMANTICS, "COMMAND");
    assertThat(guard.parse(message(command), name)).isEmpty();
  }

  // ---- Hilfsmethoden --------------------------------------------------------------------------

  private static Map<String, String> headers(final String eventName) {
    final Map<String, String> headers = new LinkedHashMap<>();
    NovaEventStandardHeaders.assemble(envelope(eventName), null, "brasi-nova-application")
        .forEach((key, value) -> headers.put(key, String.valueOf(value)));
    return headers;
  }

  private static NovaEventEnvelope envelope(final String eventName) {
    final boolean edge = FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED.equals(eventName);
    final String link = "/api/v1/application/" + TEN + "/masterdata/firm-relations/" + AGG;
    return NovaEventEnvelope.builder()
        .schemaVersion(1)
        .eventName(eventName)
        .tenantId(TEN)
        .aggregateType(
            edge ? FirmRelationSignal.EDGE_AGGREGATE : FirmRelationSignal.FIRM_AGGREGATE)
        .aggregateId(AGG)
        .aggregateVersion(2)
        .aggregateRefId(4711L)
        .occurredAt(Instant.parse("2026-12-04T09:00:00Z"))
        .correlationId(UUID.randomUUID())
        .semantics(NovaEventSemantics.FACT)
        .deliveryMode(NovaEventDeliveryMode.SNAPSHOT_LINK_PREFERRED)
        .links(new NovaEventLinks(link, link))
        .eventId(EVT)
        .build();
  }

  private static ObjectMessage message(final Map<String, String> headers) throws JMSException {
    final ObjectMessage message = mock(ObjectMessage.class);
    stub(message, headers);
    return message;
  }

  private static void stub(final Message message, final Map<String, String> headers)
      throws JMSException {
    when(message.getStringProperty(anyString()))
        .thenAnswer(invocation -> headers.get(invocation.<String>getArgument(0)));
    when(message.getObjectProperty(anyString()))
        .thenAnswer(invocation -> headers.get(invocation.<String>getArgument(0)));
    when(message.propertyExists(anyString()))
        .thenAnswer(invocation -> headers.containsKey(invocation.<String>getArgument(0)));
    when(message.getIntProperty(anyString()))
        .thenAnswer(invocation -> Integer.parseInt(headers.get(invocation.<String>getArgument(0))));
  }
}
