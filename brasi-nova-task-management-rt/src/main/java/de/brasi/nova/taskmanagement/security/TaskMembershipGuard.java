package de.brasi.nova.taskmanagement.security;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.participant.ForeignParticipation;
import de.brasi.nova.taskmanagement.participant.ForeignParticipationService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

/**
 * Objekt-level Membership-Guard fuer die member-scoped Endpunkte des Task-Managements
 * (Standard-Selfservice). Ersetzt das grobe permission-basierte Gate durch eine Pruefung, ob der
 * Akteur aktives Mitglied ({@code TASK_PARTICIPANT}) der konkreten Aufgabe ist.
 *
 * <p>Eine Query-Quelle: zwei {@code EXISTS}-Praedikate auf {@link TaskParticipantQueryRepository}
 * (ein {@code EXISTS} je Request, kein N+1). Der Mandanten-Schluessel {@code :tenantId} wird vom
 * KSF-{@code NovaQueryTenantValidator} automatisch aus dem {@code TenantContextHolder} gebunden; da
 * Aufgabe und Teilnehmer strikt mandanten-isoliert sind, ist der aktive Kontext-Mandant der
 * Task-Mandant. Der {@code tenant}-Parameter bleibt Teil des Guard-Kontrakts (Nachvollziehbarkeit,
 * Defense-in-Depth), wird aber nicht als Query-Parameter gebunden.
 *
 * <p><b>Fail-closed Tenant-Vertrag (Defense-in-Depth):</b> jede Guard-Methode prueft VOR der Query,
 * dass der uebergebene {@code tenant} mit dem aktuell im {@link TenantContextHolder} gebundenen
 * Mandanten uebereinstimmt. Weicht er ab (oder fehlt der Kontext), wird die Membership NICHT im
 * Kontext-Mandanten ausgewertet: {@code requireRead/WriteMember} werfen {@link
 * EntityNotFoundException} (404, neutral, kein Leak), {@code isWriteMember} liefert {@code false}.
 * So kann ein abweichender {@code tenant}-Wert nie zu einer Membership-Bestaetigung im falschen
 * Mandanten fuehren.
 *
 * <p><b>Fremde Teilnehmer (Intake #153, Thema 5):</b> {@link #resolveForeign} und {@link
 * #isForeignWriteMember} sind der EINZIGE mandantenuebergreifende Zugang dieses Guards. Ein Nutzer
 * im Kontext-Mandanten X erhaelt Zugang zu einer Aufgabe im Mandanten D nur, wenn {@link
 * ForeignParticipationService#check} eine fremde Beteiligung meldet, deren Firma GLEICH dem
 * Kontext-Mandanten X ist (sonst koennte ein Nutzer aus Mandant Y mit der Beteiligung von X
 * zugreifen). Die Pruefung betrachtet nur Zeilen der Firma X ({@code check} mit Firma), damit eine
 * staerkere Beteiligung derselben Person in einer anderen Firma die von X nicht verdraengt. Die
 * Beteiligung muss fuer den Modus reichen ({@link Mode#READ}: aktiv oder beendet; {@link
 * Mode#WRITE}: aktiv und nicht ausgetreten). Die Aufgabe wird dafuer unter {@code runAsSystem}
 * geladen; im Kontext-Mandanten gefundene oder deaktivierte Aufgaben liefern keinen Fremdzugang.
 * Ohne die Fremd-Abhaengigkeiten (alter Konstruktor, fehlende Beans) ist der Fremdpfad
 * abgeschaltet: {@link #resolveForeign} liefert leer, {@link #isForeignWriteMember} {@code false}.
 * Die bestehenden Methoden {@code requireRead/WriteMember} und {@code isWriteMember} bleiben strikt
 * auf den Kontext-Mandanten beschraenkt.
 *
 * <p>Membership-Praedikate (SPEC, verifiziert gegen {@code TaskParticipant} + V1-DDL):
 *
 * <ul>
 *   <li><b>WRITE-Member:</b> aktive PERSON-Zeile mit {@code EXIT_KIND IS NULL}, beide
 *       Tenant-Spalten == Task-Mandant. Darf oeffnen, bedienen (PATCH/Marker/Comment/exit).
 *   <li><b>READ-Member:</b> wie WRITE, aber ausgetretene Mitglieder ({@code EXIT_KIND} gesetzt,
 *       Zeile bleibt {@code ENTITY_STATUS='ACTIVE'}) duerfen weiterhin ihr Archiv-Detail lesen.
 * </ul>
 *
 * <p>Fehlschlag -> {@link EntityNotFoundException} (HTTP 404, neutral; identisch zu Fremd-Tenant/
 * Nicht-gefunden, kein Existenz-Leak).
 */
@Component
public class TaskMembershipGuard {

  /** Modus der Fremdpruefung: Lesen oder Bearbeiten. */
  public enum Mode {
    /** Lesen: aktive oder beendete fremde Beteiligung, auch nach eigenem Austritt. */
    READ,
    /** Bearbeiten: nur laufende fremde Beteiligung ohne eigenen Austritt. */
    WRITE
  }

