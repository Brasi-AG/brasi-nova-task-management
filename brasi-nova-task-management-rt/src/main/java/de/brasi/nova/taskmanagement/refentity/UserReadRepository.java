package de.brasi.nova.taskmanagement.refentity;

import de.brasi.nova.taskmanagement.repository.MasterDataResyncRow;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.repository.NovaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/**
 * KSF-Repository fuer {@link User} (PROD_BENUTZER). Tenant-scoped: {@code :tenantId} wird vom
 * KSF-Framework automatisch gebunden (kein tenantId-Parameter in der Methode). Kein Scaffold;
 * schreiben darf nur der Stammdaten-Abgleich.
 */
public interface UserReadRepository extends NovaRepository<User> {

  /**
   * Sucht einen Benutzer anhand seines Login-Namens im aktuellen Mandanten-Kontext. {@code
   * :tenantId} wird automatisch vom Framework gebunden.
   *
   * @param loginName der gesuchte Login-Name
   * @return den gefundenen Benutzer oder leer
   */
  @NovaQuery(
      value =
          "SELECT * FROM PROD_BENUTZER WHERE LOGIN_NAME = :loginName AND TENANT_ID = :tenantId"
              + " AND ENTITY_STATUS = 'ACTIVE'",
      mssql =
          "SELECT * FROM [dbo].[PROD_BENUTZER] WHERE LOGIN_NAME = :loginName"
              + " AND TENANT_ID = :tenantId AND ENTITY_STATUS = 'ACTIVE'")
  Optional<User> findByLoginName(String loginName);

  /** Login-Konflikte gelten auch fuer inaktive und geloeschte Mitarbeiter. */
  @NovaQuery(
      value = "SELECT * FROM PROD_BENUTZER WHERE LOGIN_NAME = :loginName AND TENANT_ID = :tenantId",
      mssql =
          "SELECT * FROM [dbo].[PROD_BENUTZER]"
              + " WHERE LOGIN_NAME = :loginName AND TENANT_ID = :tenantId")
  Optional<User> findByLoginNameAnyStatus(@Param("loginName") String loginName);

  /** Nachtlauf: alle bekannten Mitarbeiter samt Firmen-UUID, in jedem Status beider Tabellen. */
  @GlobalQuery(
      reason = "Stammdaten-Nachtlauf unter runAsSystem; liefert nur UUIDs in jedem Status.")
  @NovaQuery(
      value =
          "SELECT f.EXTERNALID AS tenantRef, b.EXTERNALID AS sourceRef FROM PROD_BENUTZER b"
              + " JOIN PROD_FIRMA f ON f.ID = b.TENANT_ID ORDER BY b.ID",
      mssql =
          "SELECT f.EXTERNALID AS tenantRef, b.EXTERNALID AS sourceRef FROM [dbo].[PROD_BENUTZER] b"
              + " JOIN [dbo].[PROD_FIRMA] f ON f.ID = b.TENANT_ID ORDER BY b.ID")
  List<MasterDataResyncRow> findAllForMasterDataResync();

  /**
   * Liefert die aktiven Benutzer des aktuellen Mandanten, deren EXTERNALID in {@code uuids} liegt
   * (Validierung angeforderter Assignee-UUIDs, Final-Review P1-2). {@code :tenantId} wird
   * automatisch gebunden -> fremde Mandanten/unbekannte/inaktive UUIDs sind NICHT im Ergebnis.
   *
   * <p><b>Pflicht des Aufrufers:</b> {@code uuids} nie leer uebergeben (MSSQL {@code IN ()} ist ein
   * Syntaxfehler). Die Collection wird fuer {@code IN (:uuids)} expandiert.
   *
   * @param uuids angeforderte Benutzer-UUIDs (nicht leer)
   * @return die davon aktiven Benutzer des Mandanten
   */
  @NovaQuery(
      value =
          "SELECT * FROM PROD_BENUTZER WHERE EXTERNALID IN (:uuids)"
              + " AND TENANT_ID = :tenantId AND ENTITY_STATUS = 'ACTIVE'",
      mssql =
          "SELECT * FROM [dbo].[PROD_BENUTZER] WHERE EXTERNALID IN (:uuids)"
              + " AND TENANT_ID = :tenantId AND ENTITY_STATUS = 'ACTIVE'")
  List<User> findActiveByUuids(@Param("uuids") Collection<UUID> uuids);

