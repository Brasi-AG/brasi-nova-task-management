package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.Task;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/**
 * Hand-geschriebenes Repository fuer mandanten-scoped Keyset-Paginierungsabfragen auf TASK.
 * Ergaenzt {@link BaseTaskRepository} um benutzer-scoped Inbox-/Archiv-Queries (arch-v2 §2.1,
 * arch-v3 §3.1).
 *
 * <p><b>Voller Unique-Schluessel (Intake #170):</b> Jede Unterabfrage auf {@code TASK_USER_STATE}
 * bindet {@code USER_TENANT_ID = :tenantId} am jeweiligen Alias ({@code s}, {@code s2}). Nur so
 * nutzt die Lesung den Unique-Index (TASK_ID, USER_TENANT_ID, USER_REF) vollstaendig und
 * ueberstreicht nicht die State-Zeilen anderer Personen der Aufgabe. Wer eine Unterabfrage
 * ergaenzt, schreibt das Konjunkt in {@code value} und in {@code mssql}.
 *
 * <p>Alle Queries sind benutzer-scoped. Inbox-/Archiv-done-Queries verlangen einen aktiven {@code
 * TASK_USER_STATE} (UNSUBSCRIBED_AT IS NULL). Die Archiv-left-Query ist das Gegenstueck: sie
 * liefert Tasks, die der Benutzer verlassen hat - entweder ueber {@code TASK_USER_STATE.
 * UNSUBSCRIBED_AT} (persoenliches Abmelden) ODER ueber {@code TASK_PARTICIPANT.EXIT_KIND}
 * (Teilnehmer-Austritt, z.B. HANDOVER). EXIT_KIND liegt auf TASK_PARTICIPANT, nicht auf
 * TASK_USER_STATE; beide Dimensionen muessen in der Query (nicht service-seitig) OR-verknuepft
 * werden, sonst ist die Keyset-/TOP-Paginierung unvollstaendig.
 *
 * <p><b>Entity-Status-Filter (Pflicht):</b> Alle Reads filtern {@code ENTITY_STATUS = 'ACTIVE'}
 * sowohl auf dem TASK-Row als auch in den {@code EXISTS}-Membership-Subqueries ({@code
 * TASK_USER_STATE}/{@code TASK_PARTICIPANT}). Sonst liefern/zaehlen Archiv- und Snapshot-Reads
 * logisch geloeschte (deaktivierte) Aufgaben bzw. Mitgliedschaften (modulweite Konvention,
 * konsistent mit den Notification-Queries).
 *
 * <p><b>Membership-Konjunkt (Pflicht, Slice 6 / SPEC Auflage 5):</b> Jede requester-scoped Sicht
 * und jeder Zaehler setzt als REQUIRED-Konjunkt die Existenz einer passenden {@code
 * TASK_PARTICIPANT}-Zeile ({@code PARTICIPANT_KIND = 'PERSON'}, {@code ENTITY_STATUS = 'ACTIVE'},
 * beide Tenant-Spalten = Request-Mandant) voraus. Ohne diese harte Vorbedingung wuerde eine
 * verwaiste {@code TASK_USER_STATE}-Zeile (Orphan-State ohne passende Participant-Row) ueber die
 * reinen State-Zweige faelschlich gelistet/gezaehlt (Residual-Leak, der dem Detail-Guard
 * widerspricht). Die aktive Seite verlangt WRITE-Member ({@code EXIT_KIND IS NULL}), die sechs
 * Archiv-Queries verlangen READ-Member ({@code EXIT_KIND} egal -> ausgetretener Nutzer liest sein
 * Archiv). Der Konjunkt UMSCHLIESST die bestehenden Status-/State-OR-Zweige: diese bestimmen die
 * Sicht-Kategorie (done/left/all), die Membership-{@code EXISTS} wird zur harten Vorbedingung jedes
 * Treffers/jeder gezaehlten Zeile. {@code EXISTS} nutzt den TASK_ID-praefixierten Unique-Index aus
 * {@code V3__participant_unique_and_audit_indexes.sql}.
 *
 * <p>Status-Filter laufen ueber aufgeloeste {@code Long}-IDs ({@code :openStatusId}, {@code
 * :doneId}, {@code :cancelledId}), die der aufrufende Service einmalig via {@link
 * de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver} aufloest. Das sind KEINE
 * tenantId-Parameter — der {@code NovaQueryTenantValidator} bleibt erfuellt; {@code :tenantId} wird
 * weiterhin automatisch gebunden.
 *
 * <p><b>Startup-Falle:</b> Kein Parameter darf {@code tenantId} heissen (KSF {@code
 * NovaQueryTenantValidator} bricht sonst den Context-Start ab). Alle Status-Ids sind bewusst anders
 * benannt.
 */
