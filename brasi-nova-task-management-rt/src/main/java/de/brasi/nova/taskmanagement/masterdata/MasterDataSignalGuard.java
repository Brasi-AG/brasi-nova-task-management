package de.brasi.nova.taskmanagement.masterdata;

import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import io.keel.framework.integration.event.publish.NovaEventHeaders;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Prueft ausschliesslich JMS-Header; ungueltige Rohwerte erscheinen nie im Log. */
@Component
public class MasterDataSignalGuard {
  private static final Logger log = LoggerFactory.getLogger(MasterDataSignalGuard.class);

  public record Signal(UUID tenantRef, UUID sourceRef, int deliveryAttempt) {}

  public Optional<Signal> parse(final Message message, final Kind kind) throws JMSException {
    final UUID event = uuid(message.getStringProperty(NovaEventHeaders.EVENT_ID));
    final UUID tenant = uuid(message.getStringProperty(NovaEventHeaders.TENANT_ID));
    final UUID source = uuid(message.getStringProperty(NovaEventHeaders.AGGREGATE_ID));
    final String eventName = kind == Kind.FIRM ? "CompanyChanged" : "EmployeeChanged";
    final String aggregateType = kind == Kind.FIRM ? "Firm" : "Employee";
    if (event == null
        || tenant == null
        || source == null
        || !eventName.equals(message.getStringProperty(NovaEventHeaders.EVENT_NAME))
        || !aggregateType.equals(message.getStringProperty(NovaEventHeaders.AGGREGATE_TYPE))
        || !"FACT".equals(message.getStringProperty(NovaEventHeaders.SEMANTICS))) {
      log.warn(
          "Ungueltiges Stammdaten-Signal verworfen (Ereignis={}, Mandant={}, Objekt={}).",
          event,
          tenant,
          source);
      return Optional.empty();
    }
    int attempt = 1;
    try {
      if (message.propertyExists("JMSXDeliveryCount")) {
        attempt = Math.max(1, message.getIntProperty("JMSXDeliveryCount"));
      }
    } catch (final JMSException | RuntimeException ignored) {
      // Ohne lesbare Zustellzahl gilt der erste Versuch.
    }
    return Optional.of(new Signal(tenant, source, attempt));
  }

  private static UUID uuid(final String text) {
    if (text == null) {
      return null;
    }
    try {
      final UUID parsed = UUID.fromString(text);
      return parsed.toString().equalsIgnoreCase(text) ? parsed : null;
    } catch (final IllegalArgumentException ignored) {
      return null;
    }
  }
}