  private final TaskParticipantQueryRepository participantQueryRepository;
  private final BaseTaskRepository taskRepository;
  private final ForeignParticipationService foreignParticipationService;
  private final FirmReadRepository firmReadRepository;

  /**
   * Konstruktor ohne Fremdpfad (Bestand, Tests und schmale IT-Kontexte): {@link #resolveForeign}
   * liefert immer leer, {@link #isForeignWriteMember} immer {@code false}.
   *
   * @param participantQueryRepository Repository mit den Membership-{@code EXISTS}-Praedikaten
   */
  public TaskMembershipGuard(final TaskParticipantQueryRepository participantQueryRepository) {
    this(participantQueryRepository, null, null, null);
  }

  /**
   * Konstruktor-Injektion mit Fremdpfad (Intake #153, Thema 5). Die drei Fremd-Abhaengigkeiten sind
   * optional: fehlt eine davon im Spring-Kontext (schmale IT-Kontexte), injiziert Spring {@code
   * null} und der Fremdpfad bleibt abgeschaltet.
   *
   * @param participantQueryRepository Repository mit den Membership-{@code EXISTS}-Praedikaten
   * @param taskRepository Aufgaben-Repository (Laden der Aufgabe unter {@code runAsSystem})
   * @param foreignParticipationService Pruefung der fremden Beteiligung
   * @param firmReadRepository UUID des Aufgaben-Mandanten zur internen ID
   */
  @Autowired
  public TaskMembershipGuard(
      final TaskParticipantQueryRepository participantQueryRepository,
      @Nullable final BaseTaskRepository taskRepository,
      @Nullable final ForeignParticipationService foreignParticipationService,
      @Nullable final FirmReadRepository firmReadRepository) {
    this.participantQueryRepository = participantQueryRepository;
    this.taskRepository = taskRepository;
    this.foreignParticipationService = foreignParticipationService;
    this.firmReadRepository = firmReadRepository;
  }

