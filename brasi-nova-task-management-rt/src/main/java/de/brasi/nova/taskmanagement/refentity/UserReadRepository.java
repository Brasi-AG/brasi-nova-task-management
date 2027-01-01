package de.brasi.nova.taskmanagement.refentity;

import de.brasi.nova.taskmanagement.personfirm.PersonFirmEligibilitySql;
import de.brasi.nova.taskmanagement.personfirm.PersonFirmSelectionQueries;
import de.brasi.nova.taskmanagement.repository.MasterDataResyncRow;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.annotation.db.NovaQueryDelegate;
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

  /** Aktive Ziele fuer Anlegen, Zustaendige, Aufnahme, Uebergabe und Erwaehnung. */
  @NovaQueryDelegate(implementation = PersonFirmSelectionQueries.class)
  List<User> findActiveByUuids(@Param("uuids") Collection<UUID> uuids);

  /** Gemeinsame Regel: Stammfirma oder eingeschaltetes aktives Paar. */
  @NovaQuery(
      value =
          "SELECT b.* FROM PROD_BENUTZER b WHERE b.EXTERNALID IN (:uuids)"
              + " AND b.ENTITY_STATUS = 'ACTIVE' AND "
              + PersonFirmEligibilitySql.STANDARD,
      mssql =
          "SELECT b.* FROM [dbo].[PROD_BENUTZER] b WHERE b.EXTERNALID IN (:uuids)"
              + " AND b.ENTITY_STATUS = 'ACTIVE' AND "
              + PersonFirmEligibilitySql.MSSQL)
  List<User> findEligibleByUuids(
      @Param("uuids") Collection<UUID> uuids,
      @Param("personFirmSyncEnabled") boolean personFirmSyncEnabled);

  /**
   * Namen aus der eindeutigen Stammzeile in jedem Status. Fremde Stammzeilen nur fuer bereits
   * beteiligte Personen; die Aufrufer geben ausschliesslich die UUIDs ihrer Beteiligungen weiter.
   * Der Paarstatus ist fuer diese Anzeige ohne Bedeutung.
   */
  @NovaQuery(
      value =
          "SELECT b.* FROM PROD_BENUTZER b WHERE b.EXTERNALID IN (:uuids)"
              + " AND (b.TENANT_ID = :tenantId OR EXISTS (SELECT 1 FROM TASK_PARTICIPANT p"
              + " WHERE p.PARTICIPANT_REF = b.EXTERNALID AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND (p.TENANT_ID = :tenantId OR p.PARTICIPANT_TENANT_ID = :tenantId)))",
      mssql =
          "SELECT b.* FROM [dbo].[PROD_BENUTZER] b WHERE b.EXTERNALID IN (:uuids)"
              + " AND (b.TENANT_ID = :tenantId OR EXISTS (SELECT 1 FROM [dbo].[TASK_PARTICIPANT] p"
              + " WHERE p.PARTICIPANT_REF = b.EXTERNALID AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND (p.TENANT_ID = :tenantId OR p.PARTICIPANT_TENANT_ID = :tenantId)))")
  List<User> findByUuidsAnyStatus(@Param("uuids") Collection<UUID> uuids);

  /** Erste Seite der Suche mit unveraenderter UUID-Sortierung. */
  @NovaQueryDelegate(implementation = PersonFirmSelectionQueries.class)
  List<User> findFirstPage(@Param("like") String like, @Param("limit") int limit);

  @NovaQuery(
      value =
          "SELECT TOP (:limit) b.* FROM PROD_BENUTZER b WHERE "
              + PersonFirmEligibilitySql.STANDARD
              + " AND b.ENTITY_STATUS = 'ACTIVE'"
              + " AND (:like IS NULL OR b.LOGIN_NAME LIKE :like OR b.VOLLER_NAME LIKE :like)"
              + " ORDER BY b.EXTERNALID ASC",
      mssql =
          "SELECT TOP (:limit) b.* FROM [dbo].[PROD_BENUTZER] b WHERE "
              + PersonFirmEligibilitySql.MSSQL
              + " AND b.ENTITY_STATUS = 'ACTIVE'"
              + " AND (:like IS NULL OR b.LOGIN_NAME LIKE :like OR b.VOLLER_NAME LIKE :like)"
              + " ORDER BY b.EXTERNALID ASC")
  List<User> findEligibleFirstPage(
      @Param("like") String like,
      @Param("limit") int limit,
      @Param("personFirmSyncEnabled") boolean personFirmSyncEnabled);

  /** Folgeseite mit unveraendertem Keyset. */
  @NovaQueryDelegate(implementation = PersonFirmSelectionQueries.class)
  List<User> findPage(
      @Param("like") String like,
      @Param("afterExternalId") UUID afterExternalId,
      @Param("limit") int limit);

  @NovaQuery(
      value =
          "SELECT TOP (:limit) b.* FROM PROD_BENUTZER b WHERE "
              + PersonFirmEligibilitySql.STANDARD
              + " AND b.ENTITY_STATUS = 'ACTIVE'"
              + " AND b.EXTERNALID > :afterExternalId"
              + " AND (:like IS NULL OR b.LOGIN_NAME LIKE :like OR b.VOLLER_NAME LIKE :like)"
              + " ORDER BY b.EXTERNALID ASC",
      mssql =
          "SELECT TOP (:limit) b.* FROM [dbo].[PROD_BENUTZER] b WHERE "
              + PersonFirmEligibilitySql.MSSQL
              + " AND b.ENTITY_STATUS = 'ACTIVE'"
              + " AND b.EXTERNALID > :afterExternalId"
              + " AND (:like IS NULL OR b.LOGIN_NAME LIKE :like OR b.VOLLER_NAME LIKE :like)"
              + " ORDER BY b.EXTERNALID ASC")
  List<User> findEligiblePage(
      @Param("like") String like,
      @Param("afterExternalId") UUID afterExternalId,
      @Param("limit") int limit,
      @Param("personFirmSyncEnabled") boolean personFirmSyncEnabled);

  /** Namen eigener aktiver Beteiligungen aus der eindeutigen Stammzeile in jedem Benutzerstatus. */
  @NovaQuery(
      value =
          "SELECT DISTINCT b.* FROM PROD_BENUTZER b"
              + " JOIN TASK_PARTICIPANT p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " WHERE p.TENANT_ID = :tenantId"
              + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC",
      mssql =
          "SELECT DISTINCT b.* FROM [dbo].[PROD_BENUTZER] b"
              + " JOIN [dbo].[TASK_PARTICIPANT] p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " WHERE p.TENANT_ID = :tenantId"
              + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC")
  List<User> findActiveParticipantsForTasks(@Param("taskIds") Collection<Long> taskIds);

  /** Namen fremder aktiver Beteiligungen aus der eindeutigen Stammzeile in jedem Benutzerstatus. */
  @NovaQuery(
      value =
          "SELECT DISTINCT b.* FROM PROD_BENUTZER b"
              + " JOIN TASK_PARTICIPANT p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " WHERE p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID <> :tenantId"
              + " AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC",
      mssql =
          "SELECT DISTINCT b.* FROM [dbo].[PROD_BENUTZER] b"
              + " JOIN [dbo].[TASK_PARTICIPANT] p ON p.PARTICIPANT_REF = b.EXTERNALID"
              + " WHERE p.TENANT_ID = :tenantId AND p.PARTICIPANT_TENANT_ID <> :tenantId"
              + " AND p.PARTICIPANT_KIND = 'PERSON'"
              + " AND p.TASK_ID IN (:taskIds)"
              + " AND p.EXIT_KIND IS NULL AND p.ENTITY_STATUS = 'ACTIVE'"
              + " ORDER BY b.EXTERNALID ASC")
  List<User> findActiveForeignParticipantsForTasks(@Param("taskIds") Collection<Long> taskIds);
}