public interface TaskKeysetQueryRepository extends BaseTaskRepository {

  // ---- Inbox: aktive Tasks (TASK_STATUS_ID = openStatusId) --------------------------------

  /**
   * Liefert eine Keyset-Seite aktiver Tasks fuer den angegebenen Benutzer. Filtert auf {@code
   * TASK_STATUS_ID = :openStatusId} (aufgeloeste Id, kein String-Literal). Keyset: {@code
   * LAST_ACTIVITY_AT DESC, EXTERNALID DESC} mit {@code <= :asOf} Wasserzeichen.
   *
   * @param userRef UUID des Benutzers (aus {@code UserAccessor}, nie aus Clientdaten)
   * @param openStatusId aufgeloeste ID fuer "OPEN" (via {@link
   *     de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver})
   * @param asOf Wasserzeichen (Snapshot-Zeitpunkt, inklusiv)
   * @param lastActivityAt Keyset-Cursor: letzte LAST_ACTIVITY_AT (exklusive Tie-Break-Grenze)
   * @param externalId Keyset-Cursor: letzte EXTERNALID (Tie-Break)
   * @param limit maximale Anzahl zurueckgegebener Tasks (fuer hasMore: limit+1 uebergeben)
   * @return Liste der Tasks, sortiert nach {@code LAST_ACTIVITY_AT DESC, EXTERNALID DESC}
   */
  @NovaQuery(
      value =
          "SELECT TOP (:limit) t.* FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.TASK_STATUS_ID = :openStatusId"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_USER_STATE s"
              + "   WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "   AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "   AND s.ENTITY_STATUS = 'ACTIVE'"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT p"
              + "   WHERE p.TASK_ID = t.ID AND p.PARTICIPANT_REF = :userRef"
              + "   AND p.PARTICIPANT_KIND = 'PERSON' AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   AND p.EXIT_KIND IS NULL"
              + "   AND p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC",
      mssql =
          "SELECT TOP (:limit) t.* FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.TASK_STATUS_ID = :openStatusId"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "   WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "   AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "   AND s.ENTITY_STATUS = 'ACTIVE'"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "   WHERE p.TASK_ID = t.ID AND p.PARTICIPANT_REF = :userRef"
              + "   AND p.PARTICIPANT_KIND = 'PERSON' AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   AND p.EXIT_KIND IS NULL"
              + "   AND p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC")
  List<Task> findActivePage(
      UUID userRef,
      Long openStatusId,
      LocalDateTime asOf,
      LocalDateTime lastActivityAt,
      UUID externalId,
      int limit);

  // ---- Due-Reminder-Scheduler: faellige OPEN-Tasks (mandantenuebergreifend) ----------------

