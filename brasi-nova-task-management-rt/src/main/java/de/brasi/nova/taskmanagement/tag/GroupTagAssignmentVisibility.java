package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.repository.GroupTagAssignmentRow;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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

  /**
   * Ermittelt die Eigentuemer, deren Tags fuer den aktiven Mandanten sichtbar sind (Archivsuche).
   * Gleiche Regel wie die Anzeige ({@link TagVisibilityPolicy#isAssignmentVisible}, ohne setzende
   * Firma wie bei Altbestand: es gilt der aktive Mandant), damit Suchtreffer und angezeigte
   * Zuordnungen zusammenpassen.
   *
   * <p>Ebene 2 wertet nur den Eigentuemer aus. Sobald die Regel die setzende Firma auswertet (Thema
   * 6), reicht die Eigentuemer-Menge nicht mehr; dann braucht die Archivsuche eine Bedingung zur
   * setzenden Firma.
   *
   * @param ownerIds Eigentuemer der Verbund-Tags ({@code findGroupTagOwnerIds}), darf leer sein
   * @param policy Sichtbarkeitsregel; wird nur bei nicht leerer Menge und bekanntem Mandanten
   *     gefragt
   * @param viewerFirmId aktiver Mandant, {@code null} wenn unbekannt (dann nur globale Tags)
   * @return aufsteigend sortierte Eigentuemer-IDs; enthaelt immer {@link
   *     TagVisibilityPolicy#GLOBAL_OWNER}, ist also nie leer ({@code IN ()} ist auf MSSQL ein
   *     Syntaxfehler)
   */
  public static List<Long> visibleOwnerIds(
      final Collection<Long> ownerIds, final TagVisibilityPolicy policy, final Long viewerFirmId) {
    final List<Long> visible = new ArrayList<>();
    visible.add(TagVisibilityPolicy.GLOBAL_OWNER);
    if (viewerFirmId == null || ownerIds == null || ownerIds.isEmpty()) {
      return visible;
    }
    final TagVisibilityPolicy scoped = policy.scoped();
    for (final Long ownerId : new TreeSet<>(ownerIds)) {
      if (ownerId != null
          && ownerId.longValue() != TagVisibilityPolicy.GLOBAL_OWNER
          && scoped.isAssignmentVisible(ownerId, viewerFirmId, viewerFirmId)) {
        visible.add(ownerId);
      }
    }
    return visible;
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
