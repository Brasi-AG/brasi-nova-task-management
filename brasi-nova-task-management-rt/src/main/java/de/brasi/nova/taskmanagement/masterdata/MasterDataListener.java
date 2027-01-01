package de.brasi.nova.taskmanagement.masterdata;

import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import io.keel.framework.integration.event.consume.NovaEventProfileGuard;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;

/** Empfang ohne Body-Deserialisierung; nur Verarbeitungsfehler fuehren zur erneuten Zustellung. */
@Component
@ConditionalOnProperty(
    prefix = "task-management.master-data-sync",
    name = "enabled",
    havingValue = "true")
public class MasterDataListener {
  private static final Logger log = LoggerFactory.getLogger(MasterDataListener.class);
  private final NovaEventProfileGuard profile;
  private final MasterDataSignalGuard guard;
  private final MasterDataProcessor processor;

  public MasterDataListener(
      final NovaEventProfileGuard profile,
      final MasterDataSignalGuard guard,
      final MasterDataProcessor processor) {
    this.profile = profile;
    this.guard = guard;
    this.processor = processor;
  }

  @JmsListener(
      destination =
          "jms.queue.brasi-nova.${ksf.event.profile}.task-management.companies.CompanyChanged",
      containerFactory = "masterDataListenerFactory")
  public void onCompany(final Message message) {
    handle(message, Kind.FIRM);
  }

  @JmsListener(
      destination =
          "jms.queue.brasi-nova.${ksf.event.profile}.task-management.employees.EmployeeChanged",
      containerFactory = "masterDataListenerFactory")
  public void onEmployee(final Message message) {
    handle(message, Kind.EMPLOYEE);
  }

  private void handle(final Message message, final Kind kind) {
    final Optional<MasterDataSignalGuard.Signal> signal;
    try {
      if (!profile.accepts(message)) {
        return;
      }
      signal = guard.parse(message, kind);
    } catch (final JMSException | RuntimeException failure) {
      log.warn(
          "Stammdaten-Signal mit unlesbaren Headern verworfen; Ausnahmeklassen: {}.",
          MasterDataFailureLog.exceptionTypes(failure));
      return;
    }
    signal.ifPresent(
        value ->
            processor.process(kind, value.tenantRef(), value.sourceRef(), value.deliveryAttempt()));
  }
}