  /**
   * Liefert alle aktiven OPEN-Aufgaben mit {@code DUE_DATE} am angegebenen Tag ueber ALLE Mandanten
   * (Kandidatensuche des Due-Reminder-Schedulers, arch-v2 §5).
   *
   * <p>Bewusst mandantenuebergreifend ({@link GlobalQuery}) und daher OHNE {@code :tenantId}; darf
   * nur im System-Scope ({@code TenantContextHolder.runAsSystem(...)}) laufen. Der aufrufende
   * {@code DueReminderWorker} setzt pro Treffer anschliessend {@code runWithTenant(tenantOf(row))},
   * bevor er Empfaenger aufloest und emittiert.
   *
   * @param today Faelligkeitstag (vom Worker in der Persistenz-Zone bestimmt)
   * @param openStatusId aufgeloeste Id des Status {@code OPEN}
   * @return faellige, offene, aktive Aufgaben (mandantenuebergreifend)
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK"
              + " WHERE DUE_DATE = :today"
              + " AND TASK_STATUS_ID = :openStatusId"
              + " AND ENTITY_STATUS = 'ACTIVE'",
      mssql =
          "SELECT * FROM [dbo].[TASK]"
              + " WHERE DUE_DATE = :today"
              + " AND TASK_STATUS_ID = :openStatusId"
              + " AND ENTITY_STATUS = 'ACTIVE'")
  @GlobalQuery(
      reason =
          "Due-Reminder-Scheduler sucht faellige OPEN-Aufgaben mandantenuebergreifend;"
              + " pro Treffer wird anschliessend runWithTenant gesetzt.")
  List<Task> findDueOpenTasks(LocalDate today, Long openStatusId);

  // ---- Archiv: erledigte Tasks (done/cancelled) ------------------------------------------

  /**
   * Liefert eine Keyset-Seite archivierter Tasks (DONE oder CANCELLED) fuer den Benutzer. Filtert
   * auf {@code TASK_STATUS_ID IN (:doneId, :cancelledId)} (aufgeloeste Ids). Keyset: {@code
   * LAST_ACTIVITY_AT DESC, EXTERNALID DESC} mit {@code <= :asOf} Wasserzeichen.
   *
   * @param userRef UUID des Benutzers
   * @param doneId aufgeloeste ID fuer "DONE"
   * @param cancelledId aufgeloeste ID fuer "CANCELLED"
   * @param asOf Wasserzeichen (Snapshot-Zeitpunkt, inklusiv)
   * @param lastActivityAt Keyset-Cursor
   * @param externalId Keyset-Cursor Tie-Break
   * @param limit maximale Anzahl
   * @return Liste der Tasks
   */
  @NovaQuery(
      value =
          "SELECT TOP (:limit) t.* FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_USER_STATE s"
              + "   WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "   AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "   AND s.ENTITY_STATUS = 'ACTIVE'"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT p"
              + "   WHERE p.TASK_ID = t.ID AND p.PARTICIPANT_REF = :userRef"
              + "   AND p.PARTICIPANT_KIND = 'PERSON' AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   AND p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC",
      mssql =
          "SELECT TOP (:limit) t.* FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "   WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "   AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "   AND s.ENTITY_STATUS = 'ACTIVE'"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "   WHERE p.TASK_ID = t.ID AND p.PARTICIPANT_REF = :userRef"
              + "   AND p.PARTICIPANT_KIND = 'PERSON' AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   AND p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC")
  List<Task> findArchiveDonePage(
      UUID userRef,
      Long doneId,
      Long cancelledId,
      LocalDateTime asOf,
      LocalDateTime lastActivityAt,
      UUID externalId,
      int limit);

  // ---- Archiv: verlassene Tasks (UNSUBSCRIBED_AT/EXIT_KIND, statusunabhaengig) -----------