  /**
   * Namen-Snapshot fuer reine Anzeigen und Verlauf, einschliesslich ausgeschiedener Personen.
   * Auswahl und Zielvalidierung verwenden weiterhin {@link #findActiveByUuids}.
   *
   * @param uuids Benutzer-UUIDs (nicht leer, sonst entstuende ein leeres {@code IN ()})
   * @return bekannte Benutzer des aktuellen Mandanten in jedem Status
   */
  @NovaQuery(
      value = "SELECT * FROM PROD_BENUTZER WHERE EXTERNALID IN (:uuids) AND TENANT_ID = :tenantId",
      mssql =
          "SELECT * FROM [dbo].[PROD_BENUTZER]"
              + " WHERE EXTERNALID IN (:uuids) AND TENANT_ID = :tenantId")
  List<User> findByUuidsAnyStatus(@Param("uuids") Collection<UUID> uuids);

  /**
   * Erste Seite der Teilnehmer-Suche (kein Keyset-Praedikat).
   *
   * <p>Gibt maximal {@code limit} Eintraege zurueck. LIKE-Pattern wird nur angewendet, wenn {@code
   * like} nicht null ist. {@code :tenantId} wird automatisch gebunden.
   *
   * @param like LIKE-Pattern (z.B. "%test%"; null = kein Namensfilter)
   * @param limit maximale Anzahl Eintraege (limit+1 uebergeben fuer hasMore-Pruefung)
   * @return Liste der Benutzer (geordnet nach EXTERNALID ASC)
   */
  @NovaQuery(
      value =
          "SELECT TOP (:limit) * FROM PROD_BENUTZER "
              + "WHERE TENANT_ID = :tenantId "
              + "AND ENTITY_STATUS = 'ACTIVE' "
              + "AND (:like IS NULL OR LOGIN_NAME LIKE :like OR VOLLER_NAME LIKE :like) "
              + "ORDER BY EXTERNALID ASC",
      mssql =
          "SELECT TOP (:limit) * FROM [dbo].[PROD_BENUTZER] "
              + "WHERE TENANT_ID = :tenantId "
              + "AND ENTITY_STATUS = 'ACTIVE' "
              + "AND (:like IS NULL OR LOGIN_NAME LIKE :like OR VOLLER_NAME LIKE :like) "
              + "ORDER BY EXTERNALID ASC")
  List<User> findFirstPage(@Param("like") String like, @Param("limit") int limit);

  /**
   * Folgeseite der Teilnehmer-Suche (Keyset-Praedikat: EXTERNALID > afterExternalId).
   *
   * <p>Gibt maximal {@code limit} Eintraege zurueck, die nach {@code afterExternalId} liegen (MSSQL
   * {@code uniqueidentifier}-Ordnung ist konsistent). {@code :tenantId} automatisch gebunden.
   *
   * @param like LIKE-Pattern (null = kein Namensfilter)
   * @param afterExternalId Keyset-Position (letzte EXTERNALID der vorherigen Seite)
   * @param limit maximale Anzahl Eintraege
   * @return Liste der Benutzer (geordnet nach EXTERNALID ASC)
   */
  @NovaQuery(
      value =
          "SELECT TOP (:limit) * FROM PROD_BENUTZER "
              + "WHERE TENANT_ID = :tenantId "
              + "AND ENTITY_STATUS = 'ACTIVE' "
              + "AND EXTERNALID > :afterExternalId "
              + "AND (:like IS NULL OR LOGIN_NAME LIKE :like OR VOLLER_NAME LIKE :like) "
              + "ORDER BY EXTERNALID ASC",
      mssql =
          "SELECT TOP (:limit) * FROM [dbo].[PROD_BENUTZER] "
              + "WHERE TENANT_ID = :tenantId "
              + "AND ENTITY_STATUS = 'ACTIVE' "
              + "AND EXTERNALID > :afterExternalId "
              + "AND (:like IS NULL OR LOGIN_NAME LIKE :like OR VOLLER_NAME LIKE :like) "
              + "ORDER BY EXTERNALID ASC")
  List<User> findPage(
      @Param("like") String like,
      @Param("afterExternalId") UUID afterExternalId,
      @Param("limit") int limit);

