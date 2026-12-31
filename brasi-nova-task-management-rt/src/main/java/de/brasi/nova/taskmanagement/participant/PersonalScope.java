package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.inbox.InboxSignalService;
import de.brasi.nova.taskmanagement.notification.NotificationService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Fuehrt persoenliche Schreibungen im Mandanten der Person aus (Intake #153, Thema 5 Teil 2).
 *
 * <p>Leitregel: persoenliche Zeilen einer Person der Firma X liegen in X - {@code TASK_USER_STATE}
 * ({@code TENANT_ID = USER_TENANT_ID = X}), {@code TASK_NOTIFICATION}, {@code
 * TASK_INBOX_GENERATION} und das Inbox-Signal. Das gilt auch, wenn die Aufgabe im Mandanten D eines
 * Dienstleisters liegt und die Transaktion im Kontext D laeuft.
 *
 * <p>{@link #inTenantOf} wechselt dafuer nur den Mandanten-Kontext ({@link
 * TenantContextHolder#runWithTenant}), nicht Datasource oder Transaktion: die Schreibungen in X
 * gehoeren zur laufenden Transaktion und werden bei einem Rollback mit verworfen. Ist der
 * Kontext-Mandant bereits der der Person, laeuft der Rumpf ohne Wechsel und ohne Firmenlesung.
 *
 * <p>{@link UserStateService}, {@link InboxGenerationService} und {@link NotificationService}
 * bleiben unveraendert; sie werden hier nur unter dem passenden Mandanten aufgerufen.
 */
@Service
public class PersonalScope {

  private static final Logger log = LoggerFactory.getLogger(PersonalScope.class);

  private final FirmReadRepository firmReadRepository;
  private final InboxGenerationService inboxGenerationService;
  private final InboxSignalService inboxSignalService;
  private final NotificationService notificationService;

  /** Konstruktor-Injektion aller Abhaengigkeiten. */
  public PersonalScope(
      final FirmReadRepository firmReadRepository,
      final InboxGenerationService inboxGenerationService,
      final InboxSignalService inboxSignalService,
      final NotificationService notificationService) {
    this.firmReadRepository = firmReadRepository;
    this.inboxGenerationService = inboxGenerationService;
    this.inboxSignalService = inboxSignalService;
    this.notificationService = notificationService;
  }

  /**
   * Fuehrt {@code work} im Mandanten der Person aus. Ist dieser bereits der Kontext-Mandant, laeuft
   * der Rumpf direkt. Sonst wird die UUID des Mandanten unter {@code runAsSystem} gelesen (wie in
   * {@code TaskMembershipGuard#resolveForeign}) und der Rumpf unter {@link
   * TenantContextHolder#runWithTenant} ausgefuehrt; danach ist der vorige Kontext
   * wiederhergestellt, auch bei einer Exception. Die Aufloesung umfasst jeden Firmenstatus, damit
   * eine spaetere Deaktivierung bestehende Aufgaben nicht blockiert.
   *
   * @param personTenantId interne ID des Mandanten der Person ({@code PROD_FIRMA.ID})
   * @param work Rumpf
   * @param <T> Ergebnistyp
   * @return Ergebnis des Rumpfs
   * @throws IllegalStateException wenn die Firma unbekannt ist
   */
  public <T> T inTenantOf(final long personTenantId, final Supplier<T> work) {
    Objects.requireNonNull(work, "work");
    final boolean own =
        TenantContextHolder.getTenant()
            .map(TenantInfo::id)
            .filter(id -> id == personTenantId)
            .isPresent();
    if (own) {
      return work.get();
    }
    final UUID tenantUuid =
        TenantContextHolder.runAsSystem(
                () -> firmReadRepository.findUuidByTenantIdAnyStatus(personTenantId))
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "PersonalScope: Mandant "
                            + personTenantId
                            + " unbekannt; persoenliche Schreibung abgebrochen."));
    log.debug("PersonalScope.inTenantOf: persoenliche Schreibung im Mandanten {}.", tenantUuid);
    return TenantContextHolder.runWithTenant(new TenantInfo(tenantUuid, personTenantId), work);
  }

  /**
   * Fuehrt {@code work} im Mandanten der Person aus; Variante ohne Ergebnis von {@link
   * #inTenantOf(long, Supplier)}.
   *
   * @param personTenantId interne ID des Mandanten der Person ({@code PROD_FIRMA.ID})
   * @param work Rumpf ohne Ergebnis
   * @throws IllegalStateException wenn die Firma unbekannt ist
   */
  public void inTenantOf(final long personTenantId, final Runnable work) {
    Objects.requireNonNull(work, "work");
    inTenantOf(
        personTenantId,
        () -> {
          work.run();
          return null;
        });
  }

  /**
   * Nimmt den Akteur unter dem Schluessel seines eigenen Mandanten in die Leser-Map auf. Leser sind
   * Personen je (Mandant, UUID): ein fremder Akteur aus Firma X steht als (X, UUID) in der Map,
   * nicht als (D, UUID) im Mandanten D der Aufgabe. Hat dieselbe UUID in D einen eigenen State, ist
   * das ein anderer Leser; er bleibt in der Map und behaelt Bump und Signal. Die Methode entfernt
   * nie einen Leser, sie ergaenzt nur den Akteur an seinem eigenen Schluessel (Intake #153, Thema 5
   * Teil 2).
   *
   * @param readers Leser je Mandant (veraenderlich), wird um den Akteur ergaenzt
   * @param taskTenantId Mandant D der Aufgabe
   * @param foreignActorFirm Firma X eines fremden Akteurs, {@code null} beim eigenen Akteur
   * @param actorRef UUID des Akteurs
   */
  public static void addActorReader(
      final Map<Long, java.util.Set<UUID>> readers,
      final long taskTenantId,
      final Long foreignActorFirm,
      final UUID actorRef) {
    final long actorTenantId = foreignActorFirm != null ? foreignActorFirm : taskTenantId;
    readers.computeIfAbsent(actorTenantId, t -> new java.util.HashSet<>()).add(actorRef);
  }

  /**
   * Bumpt die Inbox-Generation aller Leser ueber alle Mandanten und reiht je Mandant das
   * Inbox-Signal fuer nach dem Commit ein. Ersetzt das Paar {@link
   * InboxGenerationService#bumpSorted} + {@link InboxSignalService#invalidate} der Schreibpfade,
   * sobald Leser aus mehreren Mandanten betroffen sein koennen.
   *
   * <p><b>Lock-Reihenfolge (Deadlock-Argument):</b> {@code TASK_INBOX_GENERATION} ist unique {@code
   * (TENANT_ID, USER_REF)}. Gebumpt wird in EINER totalen Ordnung: Mandant aufsteigend (interne
   * ID), darin nach UUID wie bisher in {@link InboxGenerationService#bumpSorted}; je Mandant laeuft
   * der Bump unter {@link #inTenantOf}. Weil alle Generation-Sperren in derselben globalen Ordnung
   * und erst nach allen uebrigen Sperren der Transaktion genommen werden (Aufrufer speichern TASK,
   * Teilnehmer und State vorher), entsteht kein Zyklus unter Generation-Zeilen, und keine
   * Transaktion wartet nach einer Generation-Sperre noch auf Teilnehmer, State oder TASK.
   *
   * <p>Regel fuer Aufrufer: hoechstens EIN Aufruf je Transaktion mit der vollstaendigen Leser-Map
   * (eigene und fremde Mandanten zusammen); zwei Aufrufe in einer Transaktion brechen die Ordnung.
   * Die Signale entstehen erst nach allen Bumps, je Mandant ein {@code invalidate}; versendet
   * werden sie nach dem Commit ohne Sperre (siehe {@link InboxSignalService}).
   *
   * @param readersByTenant Leser je Mandant der Person; leere oder {@code null}-Mengen werden
   *     uebersprungen, doppelte Refs einmal gebumpt. {@code null}-Schluessel oder -Refs sind nicht
   *     zulaessig.
   * @throws IllegalStateException wenn ein Mandant unbekannt ist
   */
  public void bumpAndSignal(final Map<Long, ? extends Collection<UUID>> readersByTenant) {
    if (readersByTenant == null || readersByTenant.isEmpty()) {
      return;
    }
    final TreeMap<Long, List<UUID>> ordered = new TreeMap<>();
    readersByTenant.forEach(
        (tenantId, refs) -> {
          Objects.requireNonNull(tenantId, "tenantId");
          if (refs != null && !refs.isEmpty()) {
            ordered.put(tenantId, List.copyOf(new TreeSet<>(refs)));
          }
        });
    ordered.forEach(
        (tenantId, refs) ->
            inTenantOf(tenantId, () -> inboxGenerationService.bumpSorted(tenantId, refs)));
    ordered.forEach(inboxSignalService::invalidate);
  }

  /**
   * Erzeugt eine Benachrichtigung im Mandanten des Empfaengers ({@link NotificationService#emit}
   * unter {@link #inTenantOf}); {@code TENANT_ID} und Push tragen damit den Mandanten des
   * Empfaengers.
   *
   * @param recipientTenantId interne ID des Mandanten des Empfaengers
   * @param recipientRef UUID des Empfaengers (PROD_BENUTZER.EXTERNALID), nie null
   * @param taskId optionale interne Task-ID (null = System-Benachrichtigung)
   * @param typeCode Benachrichtigungstyp-CODE, nie null
   * @param severityCode Schweregrad-CODE, nullable
   * @param text Anzeigetext, nie null
   * @param preview optionale Vorschau (z. B. Aufgabentitel)
   * @param actorRef optionale UUID des Akteurs
   * @return externe UUID der persistierten Benachrichtigung
   * @throws IllegalStateException wenn der Mandant unbekannt ist
   */
  public UUID emit(
      final long recipientTenantId,
      final UUID recipientRef,
      final Long taskId,
      final String typeCode,
      final String severityCode,
      final String text,
      final String preview,
      final UUID actorRef) {
    return inTenantOf(
        recipientTenantId,
        () ->
            notificationService.emit(
                recipientRef, taskId, typeCode, severityCode, text, preview, actorRef));
  }

  /**
   * Erzeugt eine Benachrichtigung im Mandanten des Empfaengers; Variante mit {@link Recipient} von
   * {@link #emit(long, UUID, Long, String, String, String, String, UUID)}.
   *
   * @param recipient Empfaenger mit Mandant, nie null
   * @param taskId optionale interne Task-ID (null = System-Benachrichtigung)
   * @param typeCode Benachrichtigungstyp-CODE, nie null
   * @param severityCode Schweregrad-CODE, nullable
   * @param text Anzeigetext, nie null
   * @param preview optionale Vorschau (z. B. Aufgabentitel)
   * @param actorRef optionale UUID des Akteurs
   * @return externe UUID der persistierten Benachrichtigung
   * @throws IllegalStateException wenn der Mandant unbekannt oder nicht aktiv ist
   */
  public UUID emit(
      final Recipient recipient,
      final Long taskId,
      final String typeCode,
      final String severityCode,
      final String text,
      final String preview,
      final UUID actorRef) {
    Objects.requireNonNull(recipient, "recipient");
    return emit(
        recipient.tenantId(),
        recipient.ref(),
        taskId,
        typeCode,
        severityCode,
        text,
        preview,
        actorRef);
  }
}