  /**
   * Liefert eine Keyset-Seite verlassener Tasks fuer den Benutzer (statusunabhaengig). "Verlassen"
   * = {@code TASK_USER_STATE.UNSUBSCRIBED_AT IS NOT NULL} (persoenliches Abmelden) ODER {@code
   * TASK_PARTICIPANT.EXIT_KIND IS NOT NULL} fuer {@code PARTICIPANT_REF = :userRef}
   * (Teilnehmer-Austritt, z.B. HANDOVER) - arch-v2 §2.1. Beide Alternativen sind in der Query
   * OR-verknuepft (nicht service-seitig), damit die Keyset-/TOP-Paginierung vollstaendig bleibt.
   * Keyset: {@code LAST_ACTIVITY_AT DESC, EXTERNALID DESC}.
   *
   * @param userRef UUID des Benutzers
   * @param asOf Wasserzeichen (Snapshot-Zeitpunkt, inklusiv)
   * @param lastActivityAt Keyset-Cursor
   * @param externalId Keyset-Cursor Tie-Break
   * @param limit maximale Anzahl
   * @return Liste der Tasks
   */
  @NovaQuery(
      value =
          "SELECT TOP (:limit) t.* FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   EXISTS ("
              + "     SELECT 1 FROM TASK_USER_STATE s"
              + "     WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "     AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND s.UNSUBSCRIBED_AT IS NOT NULL AND s.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s.ENTITY_STATUS = 'ACTIVE'"
              + "   )"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_PARTICIPANT p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   )"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC",
      mssql =
          "SELECT TOP (:limit) t.* FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "     WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "     AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND s.UNSUBSCRIBED_AT IS NOT NULL AND s.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s.ENTITY_STATUS = 'ACTIVE'"
              + "   )"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   )"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC")
  List<Task> findArchiveLeftPage(
      UUID userRef, LocalDateTime asOf, LocalDateTime lastActivityAt, UUID externalId, int limit);

  // ---- Archiv: Vereinigung erledigt ODER verlassen ("all") -------------------------------

  /**
   * Liefert eine Keyset-Seite der Vereinigung aus erledigt ODER verlassen fuer den Benutzer
   * (Archiv-Filter {@code all}, arch-v2 §2.1). "all" ist exakt die Vereinigung von {@link
   * #findArchiveDonePage} (DONE/CANCELLED mit aktivem {@code TASK_USER_STATE}) und {@link
   * #findArchiveLeftPage} ({@code UNSUBSCRIBED_AT} ODER {@code EXIT_KIND}), in EINER Query
   * OR-verknuepft, damit die Keyset-/TOP-Paginierung vollstaendig bleibt (nicht service-seitig
   * zusammengefuehrt). Ein Task, der zugleich erledigt und verlassen ist, wird durch das einzelne
   * {@code EXISTS}-Praedikat genau einmal gezaehlt (keine Doppelung). Keyset: {@code
   * LAST_ACTIVITY_AT DESC, EXTERNALID DESC} mit {@code <= :asOf}.
   *
   * @param userRef UUID des Benutzers
   * @param doneId aufgeloeste ID fuer "DONE"
   * @param cancelledId aufgeloeste ID fuer "CANCELLED"
   * @param asOf Wasserzeichen (Snapshot-Zeitpunkt, inklusiv)
   * @param lastActivityAt Keyset-Cursor
   * @param externalId Keyset-Cursor Tie-Break
   * @param limit maximale Anzahl
   * @return Liste der Tasks
   */
  @NovaQuery(
      value =
          "SELECT TOP (:limit) t.* FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   (t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + "     AND EXISTS ("
              + "       SELECT 1 FROM TASK_USER_STATE s"
              + "       WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "       AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "       AND s.ENTITY_STATUS = 'ACTIVE'))"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_USER_STATE s2"
              + "     WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
              + "     AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s2.ENTITY_STATUS = 'ACTIVE')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_PARTICIPANT p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE')"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC",
      mssql =
          "SELECT TOP (:limit) t.* FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   (t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + "     AND EXISTS ("
              + "       SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "       WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "       AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "       AND s.ENTITY_STATUS = 'ACTIVE'))"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_USER_STATE] s2"
              + "     WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
              + "     AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s2.ENTITY_STATUS = 'ACTIVE')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE')"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC")
  List<Task> findArchiveAllPage(
      UUID userRef,
      Long doneId,
      Long cancelledId,
      LocalDateTime asOf,
      LocalDateTime lastActivityAt,
      UUID externalId,
      int limit);

  // ---- Archiv: Stichwortsuche (Intake #149) ----------------------------------------------

  /**
   * Liefert eine Keyset-Seite archivierter Tasks des Benutzers, die das Suchmuster treffen ({@code
   * GET /api/v1/tasks/archive/search}, Intake #149).
   *
   * <p><b>Sichtbarkeit:</b> exakt die Archiv-Praedikate von {@link #findArchiveDonePage} (Zweig
   * {@code :includeDone = 1}) und {@link #findArchiveLeftPage} (Zweig {@code :includeLeft = 1}),
   * OR-verknuepft in EINER Query; beide Schalter = 1 ergibt genau {@link #findArchiveAllPage}. Die
   * READ-Mitgliedschaft ({@code pm}) bleibt hartes Konjunkt (kein verwaister State).
   *
   * <p><b>Suche:</b> zusaetzliches Konjunkt, ein Treffer genuegt (OR): Titel, Beschreibung,
   * Bezeichnung eines aktiv zugeordneten Tags (unabhaengig vom Katalog-Status des Tags, wie die
   * Anreicherung {@code tagIds}; globale Tags und Verbund-Tags, deren Eigentuemer fuer den aktiven
   * Mandanten sichtbar ist, siehe {@code visibleTagOwnerIds}; die Sichtbarkeit ist graphbasiert und
   * wird vom Service ermittelt, nicht in SQL) oder {@code VOLLER_NAME} eines aktiven
   * PERSON-Teilnehmers des
   * Mandanten (Ersteller unabhaengig vom Austritt, Zugewiesene/Beteiligte nur ohne Austritt - wie
   * {@code createdById}/{@code assigneeIds}/{@code participantIds} der Anreicherung). Tags und
   * Teilnehmer laufen ueber {@code EXISTS}, damit jede Aufgabe hoechstens einmal erscheint und
   * {@code TOP}/Keyset vollstaendige Seiten liefern (keine Nachfilterung im Service). Vergleich
   * case-insensitiv ueber {@code LOWER(...)} gegen das klein geschriebene, mit {@code !} escapte
   * Muster ({@code ESCAPE '!'}).
   *
   * <p><b>Konsistenzgrenze (bewusst):</b> Titel und Beschreibung sind an das Wasserzeichen
   * gebunden: jede Aenderung per Patch setzt {@code LAST_ACTIVITY_AT} neu (faellt aus {@code <=
   * :asOf}) und erhoeht die Generation aller Leser (Folgeseite 410). Tag-Bezeichnungen ({@code
   * TASK_TAG}) und Personennamen ({@code PROD_BENUTZER}) werden dagegen im Live-Stand verglichen;
   * eine Umbenennung zwischen zwei Seiten erhoeht keine Generation und kann einen Treffer
   * verschieben oder auslassen (kein 410, keine Dublette, weil das Keyset die Position festhaelt).
   * Zuordnungsaenderungen von Tags und Teilnehmern laufen ueber Mutationen, die die Generation
   * aller Leser der Aufgabe erhoehen, also der aktiven Leser und der ausgetretenen Archivleser
   * (Patch, Kommentar, {@code PUT /assignees}, {@code POST /participants}, Entfernen und exit;
   * Intake #145 und #166), und sind damit gebunden: ein alter Such-Cursor jedes dieser Leser
   * liefert danach 410.
   *
   * @param userRef UUID des Benutzers
   * @param doneId aufgeloeste ID fuer "DONE"
   * @param cancelledId aufgeloeste ID fuer "CANCELLED"
   * @param includeDone 1 = Zweig "erledigt" aktiv, sonst 0
   * @param includeLeft 1 = Zweig "verlassen" aktiv, sonst 0
   * @param pattern LIKE-Muster (klein, escaped, mit {@code %} aussen)
   * @param visibleTagOwnerIds Eigentuemer ({@code TASK_TAG.TENANT_ID}), deren Tags fuer den aktiven
   *     Mandanten sichtbar sind; enthaelt immer {@code 0} (globale Tags), darf also nie leer sein
   *     (MSSQL {@code IN ()})
   * @param asOf Wasserzeichen (Snapshot-Zeitpunkt, inklusiv)
   * @param lastActivityAt Keyset-Cursor
   * @param externalId Keyset-Cursor Tie-Break
   * @param limit maximale Anzahl
   * @return Liste der Tasks, sortiert nach {@code LAST_ACTIVITY_AT DESC, EXTERNALID DESC}
   */
  @NovaQuery(
      value =
          "SELECT TOP (:limit) t.* FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   (:includeDone = 1 AND t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + "     AND EXISTS ("
              + "       SELECT 1 FROM TASK_USER_STATE s"
              + "       WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "       AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "       AND s.ENTITY_STATUS = 'ACTIVE'))"
              + "   OR (:includeLeft = 1 AND ("
              + "     EXISTS ("
              + "       SELECT 1 FROM TASK_USER_STATE s2"
              + "       WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
              + "       AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
              + "       AND s2.ENTITY_STATUS = 'ACTIVE')"
              + "     OR EXISTS ("
              + "       SELECT 1 FROM TASK_PARTICIPANT p"
              + "       WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "       AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "       AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "       AND p.ENTITY_STATUS = 'ACTIVE')))"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND ("
              + "   LOWER(t.TITLE) LIKE :pattern ESCAPE '!'"
              + "   OR LOWER(t.DESCRIPTION) LIKE :pattern ESCAPE '!'"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_TAG_ASSIGNMENT a"
              + "     JOIN TASK_TAG tag ON a.TAG_ID = tag.ID"
              + "       AND tag.TENANT_ID IN (:visibleTagOwnerIds)"
              + "     WHERE a.TASK_ID = t.ID AND a.TENANT_ID = :tenantId AND a.ENTITY_STATUS = 'ACTIVE'"
              + "     AND LOWER(tag.BEZEICHNUNG) LIKE :pattern ESCAPE '!')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_PARTICIPANT sp"
              + "     JOIN PROD_BENUTZER b ON b.EXTERNALID = sp.PARTICIPANT_REF"
              + "       AND b.TENANT_ID = :tenantId AND b.ENTITY_STATUS = 'ACTIVE'"
              + "     WHERE sp.TASK_ID = t.ID AND sp.TENANT_ID = :tenantId"
              + "     AND sp.PARTICIPANT_TENANT_ID = :tenantId AND sp.PARTICIPANT_KIND = 'PERSON'"
              + "     AND sp.ENTITY_STATUS = 'ACTIVE' AND (sp.EXIT_KIND IS NULL OR sp.CREATOR_FLAG = 1)"
              + "     AND LOWER(b.VOLLER_NAME) LIKE :pattern ESCAPE '!')"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC",
      mssql =
          "SELECT TOP (:limit) t.* FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   (:includeDone = 1 AND t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + "     AND EXISTS ("
              + "       SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "       WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "       AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "       AND s.ENTITY_STATUS = 'ACTIVE'))"
              + "   OR (:includeLeft = 1 AND ("
              + "     EXISTS ("
              + "       SELECT 1 FROM [dbo].[TASK_USER_STATE] s2"
              + "       WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
              + "       AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
              + "       AND s2.ENTITY_STATUS = 'ACTIVE')"
              + "     OR EXISTS ("
              + "       SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "       WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "       AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "       AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "       AND p.ENTITY_STATUS = 'ACTIVE')))"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )"
              + " AND ("
              + "   LOWER(t.TITLE) LIKE :pattern ESCAPE '!'"
              + "   OR LOWER(t.DESCRIPTION) LIKE :pattern ESCAPE '!'"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
              + "     JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID"
              + "       AND tag.TENANT_ID IN (:visibleTagOwnerIds)"
              + "     WHERE a.TASK_ID = t.ID AND a.TENANT_ID = :tenantId AND a.ENTITY_STATUS = 'ACTIVE'"
              + "     AND LOWER(tag.BEZEICHNUNG) LIKE :pattern ESCAPE '!')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_PARTICIPANT] sp"
              + "     JOIN [dbo].[PROD_BENUTZER] b ON b.EXTERNALID = sp.PARTICIPANT_REF"
              + "       AND b.TENANT_ID = :tenantId AND b.ENTITY_STATUS = 'ACTIVE'"
              + "     WHERE sp.TASK_ID = t.ID AND sp.TENANT_ID = :tenantId"
              + "     AND sp.PARTICIPANT_TENANT_ID = :tenantId AND sp.PARTICIPANT_KIND = 'PERSON'"
              + "     AND sp.ENTITY_STATUS = 'ACTIVE' AND (sp.EXIT_KIND IS NULL OR sp.CREATOR_FLAG = 1)"
              + "     AND LOWER(b.VOLLER_NAME) LIKE :pattern ESCAPE '!')"
              + " )"
              + " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
              + "   OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))"
              + " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC")
  List<Task> findArchiveSearchPage(
      UUID userRef,
      Long doneId,
      Long cancelledId,
      int includeDone,
      int includeLeft,
      String pattern,
      Collection<Long> visibleTagOwnerIds,
      LocalDateTime asOf,
      LocalDateTime lastActivityAt,
      UUID externalId,
      int limit);

  // ---- Archiv-Gesamtzahlen (asOf-gebunden, user-scoped) ----------------------------------

  /**
   * Zaehlt die Vereinigung aus erledigt ODER verlassen (Archiv-Filter {@code all}) fuer den
   * Benutzer bis zum Wasserzeichen. WHERE-Praedikat deckungsgleich mit {@link #findArchiveAllPage}
   * (ohne Keyset/TOP/ORDER) -> Zaehler == volle Kardinalitaet der {@code all}-Seitenmenge.
   *
   * @param userRef UUID des Benutzers
   * @param doneId aufgeloeste ID fuer "DONE"
   * @param cancelledId aufgeloeste ID fuer "CANCELLED"
   * @param asOf Wasserzeichen (inklusiv)
   * @return Anzahl archivierter Aufgaben (erledigt ODER verlassen)
   */
  @NovaQuery(
      value =
          "SELECT COUNT(*) FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   (t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + "     AND EXISTS ("
              + "       SELECT 1 FROM TASK_USER_STATE s"
              + "       WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "       AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "       AND s.ENTITY_STATUS = 'ACTIVE'))"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_USER_STATE s2"
              + "     WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
              + "     AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s2.ENTITY_STATUS = 'ACTIVE')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_PARTICIPANT p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE')"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )",
      mssql =
          "SELECT COUNT(*) FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   (t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + "     AND EXISTS ("
              + "       SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "       WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "       AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "       AND s.ENTITY_STATUS = 'ACTIVE'))"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_USER_STATE] s2"
              + "     WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
              + "     AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s2.ENTITY_STATUS = 'ACTIVE')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE')"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )")
  long countArchiveAll(UUID userRef, Long doneId, Long cancelledId, LocalDateTime asOf);

  /**
   * Zaehlt die erledigten Aufgaben (DONE/CANCELLED mit aktivem {@code TASK_USER_STATE}) fuer den
   * Benutzer bis zum Wasserzeichen. WHERE deckungsgleich mit {@link #findArchiveDonePage}.
   *
   * @param userRef UUID des Benutzers
   * @param doneId aufgeloeste ID fuer "DONE"
   * @param cancelledId aufgeloeste ID fuer "CANCELLED"
   * @param asOf Wasserzeichen (inklusiv)
   * @return Anzahl erledigter Aufgaben
   */
  @NovaQuery(
      value =
          "SELECT COUNT(*) FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_USER_STATE s"
              + "   WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "   AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "   AND s.ENTITY_STATUS = 'ACTIVE')"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT p"
              + "   WHERE p.TASK_ID = t.ID AND p.PARTICIPANT_REF = :userRef"
              + "   AND p.PARTICIPANT_KIND = 'PERSON' AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   AND p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID = :tenantId"
              + " )",
      mssql =
          "SELECT COUNT(*) FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.TASK_STATUS_ID IN (:doneId, :cancelledId)"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "   WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "   AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
              + "   AND s.ENTITY_STATUS = 'ACTIVE')"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "   WHERE p.TASK_ID = t.ID AND p.PARTICIPANT_REF = :userRef"
              + "   AND p.PARTICIPANT_KIND = 'PERSON' AND p.ENTITY_STATUS = 'ACTIVE'"
              + "   AND p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID = :tenantId"
              + " )")
  long countArchiveDone(UUID userRef, Long doneId, Long cancelledId, LocalDateTime asOf);

  /**
   * Zaehlt die verlassenen Aufgaben ({@code UNSUBSCRIBED_AT} ODER {@code EXIT_KIND}) fuer den
   * Benutzer bis zum Wasserzeichen. WHERE deckungsgleich mit {@link #findArchiveLeftPage}.
   *
   * @param userRef UUID des Benutzers
   * @param asOf Wasserzeichen (inklusiv)
   * @return Anzahl verlassener Aufgaben
   */
  @NovaQuery(
      value =
          "SELECT COUNT(*) FROM TASK t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   EXISTS ("
              + "     SELECT 1 FROM TASK_USER_STATE s"
              + "     WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "     AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND s.UNSUBSCRIBED_AT IS NOT NULL AND s.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s.ENTITY_STATUS = 'ACTIVE')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM TASK_PARTICIPANT p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE')"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM TASK_PARTICIPANT pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )",
      mssql =
          "SELECT COUNT(*) FROM [dbo].[TASK] t"
              + " WHERE t.TENANT_ID = :tenantId"
              + " AND t.ENTITY_STATUS = 'ACTIVE'"
              + " AND t.LAST_ACTIVITY_AT <= :asOf"
              + " AND ("
              + "   EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_USER_STATE] s"
              + "     WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
              + "     AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf AND s.UNSUBSCRIBED_AT IS NOT NULL AND s.UNSUBSCRIBED_AT <= :asOf"
              + "     AND s.ENTITY_STATUS = 'ACTIVE')"
              + "   OR EXISTS ("
              + "     SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + "     WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
              + "     AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + "     AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
              + "     AND p.ENTITY_STATUS = 'ACTIVE')"
              + " )"
              + " AND EXISTS ("
              + "   SELECT 1 FROM [dbo].[TASK_PARTICIPANT] pm"
              + "   WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
              + "   AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + "   AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId"
              + " )")
  long countArchiveLeft(UUID userRef, LocalDateTime asOf);

  // ---- Zeilensperre fuer Schreibpfade -----------------------------------------------------

  /**
   * Sperrt die Aufgabenzeile bis zum Ende der umgebenden Transaktion (Intake #150). Auf MSSQL nimmt
   * {@code UPDLOCK, ROWLOCK} eine Update-Sperre auf genau diese Zeile: sie wartet auf jede offene
   * Schreibsperre der Zeile (etwa den {@code TASK}-save eines laufenden Kommentars) und haelt jeden
   * spaeteren Schreiber bis zum Commit auf; reine Leser blockiert sie nicht. Der Hinweis wirkt auch
   * unter {@code READ_COMMITTED_SNAPSHOT}, wo ein gewoehnlicher SELECT nicht wartet.
   *
   * <p>Steht hier, weil KSF je Entity nur die abgeleiteten (finalen) Repository-Interfaces als Bean
   * registriert; dieses Interface bedient bereits alle {@link BaseTaskRepository}-Injektionen.
   *
   * <p>Aufrufer muessen die Sperrfolge der Karte participants-actions einhalten: erst Teilnehmer-
   * und State-Zeilen, dann die Aufgabe ({@code MarkerService#markSeen}).
   *
   * @param taskId interne Aufgaben-ID
   * @return die gesperrte Aufgabe (leer, wenn es sie im Mandanten nicht gibt)
   */
  @NovaQuery(
      value = "SELECT * FROM TASK WHERE TENANT_ID = :tenantId AND ID = :taskId",
      mssql =
          "SELECT * FROM [dbo].[TASK] WITH (UPDLOCK, ROWLOCK)"
              + " WHERE TENANT_ID = :tenantId AND ID = :taskId")
  List<Task> lockById(@Param("taskId") Long taskId);
}