  /**
   * Liefert die distinkten Benutzer aktiver, nicht ausgetretener Beteiligungen der angegebenen
   * Aufgaben ("Seiten-Teilnehmer" fuer den Snapshot, arch-v2 §2.1). JOIN ueber {@code
   * TASK_PARTICIPANT.PARTICIPANT_REF = PROD_BENUTZER.EXTERNALID}; gefiltert auf aktive, nicht
   * ausgetretene Teilnehmer ({@code EXIT_KIND IS NULL}, {@code ENTITY_STATUS='ACTIVE'}). {@code
   * :tenantId} wird automatisch gebunden (beide Tabellen tenant-scoped; 1a: PERSON im selben
   * Mandanten). <b>Tenant-Scope-Sweep (Auflage 8/B2):</b> zusaetzlich {@code
   * p.PARTICIPANT_TENANT_ID = :tenantId} und {@code p.PARTICIPANT_KIND = 'PERSON'}, damit Zeilen
   * mit fremdem Teilnehmer-Mandanten hier nicht mit dem Benutzerstamm des Kontexts verbunden
   * werden. Fremde Personen (Intake #153) liefert {@link #findActiveForeignParticipantsForTasks}
   * aus dem Benutzerstamm ihrer Firma; der Snapshot ruft beide fuer jede Mandanten-Gruppe auf.
   *
   * <p><b>Pflicht des Aufrufers:</b> {@code taskIds} nie leer uebergeben - MSSQL {@code IN ()} ist
   * ein Syntaxfehler. Der Service ueberspringt leere Mengen und liefert eine leere Liste. Die
   * Collection wird von {@code NamedParameterJdbcTemplate} fuer {@code IN (:taskIds)} expandiert.
   *
   * @param taskIds interne Aufgaben-IDs der aktuellen Seite (nicht leer)
   * @return Benutzer in jedem Status, damit Namen ausgeschiedener Personen sichtbar bleiben
   */
  @NovaQuery(
      value =
          "SELECT DISTINCT b.* FROM PROD_BENUTZER b"
              + " JOIN TASK_PARTICIPANT p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " WHERE p.TENANT_ID = :tenantId AND b.TENANT_ID = :tenantId"
              + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC",
      mssql =
          "SELECT DISTINCT b.* FROM [dbo].[PROD_BENUTZER] b"
              + " JOIN [dbo].[TASK_PARTICIPANT] p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " WHERE p.TENANT_ID = :tenantId AND b.TENANT_ID = :tenantId"
              + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC")
  List<User> findActiveParticipantsForTasks(@Param("taskIds") Collection<Long> taskIds);

  /**
   * Benutzer aktiver fremder Beteiligungen der Seiten-Aufgaben, unabhaengig vom Benutzerstatus:
   * {@link #findActiveParticipantsForTasks} fuer PERSON-Zeilen mit {@code PARTICIPANT_TENANT_ID}
   * ungleich dem Mandanten der Aufgabe. Die Person steht im Benutzerstamm ihrer Firma, daher {@code
   * b.TENANT_ID = p.PARTICIPANT_TENANT_ID}; die Teilnehmerzeile bleibt an {@code :tenantId}
   * (Mandant D der Aufgaben) gebunden. Der Snapshot ruft sie fuer die eigenen Aufgaben im
   * Kontext-Mandanten und je fremdem Mandanten D unter {@code runWithTenant(D)} auf. {@code
   * taskIds} nie leer (MSSQL {@code IN ()}).
   *
   * @param taskIds interne Aufgaben-IDs im Kontext-Mandanten (nicht leer)
   * @return distinkte fremde Benutzer in jedem Status, geordnet nach EXTERNALID ASC
   */
  @NovaQuery(
      value =
          "SELECT DISTINCT b.* FROM PROD_BENUTZER b"
              + " JOIN TASK_PARTICIPANT p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " AND b.TENANT_ID = p.PARTICIPANT_TENANT_ID"
              + " WHERE p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID <> :tenantId"
              + " AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC",
      mssql =
          "SELECT DISTINCT b.* FROM [dbo].[PROD_BENUTZER] b"
              + " JOIN [dbo].[TASK_PARTICIPANT] p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " AND b.TENANT_ID = p.PARTICIPANT_TENANT_ID"
              + " WHERE p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID <> :tenantId"
              + " AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC")
  List<User> findActiveForeignParticipantsForTasks(@Param("taskIds") Collection<Long> taskIds);
}
