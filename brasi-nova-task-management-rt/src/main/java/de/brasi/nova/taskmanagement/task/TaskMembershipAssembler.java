package de.brasi.nova.taskmanagement.task;

import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.enums.ParticipantKind;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.task.model.TaskMembershipModel;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Baut die Beteiligungen je Person und Firma fuer das Detail der Aufgabe (Thema {@code
 * tm-foreign-participant-picker}, Teil B).
 *
 * <p>Die Liste deckt genau die Zeilen ab, aus denen {@code assignees} und {@code participantIds}
 * entstehen, aber je Zeile statt je UUID:
 *
 * <ul>
 *   <li>PERSON-Zeilen ohne Austritt ({@code EXIT_KIND IS NULL}) mit Zustaendigkeit oder
 *       Beteiligung; ausgetretene Zeilen fehlen wie dort.
 *   <li>Zeilen im Mandanten der Aufgabe (D) und fremde Zeilen; fremde Zeilen des Anfragers aus
 *       einer anderen Firma als der seiner Beteiligung zaehlen nur als Zustaendige, als Beteiligte
 *       fehlen sie wie in {@code participantIds}.
 *   <li>Anders als {@code participantIds} bleiben Zustaendige und Ersteller enthalten; die
 *       Zustaendigkeit steht in {@code assignee}.
 * </ul>
 *
 * <p>Die Firmen liest der Assembler in einer Abfrage unter {@code runAsSystem}, weil fremde Firmen
 * in fremden Mandanten liegen. Die UUID von D kommt vom Aufrufer. Sortierung: D zuerst, dann
 * Firmenname (ohne Gross-/Kleinschreibung, fehlende Namen zuletzt), dann Firmen-UUID, dann
 * Personen-UUID.
 */
@Component
public class TaskMembershipAssembler {

  /** Parametergrenze von SQL Server je IN-Liste. */
  private static final int CHUNK_SIZE = 1000;

  private static final Comparator<Entry> ORDER =
      Comparator.comparing((Entry e) -> e.taskTenant() ? 0 : 1)
          .thenComparing(
              e -> e.model().firmName(),
              Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
          .thenComparing(
              e -> e.model().firmId() == null ? null : e.model().firmId().toString(),
              Comparator.nullsLast(Comparator.naturalOrder()))
          .thenComparing(e -> e.model().userRef().toString());

  private final FirmReadRepository firms;

  /**
   * Konstruktor-Injektion.
   *
   * @param firms Lesezugriff auf den Firmenstamm
   */
  public TaskMembershipAssembler(final FirmReadRepository firms) {
    this.firms = firms;
  }

  /**
   * Baut die Beteiligungen der Aufgabe.
   *
   * @param taskTenantRows Zeilen im Mandanten der Aufgabe ({@code PARTICIPANT_TENANT_ID} = D),
   *     auch ausgetretene
   * @param foreignRows fremde Zeilen der Aufgabe, auch ausgetretene
   * @param actorRef UUID des Anfragers
   * @param actorFirmTenantId Firma der Beteiligung des Anfragers im Fremdpfad, sonst {@code null}
   * @param taskTenantId interne ID des Mandanten der Aufgabe (D)
   * @param taskTenantUuid UUID des Mandanten der Aufgabe (D)
   * @return Beteiligungen, stabil sortiert; leer ohne passende Zeilen
   */
  public List<TaskMembershipModel> assemble(
      final List<TaskParticipant> taskTenantRows,
      final List<TaskParticipant> foreignRows,
      final UUID actorRef,
      final Long actorFirmTenantId,
      final long taskTenantId,
      final UUID taskTenantUuid) {
    final List<TaskParticipant> ownRows =
        taskTenantRows.stream().filter(TaskMembershipAssembler::isActiveMembership).toList();
    final List<TaskParticipant> otherRows =
        foreignRows.stream()
            .filter(TaskMembershipAssembler::isActiveMembership)
            .filter(
                p -> p.isAssigneeFlag() || isVisibleParticipant(p, actorRef, actorFirmTenantId))
            .toList();
    if (ownRows.isEmpty() && otherRows.isEmpty()) {
      return List.of();
    }

    final Set<Long> firmIds = new LinkedHashSet<>();
    firmIds.add(taskTenantId);
    otherRows.forEach(p -> firmIds.add(p.getParticipantTenantId()));
    final Map<Long, Firm> firmsById = loadFirms(firmIds);

    final Firm taskFirm = firmsById.get(taskTenantId);
    final String taskFirmName = taskFirm == null ? null : taskFirm.getName();
    final List<Entry> entries = new ArrayList<>();
    for (final TaskParticipant p : ownRows) {
      entries.add(
          new Entry(
              true,
              new TaskMembershipModel(
                  p.getParticipantRef(), taskTenantUuid, taskFirmName, p.isAssigneeFlag())));
    }
    for (final TaskParticipant p : otherRows) {
      final Firm firm = firmsById.get(p.getParticipantTenantId());
      entries.add(
          new Entry(
              false,
              new TaskMembershipModel(
                  p.getParticipantRef(),
                  firm == null ? null : firm.getUuid(),
                  firm == null ? null : firm.getName(),
                  p.isAssigneeFlag())));
    }
    return entries.stream().sorted(ORDER).map(Entry::model).toList();
  }

  /** Aktive PERSON-Zeile ohne Austritt mit Zustaendigkeit oder Beteiligung. */
  private static boolean isActiveMembership(final TaskParticipant p) {
    return p.getParticipantKind() == ParticipantKind.PERSON
        && p.getExitKind() == null
        && (p.isAssigneeFlag() || p.isParticipantFlag());
  }

  /**
   * Regel des Details fuer fremde Beteiligte: Zeilen des Anfragers zaehlen nur aus der Firma seiner
   * Beteiligung (Fremdpfad), im eigenen Pfad gar nicht.
   */
  private static boolean isVisibleParticipant(
      final TaskParticipant p, final UUID actorRef, final Long actorFirmTenantId) {
    return p.isParticipantFlag()
        && (!actorRef.equals(p.getParticipantRef())
            || (actorFirmTenantId != null
                && actorFirmTenantId.equals(p.getParticipantTenantId())));
  }

  /** Liest die Firmen gesammelt unter {@code runAsSystem}, in Bloecken zu hoechstens 1000. */
  private Map<Long, Firm> loadFirms(final Set<Long> firmIds) {
    final List<Long> ids = List.copyOf(firmIds);
    final Map<Long, Firm> result = new HashMap<>();
    for (int from = 0; from < ids.size(); from += CHUNK_SIZE) {
      final List<Long> chunk = ids.subList(from, Math.min(from + CHUNK_SIZE, ids.size()));
      final List<Firm> loaded =
          TenantContextHolder.runAsSystem(() -> firms.findFirmsByIds(List.copyOf(chunk)));
      for (final Firm firm : loaded) {
        result.put(firm.getId(), firm);
      }
    }
    return result;
  }

  /** Eintrag mit Sortiermerkmal, ob die Zeile im Mandanten der Aufgabe liegt. */
  private record Entry(boolean taskTenant, TaskMembershipModel model) {}
}
