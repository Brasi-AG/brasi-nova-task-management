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
 * KSF-Repository fuer {@link Firm} (PROD_FIRMA). Pflicht fuer den {@code CachingIdMappingService}:
 * ohne registriertes {@code NovaRepository<Firm>} wirft er beim Start "Kein NovaRepository
 * registriert". Schreiben darf nur der Stammdaten-Abgleich.
 */
public interface FirmReadRepository extends NovaRepository<Firm> {

  /**
   * Interne Mandanten-ID einer aktiven Firma zu ihrer UUID ({@code PROD_FIRMA.EXTERNALID}). Nur
   * unter {@code runAsSystem}: der Abteilungs-Consumer kennt aus dem Ereignis nur die UUID und hat
   * noch keinen Mandanten-Kontext (Intake #190). Eigener Name statt einer Ueberladung von {@code
   * NovaRepository#findIdByUuid(String)}.
   *
   * @param uuid Mandanten-UUID aus dem Ereignis
   * @return die ID, leer, wenn die Firma unbekannt oder nicht aktiv ist
   */
  @GlobalQuery(
      reason =
          "Abteilungs-Consumer loest die Mandanten-UUID eines Ereignisses auf, bevor ein"
              + " Mandanten-Kontext besteht; liefert nur die ID, danach runWithTenant.")
  @NovaQuery(
      value = "SELECT ID FROM PROD_FIRMA WHERE EXTERNALID = :uuid AND ENTITY_STATUS = 'ACTIVE'",
      mssql =
          "SELECT ID FROM [dbo].[PROD_FIRMA] WHERE EXTERNALID = :uuid"
              + " AND ENTITY_STATUS = 'ACTIVE'")
  Optional<Long> findTenantIdByUuid(@Param("uuid") UUID uuid);

  /**
   * UUID ({@code PROD_FIRMA.EXTERNALID}) einer aktiven Firma zu ihrer internen ID; Rueckweg zu
   * {@link #findTenantIdByUuid}. Nur unter {@code runAsSystem}: die Verbund-Regel der Tags (Intake
   * #153, Thema 4) bildet Eigentuemer und Firmen fremder Mandanten auf die UUIDs der Projektion ab.
   *
   * @param firmId interne ID der Firma ({@code PROD_FIRMA.ID})
   * @return die UUID, leer, wenn die Firma unbekannt oder nicht aktiv ist
   */
  @GlobalQuery(
      reason =
          "Verbund-Tags: bildet Eigentuemer und Firma auf die UUID der Verbund-Projektion ab;"
              + " Firmen eines Verbunds liegen in fremden Mandanten; liefert nur die UUID.")
  @NovaQuery(
      value = "SELECT EXTERNALID FROM PROD_FIRMA WHERE ID = :firmId AND ENTITY_STATUS = 'ACTIVE'",
      mssql =
          "SELECT EXTERNALID FROM [dbo].[PROD_FIRMA] WHERE ID = :firmId"
              + " AND ENTITY_STATUS = 'ACTIVE'")
  Optional<UUID> findUuidByTenantId(@Param("firmId") Long firmId);

  /**
   * Aktive Firmen zu ihren UUIDs ({@code PROD_FIRMA.EXTERNALID}). Nur unter {@code runAsSystem}:
   * die Liste der zulaessigen Firmen (Thema {@code tm-foreign-participant-picker}) braucht Namen
   * von Firmen fremder Mandanten. Nur mit nicht leerer Liste aufrufen ({@code IN ()} ist ein
   * Syntaxfehler) und in Bloecken zu hoechstens 1000 (Parametergrenze von SQL Server).
   *
   * @param uuids UUIDs der Firmen (nicht leer)
   * @return die davon aktiven Firmen, unbekannte oder inaktive fehlen
   */
  @GlobalQuery(
      reason =
          "Zulaessige Firmen: Namen der Firmen, an die der Mandant Aufgaben geben darf; die Firmen"
              + " liegen in fremden Mandanten; liefert nur die angefragten Firmen.")
  @NovaQuery(
      value = "SELECT * FROM PROD_FIRMA WHERE EXTERNALID IN (:uuids) AND ENTITY_STATUS = 'ACTIVE'",
      mssql =
          "SELECT * FROM [dbo].[PROD_FIRMA] WHERE EXTERNALID IN (:uuids)"
              + " AND ENTITY_STATUS = 'ACTIVE'")
  List<Firm> findActiveFirmsByUuids(@Param("uuids") Collection<UUID> uuids);

