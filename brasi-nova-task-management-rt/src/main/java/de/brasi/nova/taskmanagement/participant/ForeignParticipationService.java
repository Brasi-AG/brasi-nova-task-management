package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Pruefung „Nutzer ist fremder Teilnehmer der Aufgabe, aktiv oder beendet“ (Intake #153, Thema 5).
 *
 * <p><b>Schnittstelle fuer Thema 6 ({@code tm-provider-task-tags}):</b> {@link #check} liefert den
 * Stand ({@code ACTIVE}, {@code ENDED}, {@code NONE}) und die Firma der Beteiligung ({@code
 * PARTICIPANT_TENANT_ID}). Thema 6 nimmt diese Firma als setzende Firma fremder Teilnehmer und
 * erlaubt Setzen nur bei {@link ForeignParticipation#mayWrite()}; Lesen bei {@link
 * ForeignParticipation#mayRead()}. Ein Nutzer, der auf der Eigentuemerseite beteiligt ist, bekommt
 * {@code NONE}; seine Firma ist dann der Mandant der Aufgabe.
 *
 * <p>Fremd ist eine aktive PERSON-Zeile der Aufgabe, deren {@code PARTICIPANT_TENANT_ID} vom
 * Mandanten der Aufgabe abweicht. Die Zeilen liegen im Mandanten der Aufgabe (Dienstleister oder
 * Konzernfirma), der Nutzer arbeitet im Mandanten X; deshalb liest {@link
 * TaskParticipantQueryRepository#findForeignPersonRows} unter {@code runAsSystem}, eingegrenzt auf
 * Aufgabe und Nutzer. Ob die Beziehung laeuft (laufende Beziehung: Dienstleister oder gemeinsame
 * oberste Konzernmutter), entscheidet {@link ForeignParticipantPolicy#currentReason} beim Lesen
 * (ohne neues Ereignis wirksam; Konzernaustritt ergibt ENDED). Bei mehreren fremden Beteiligungen
 * desselben Nutzers gewinnt eine bearbeitbare vor einer laufenden und diese vor einer beendeten;
 * sonst die kleinste Firmen-ID. Wer im Kontext einer Firma handelt, ruft die Variante mit {@code
 * firmTenantId} auf: sie betrachtet nur die Zeilen dieser Firma.
 */
@Service
public class ForeignParticipationService {

  private final TaskParticipantQueryRepository participants;
  private final ForeignParticipantPolicy policy;

  /**
   * Konstruktor-Injektion.
   *
   * @param participants Teilnehmer-Repository (fremde Zeilen per {@code @GlobalQuery})
   * @param policy Aufnahme-Regel (austauschbare Gruende)
   */
  public ForeignParticipationService(
      final TaskParticipantQueryRepository participants, final ForeignParticipantPolicy policy) {
    this.participants = participants;
    this.policy = policy;
  }

  /**
   * Prueft, ob {@code userRef} fremder Teilnehmer der Aufgabe ist.
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant der Aufgabe (Eigentuemer, {@code TASK.TENANT_ID})
   * @param userRef UUID des Nutzers (aus dem Security-Kontext, nie aus Client-Daten)
   * @return Stand und Firma der fremden Beteiligung, {@link ForeignParticipation#none()} ohne
   */
  public ForeignParticipation check(
      final long taskId, final long taskTenantId, final UUID userRef) {
    return strongest(taskId, taskTenantId, userRef, null);
  }

  /**
   * Prueft, ob {@code userRef} fremder Teilnehmer der Aufgabe FUER DIE Firma {@code firmTenantId}
   * ist. Es zaehlen nur Zeilen mit {@code PARTICIPANT_TENANT_ID = firmTenantId}; Zeilen derselben
   * Person fuer andere Firmen werden schon vor der Auswahl der staerksten Zeile verworfen. So
   * verdraengt eine staerkere Beteiligung in Firma Y nie die gueltige Beteiligung in Firma X des
   * Kontext-Mandanten. Fuer Aufrufer, die im Kontext einer Firma handeln (Guard,
   * Eigentuemer-Pruefung).
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant der Aufgabe (Eigentuemer, {@code TASK.TENANT_ID})
   * @param userRef UUID des Nutzers (aus dem Security-Kontext, nie aus Client-Daten)
   * @param firmTenantId Firma, deren Beteiligung gemeint ist (Kontext-Mandant des Akteurs)
   * @return Stand und Firma der fremden Beteiligung dieser Firma, {@link
   *     ForeignParticipation#none()} ohne
   */
  public ForeignParticipation check(
      final long taskId, final long taskTenantId, final UUID userRef, final long firmTenantId) {
    return strongest(taskId, taskTenantId, userRef, firmTenantId);
  }

  /**
   * Alle Firmen, in denen {@code userRef} laufendes, nicht ausgetretenes fremdes Mitglied der
   * Aufgabe ist ({@link ForeignParticipation#mayWrite()}), aufsteigend nach Firmen-ID (Intake #153,
   * B3). Dieselbe Zeilenlesung und dieselbe {@link ForeignParticipantPolicy} wie {@link #check};
   * beendete Beziehungen, Austritte und Zeilen mit dem Mandanten der Aufgabe zaehlen nicht. Fuer
   * Zustellungen je (Mandant, UUID) an jede laufende Beteiligung (Erwaehnung, Antwort).
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant der Aufgabe (Eigentuemer, {@code TASK.TENANT_ID})
   * @param userRef UUID des Nutzers
   * @return bearbeitbare Firmen aufsteigend und ohne Duplikate; leer, wenn es keine gibt
   */
  public List<Long> writableFirms(final long taskId, final long taskTenantId, final UUID userRef) {
    Objects.requireNonNull(userRef, "userRef");
    final List<TaskParticipant> rows =
        TenantContextHolder.runAsSystem(() -> participants.findForeignPersonRows(taskId, userRef));
    final SortedSet<Long> firms = new TreeSet<>();
    for (final TaskParticipant row : rows) {
      if (!isForeignRowOfTask(row, taskTenantId)) {
        continue;
      }
      final long firm = row.getParticipantTenantId();
      final Optional<AdmissionReason> reason = policy.currentReason(taskTenantId, firm);
      final ForeignParticipation participation =
          new ForeignParticipation(
              reason.isPresent()
                  ? ForeignParticipationStatus.ACTIVE
                  : ForeignParticipationStatus.ENDED,
              firm,
              reason.orElse(null),
              row.getExitKind() != null);
      if (participation.mayWrite()) {
        firms.add(firm);
      }
    }
    return List.copyOf(firms);
  }

  private ForeignParticipation strongest(
      final long taskId, final long taskTenantId, final UUID userRef, final Long onlyFirm) {
    Objects.requireNonNull(userRef, "userRef");
    final List<TaskParticipant> rows =
        TenantContextHolder.runAsSystem(() -> participants.findForeignPersonRows(taskId, userRef));
    ForeignParticipation best = ForeignParticipation.none();
    for (final TaskParticipant row : rows) {
      if (!isForeignRowOfTask(row, taskTenantId)
          || (onlyFirm != null && row.getParticipantTenantId() != onlyFirm.longValue())) {
        continue;
      }
      final long firm = row.getParticipantTenantId();
      final Optional<AdmissionReason> reason = policy.currentReason(taskTenantId, firm);
      final ForeignParticipationStatus status =
          reason.isPresent() ? ForeignParticipationStatus.ACTIVE : ForeignParticipationStatus.ENDED;
      final ForeignParticipation candidate =
          new ForeignParticipation(status, firm, reason.orElse(null), row.getExitKind() != null);
      if (rank(candidate) > rank(best)
          || (rank(candidate) == rank(best) && firm < best.firmTenantId())) {
        best = candidate;
      }
    }
    return best;
  }

  private static boolean isForeignRowOfTask(final TaskParticipant row, final long taskTenantId) {
    return row.getTenantId() != null
        && row.getTenantId() == taskTenantId
        && row.getParticipantTenantId() != null
        && row.getParticipantTenantId() != taskTenantId;
  }

  private static int rank(final ForeignParticipation p) {
    if (p.mayWrite()) {
      return 3;
    }
    if (p.status() == ForeignParticipationStatus.ACTIVE) {
      return 2;
    }
    return p.isForeign() ? 1 : 0;
  }
}