  /**
   * Stellt sicher, dass {@code actorRef} READ-Member der Aufgabe ist (aktive PERSON-Zeile im
   * Task-Mandanten; ausgetretene Mitglieder eingeschlossen). Andernfalls neutrale 404.
   *
   * @param taskId interne Aufgaben-ID
   * @param actorRef UUID des Akteurs (aus dem Security-Context, nie aus Client-Daten)
   * @param tenant Mandanten-Schluessel der Aufgabe (Kontrakt/Defense; Query bindet :tenantId auto)
   * @throws EntityNotFoundException wenn kein READ-Member (HTTP 404)
   */
  public void requireReadMember(final Long taskId, final UUID actorRef, final long tenant) {
    if (!matchesContextTenant(tenant)
        || !participantQueryRepository.existsReadMember(taskId, actorRef)) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }
  }

  /**
   * Stellt sicher, dass {@code actorRef} WRITE-Member der Aufgabe ist (aktive, nicht ausgetretene
   * PERSON-Zeile im Task-Mandanten). Andernfalls neutrale 404.
   *
   * @param taskId interne Aufgaben-ID
   * @param actorRef UUID des Akteurs (aus dem Security-Context, nie aus Client-Daten)
   * @param tenant Mandanten-Schluessel der Aufgabe (Kontrakt/Defense; Query bindet :tenantId auto)
   * @throws EntityNotFoundException wenn kein WRITE-Member (HTTP 404)
   */
  public void requireWriteMember(final Long taskId, final UUID actorRef, final long tenant) {
    if (!matchesContextTenant(tenant)
        || !participantQueryRepository.existsWriteMember(taskId, actorRef)) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }
  }

  /**
   * Prueft (ohne Exception), ob {@code ref} WRITE-Member der Aufgabe ist. Fuer die bedingte
   * Handover-Zielpruefung (Slice 4): ein Handover-Ziel ist nur dann grant-frei zulaessig, wenn es
   * bereits WRITE-Member ist.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref UUID des zu pruefenden Teilnehmers
   * @param tenant Mandanten-Schluessel der Aufgabe (Kontrakt/Defense; Query bindet :tenantId auto)
   * @return {@code true}, wenn {@code ref} aktiver WRITE-Member der Aufgabe ist
   */
  public boolean isWriteMember(final Long taskId, final UUID ref, final long tenant) {
    return matchesContextTenant(tenant)
        && participantQueryRepository.existsWriteMember(taskId, ref);
  }

  /**
   * Loest den Zugang eines fremden Teilnehmers zu einer Aufgabe auf, die im Kontext-Mandanten nicht
   * gefunden wurde (Intake #153, Thema 5). Reihenfolge: Aufgabe unter {@code runAsSystem} laden
   * (fehlt, nicht ACTIVE oder im Kontext-Mandanten -> leer); {@link
   * ForeignParticipationService#check}; fremde Beteiligung mit Firma == {@code contextTenantId} und
   * passend zum {@code mode} verlangen; UUID des Aufgaben-Mandanten unter {@code runAsSystem} lesen
   * (fehlt -> leer). Fail-closed: weicht {@code contextTenantId} vom gebundenen Kontext-Mandanten
   * ab (oder fehlt der Kontext), wird nichts abgefragt.
   *
   * @param taskExternalId UUID der Aufgabe
   * @param contextTenantId interne ID des Kontext-Mandanten (Firma X des Akteurs)
   * @param actorRef UUID des Akteurs (aus dem Security-Context, nie aus Client-Daten)
   * @param mode Lesen oder Bearbeiten
   * @return der fremde Zugang, leer ohne passende fremde Beteiligung
   */
  public Optional<ForeignTaskAccess> resolveForeign(
      final UUID taskExternalId, final long contextTenantId, final UUID actorRef, final Mode mode) {
    if (!foreignPathEnabled()
        || taskExternalId == null
        || actorRef == null
        || mode == null
        || !matchesContextTenant(contextTenantId)) {
      return Optional.empty();
    }
    final Optional<Task> found =
        TenantContextHolder.runAsSystem(() -> taskRepository.findByUuid(taskExternalId.toString()));
    if (found.isEmpty()) {
      return Optional.empty();
    }
    final Task task = found.get();
    final Long taskTenantId = task.getTenantId();
    if (task.getEntityState() != EntityState.ACTIVE
        || task.getId() == null
        || taskTenantId == null
        || taskTenantId == contextTenantId) {
      return Optional.empty();
    }
    final ForeignParticipation participation =
        foreignParticipationService.check(task.getId(), taskTenantId, actorRef, contextTenantId);
    if (!grants(participation, contextTenantId, mode)) {
      return Optional.empty();
    }
    final Optional<UUID> taskTenantUuid =
        TenantContextHolder.runAsSystem(() -> firmReadRepository.findUuidByTenantId(taskTenantId));
    return taskTenantUuid.map(
        uuid -> new ForeignTaskAccess(task, new TenantInfo(uuid, taskTenantId), participation));
  }

  /**
   * Prueft (ohne Exception), ob {@code actorRef} als fremder Teilnehmer bearbeiten darf: Aufgabe
   * liegt nicht im Kontext-Mandanten, die fremde Beteiligung gehoert zur Firma == Kontext-Mandant
   * und ist laufend ohne eigenen Austritt. Fuer Link-Entscheidungen im Kontext X (nicht innerhalb
   * von {@link ForeignTaskAccess#call}, dort ist der Kontext-Mandant D).
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant der Aufgabe ({@code TASK.TENANT_ID})
   * @param actorRef UUID des Akteurs
   * @return {@code true}, wenn der Akteur fremder WRITE-Teilnehmer der Aufgabe ist
   */
  public boolean isForeignWriteMember(
      final long taskId, final long taskTenantId, final UUID actorRef) {
    if (!foreignPathEnabled() || actorRef == null) {
      return false;
    }
    final Optional<Long> contextTenant = TenantContextHolder.getTenant().map(TenantInfo::id);
    if (contextTenant.isEmpty() || contextTenant.get() == taskTenantId) {
      return false;
    }
    final ForeignParticipation participation =
        foreignParticipationService.check(taskId, taskTenantId, actorRef, contextTenant.get());
    return grants(participation, contextTenant.get(), Mode.WRITE);
  }

  private boolean foreignPathEnabled() {
    return taskRepository != null
        && foreignParticipationService != null
        && firmReadRepository != null;
  }

  private static boolean grants(
      final ForeignParticipation participation, final long contextTenantId, final Mode mode) {
    return participation != null
        && participation.isForeign()
        && participation.firmTenantId() != null
        && participation.firmTenantId() == contextTenantId
        && (mode == Mode.READ ? participation.mayRead() : participation.mayWrite());
  }

  /**
   * Prueft fail-closed, ob der uebergebene {@code tenant} mit dem aktuell im {@link
   * TenantContextHolder} gebundenen Mandanten uebereinstimmt. Da die Membership-Query {@code
   * :tenantId} ausschliesslich aus dem Kontext bindet, waere eine Auswertung bei abweichendem
   * {@code tenant} eine Pruefung im FALSCHEN Mandanten. Fehlt der Kontext (kein {@code
   * TenantScoped}), gilt die Pruefung ebenfalls als nicht erfuellt.
   *
   * @param tenant der vom Aufrufer uebergebene Mandanten-Schluessel der Aufgabe
   * @return {@code true}, wenn ein Kontext-Mandant gebunden ist und seine interne Id {@code tenant}
   *     entspricht; sonst {@code false}
   */
  private boolean matchesContextTenant(final long tenant) {
    return TenantContextHolder.getTenant()
        .map(TenantInfo::id)
        .map(contextTenant -> contextTenant == tenant)
        .orElse(false);
  }
}
