package de.brasi.nova.taskmanagement.masterdata;

import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.EmployeeSnapshot;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Empfaengt Signale ohne Benutzerkontext; HTTP ist ausdruecklich ausserhalb jeder Transaktion. */
@Service
public class MasterDataProcessor {

  private static final Logger log = LoggerFactory.getLogger(MasterDataProcessor.class);
  private static final int MAX_DELIVERY_ATTEMPTS = 5;
  private final MasterDataClient client;
  private final MasterDataWriter writer;
  private final FirmReadRepository firms;
  private final Clock clock;

  @Autowired
  public MasterDataProcessor(
      final MasterDataClient client,
      final MasterDataWriter writer,
      final FirmReadRepository firms,
      @Value("${app.time.persistence-zone:Europe/Berlin}") final String zone) {
    this(client, writer, firms, Clock.system(ZoneId.of(zone)));
  }

  MasterDataProcessor(
      final MasterDataClient client,
      final MasterDataWriter writer,
      final FirmReadRepository firms,
      final Clock clock) {
    this.client = client;
    this.writer = writer;
    this.firms = firms;
    this.clock = clock;
  }

  /** Nach fuenf Zustellungen Fehler festhalten und die JMS-Session erfolgreich beenden. */
  @Transactional(propagation = Propagation.NEVER)
  public void process(
      final Kind kind, final UUID tenantRef, final UUID sourceRef, final int deliveryAttempt) {
    final MasterDataRequest request = request(kind, tenantRef, sourceRef);
    try {
      refresh(request);
    } catch (final RuntimeException failure) {
      final String code = code(failure);
      log.warn(
          "Stammdaten-Abruf fuer {} in Mandant {} fehlgeschlagen: {}.", sourceRef, tenantRef, code);
      if (deliveryAttempt < MAX_DELIVERY_ATTEMPTS) {
        throw new MasterDataFetchException(code);
      }
      writer.recordFailure(request, code);
    }
  }

  /** Ein Fehler im Nachtlauf bleibt fuer den naechsten Lauf erhalten, ohne Broker-Wiederholung. */
  @Transactional(propagation = Propagation.NEVER)
  public void resync(final Kind kind, final UUID tenantRef, final UUID sourceRef) {
    final MasterDataRequest request = request(kind, tenantRef, sourceRef);
    try {
      refresh(request);
    } catch (final RuntimeException failure) {
      final String code = code(failure);
      writer.recordFailure(request, code);
      log.warn(
          "Stammdaten-Nachtlauf fuer {} in Mandant {} fehlgeschlagen: {}.",
          sourceRef,
          tenantRef,
          code);
    }
  }

  private void refresh(final MasterDataRequest request) {
    if (request.kind() == Kind.FIRM) {
      report(
          request,
          writer.applyFirm(request, client.fetchFirm(request.tenantRef(), request.sourceRef())));
      return;
    }
    final EmployeeSnapshot employee =
        client.fetchEmployee(request.tenantRef(), request.sourceRef());
    final boolean firmMissing =
        TenantContextHolder.runAsSystem(
            () -> firms.findByUuid(request.tenantRef().toString()).isEmpty());
    if (firmMissing && employee.state().entityState() == EntityState.ACTIVE) {
      final MasterDataRequest firmRequest =
          request(Kind.FIRM, request.tenantRef(), request.tenantRef());
      final var snapshot = client.fetchFirm(firmRequest.tenantRef(), firmRequest.sourceRef());
      report(firmRequest, writer.applyFirm(firmRequest, snapshot));
    }
    report(request, writer.applyEmployee(request, employee));
  }

  private static void report(
      final MasterDataRequest request, final MasterDataWriter.Outcome outcome) {
    if (outcome == MasterDataWriter.Outcome.CONFLICT) {
      log.warn(
          "Stammdaten-Konflikt fuer {} in Mandant {}; keine Stammdaten geaendert.",
          request.sourceRef(),
          request.tenantRef());
    }
  }

  private MasterDataRequest request(final Kind kind, final UUID tenantRef, final UUID sourceRef) {
    return new MasterDataRequest(kind, tenantRef, sourceRef, LocalDateTime.now(clock));
  }

  private static String code(final RuntimeException failure) {
    if (failure instanceof MasterDataFetchException) {
      final String code = failure.getMessage();
      if (code != null && code.matches("[A-Z0-9_]{1,255}")) {
        return code;
      }
    }
    log.warn(
        "Unerwarteter Stammdaten-Fehler; Ausnahmeklassen: {}.",
        MasterDataFailureLog.exceptionTypes(failure));
    return "PROCESSING_ERROR";
  }
}