  /**
   * Firmen zu ihren internen IDs ({@code PROD_FIRMA.ID}), ohne Statusfilter. Nur unter {@code
   * runAsSystem}: das Detail der Aufgabe (Thema {@code tm-foreign-participant-picker}, Teil B)
   * nennt je Beteiligungszeile die Firma; die Zeilen tragen nur die interne Firmen-ID, fremde
   * Firmen liegen in fremden Mandanten. Ohne Statusfilter, damit jede bestehende Beteiligung ihre
   * Firmen-UUID behaelt. Nur mit nicht leerer Liste aufrufen ({@code IN ()} ist ein Syntaxfehler)
   * und in Bloecken zu hoechstens 1000 (Parametergrenze von SQL Server).
   *
   * @param ids interne IDs der Firmen (nicht leer)
   * @return die gefundenen Firmen, unbekannte fehlen
   */
  @GlobalQuery(
      reason =
          "Detail der Aufgabe: Firma je Beteiligungszeile; fremde Teilnehmer gehoeren zu Firmen"
              + " fremder Mandanten; liefert nur die Firmen der Zeilen der Aufgabe.")
  @NovaQuery(
      value = "SELECT * FROM PROD_FIRMA WHERE ID IN (:ids)",
      mssql = "SELECT * FROM [dbo].[PROD_FIRMA] WHERE ID IN (:ids)")
  List<Firm> findFirmsByIds(@Param("ids") Collection<Long> ids);

  /**
   * Interne Mandanten-ID einer Firma zu ihrer UUID ({@code PROD_FIRMA.EXTERNALID}), auch einer
   * deaktivierten. Nur unter {@code runAsSystem} und nur fuer das Entfernen einer Beteiligung je
   * Firma ({@code DELETE /api/v1/tasks/{id}/participants/{userId}?firmId=}): das Detail nennt auch
   * deaktivierte Firmen als Schluessel ({@link #findFirmsByIds}), das Entfernen muss sie daher
   * ebenfalls aufloesen. Aufnahme, Kandidatensuche und Firmenliste bleiben bei {@link
   * #findTenantIdByUuid} mit aktiven Firmen.
   *
   * @param uuid UUID der Firma aus dem Aufruf
   * @return die ID, leer, wenn die Firma unbekannt ist
   */
  @GlobalQuery(
      reason =
          "Entfernen einer Beteiligung je Firma: loest die Firmen-UUID des Aufrufs auch fuer"
              + " deaktivierte Firmen auf, weil das Detail sie als Schluessel nennt; liefert nur"
              + " die ID, danach arbeitet der Aufrufer mit dem Mandanten der Aufgabe.")
  @NovaQuery(
      value = "SELECT ID FROM PROD_FIRMA WHERE EXTERNALID = :uuid",
      mssql = "SELECT ID FROM [dbo].[PROD_FIRMA] WHERE EXTERNALID = :uuid")
  Optional<Long> findTenantIdByUuidAnyStatus(@Param("uuid") UUID uuid);

  /** UUID einer bekannten Firma in jedem Status fuer bestehende persoenliche Schreibungen. */
  @GlobalQuery(
      reason =
          "Bestehende Aufgaben muessen auch bei inaktiver Firma persoenliche Zeilen schreiben koennen.")
  @NovaQuery(
      value = "SELECT EXTERNALID FROM PROD_FIRMA WHERE ID = :firmId",
      mssql = "SELECT EXTERNALID FROM [dbo].[PROD_FIRMA] WHERE ID = :firmId")
  Optional<UUID> findUuidByTenantIdAnyStatus(@Param("firmId") Long firmId);

  /** Nachtlauf: alle bekannten Firmen, ausdruecklich auch inaktive und geloeschte. */
  @GlobalQuery(
      reason = "Stammdaten-Nachtlauf unter runAsSystem; liefert nur UUIDs in jedem Status.")
  @NovaQuery(
      value = "SELECT EXTERNALID AS tenantRef, EXTERNALID AS sourceRef FROM PROD_FIRMA ORDER BY ID",
      mssql =
          "SELECT EXTERNALID AS tenantRef, EXTERNALID AS sourceRef FROM [dbo].[PROD_FIRMA] ORDER BY ID")
  List<MasterDataResyncRow> findAllForMasterDataResync();
}
