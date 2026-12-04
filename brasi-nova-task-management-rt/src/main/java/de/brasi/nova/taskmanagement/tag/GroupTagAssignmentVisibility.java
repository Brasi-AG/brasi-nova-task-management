package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.repository.GroupTagAssignmentRow;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Anzeige-Filter fuer Verbund-Tag-Zuordnungen (Intake #153, Thema 4): ermittelt je Aufgabe die
 * Tag-UUIDs, die fuer den aktiven Mandanten ausgeblendet werden.
 *
 * <p>Globale Tags kommen in den Zeilen nicht vor und bleiben damit immer sichtbar. Eine
 * Verbund-Zuordnung ist sichtbar, wenn {@link TagVisibilityPolicy#isAssignmentVisible} gilt; der
 * Status des Tags spielt keine Rolle (deaktivierte Tags bleiben an der Aufgabe sichtbar). Fehlt der
 * aktive Mandant, werden alle Verbund-Zuordnungen ausgeblendet (fail-closed). Fehlt die setzende
 * Firma (Altbestand), gilt der Mandant der Aufgabe, also der aktive Mandant.
 */
public final class GroupTagAssignmentVisibility {

  private GroupTagAssignmentVisibility() {}

  /**
   * Ermittelt die auszublendenden Verbund-Tag-UUIDs je Aufgabe.
   *
   * @param rows Verbund-Tag-Zuordnungen ({@code findGroupTagRowsByTaskIds})
   * @param policy Sichtbarkeitsregel; wird nur bei nicht leeren Zeilen gefragt
   * @param viewerFirmId aktiver Mandant, {@code null} wenn unbekannt
   * @return Aufgaben-ID -&gt; auszublendende Tag-UUIDs; leer, wenn nichts auszublenden ist
   */
  public static Map<Long, Set<UUID>> hiddenTagUuidsByTask(
      final List<GroupTagAssignmentRow> rows,
      final TagVisibilityPolicy policy,
      final Long viewerFirmId) {
    if (rows == null || rows.isEmpty()) {
      return Map.of();
    }
    final TagVisibilityPolicy scoped = policy.scoped();
    final Map<Long, Set<UUID>> hidden = new HashMap<>();
    for (final GroupTagAssignmentRow row : rows) {
      if (!isVisible(row, scoped, viewerFirmId)) {
        hidden.computeIfAbsent(row.taskId(), id -> new HashSet<>()).add(row.tagUuid());
      }
    }
    return hidden;
  }

  private static boolean isVisible(
      final GroupTagAssignmentRow row, final TagVisibilityPolicy policy, final Long viewerFirmId) {
    if (viewerFirmId == null || row.ownerTenantId() == null) {
      return false;
    }
    final long settingFirmId =
        row.settingFirmId() != null ? row.settingFirmId() : viewerFirmId.longValue();
    return policy.isAssignmentVisible(row.ownerTenantId(), settingFirmId, viewerFirmId);
  }
}
