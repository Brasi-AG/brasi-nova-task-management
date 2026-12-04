package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskFirmRelation;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/**
 * KSF-Repository der Firmenkoepfe der Verbund-Projektion ({@code TASK_VERBUND_FIRMA}, Intake #153,
 * Thema 2). Alle Queries sind ueber {@code :tenantId} an den Kontext-Mandanten gebunden, ausser
 * {@link #findTenantsOfFirms} und {@link #findTenantsForResync} ({@code @GlobalQuery}, nur unter
 * {@code runAsSystem}).
 */
public interface TaskFirmRelationQueryRepository extends BaseTaskFirmRelationRepository {

  /**
   * Liest und sperrt den Kopf einer Firma bis zum Ende der umgebenden Transaktion, in jedem Status.
   * Auf MSSQL nimmt {@code UPDLOCK, HOLDLOCK} eine Update- und Bereichssperre auf dem Schluessel
   * {@code (TENANT_ID, FIRMA_REF)}: auch die Erstanlage derselben Firma durch einen zweiten Abruf
   * wartet bis zum Commit.
   *
   * @param firmRef UUID der Firma in application
   * @return der gesperrte Kopf, leer, wenn die Firma im Mandanten nie gesehen wurde
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_VERBUND_FIRMA WHERE TENANT_ID = :tenantId AND FIRMA_REF = :firmRef",
      mssql =
          "SELECT * FROM [dbo].[TASK_VERBUND_FIRMA] WITH (UPDLOCK, HOLDLOCK)"
              + " WHERE TENANT_ID = :tenantId AND FIRMA_REF = :firmRef")
  Optional<TaskFirmRelation> findByRefForUpdate(@Param("firmRef") UUID firmRef);

  /**
   * Mandanten, in denen die angegebenen Firmen einen Kopf haben (jeder Status), mit der UUID des
   * aktiven Mandanten. Dient dem Kanten-Signal: die Endpunkte einer Kante werden je in ihrem
   * Mandanten abgerufen.
   *
   * <p><b>Pflicht des Aufrufers:</b> {@code firmRefs} nie leer uebergeben (MSSQL {@code IN ()} ist
   * ein Syntaxfehler).
   *
   * @param firmRefs UUIDs der Firmen (nicht leer)
   * @return eine Zeile je Mandant und Firma, nach Mandant und Firma sortiert
   */
  @GlobalQuery(
      reason =
          "Kanten-Signal: die Endpunkte einer Konzern-Kante liegen in beliebigen Mandanten; liefert"
              + " nur Mandanten- und Firmen-Schluessel, danach runWithTenant je Zeile.")
  @NovaQuery(
      value =
          "SELECT DISTINCT v.TENANT_ID AS tenantId, f.EXTERNALID AS tenantUuid,"
              + " v.FIRMA_REF AS firmRef FROM TASK_VERBUND_FIRMA v"
              + " JOIN PROD_FIRMA f ON f.ID = v.TENANT_ID AND f.ENTITY_STATUS = 'ACTIVE'"
              + " WHERE v.FIRMA_REF IN (:firmRefs)"
              + " ORDER BY tenantId, firmRef",
      mssql =
          "SELECT DISTINCT v.TENANT_ID AS tenantId, f.EXTERNALID AS tenantUuid,"
              + " v.FIRMA_REF AS firmRef FROM [dbo].[TASK_VERBUND_FIRMA] v"
              + " JOIN [dbo].[PROD_FIRMA] f ON f.ID = v.TENANT_ID AND f.ENTITY_STATUS = 'ACTIVE'"
              + " WHERE v.FIRMA_REF IN (:firmRefs)"
              + " ORDER BY tenantId, firmRef")
  List<FirmTenantRow> findTenantsOfFirms(@Param("firmRefs") Collection<UUID> firmRefs);

  /**
   * Alle Mandanten, deren Verbund-Projektion der Nachtlauf per Gesamtabruf abgleichen soll, mit der
   * UUID des aktiven Mandanten. Nur unter {@code runAsSystem}; der Job arbeitet danach je Zeile
   * unter {@code runWithTenant}.
   *
   * <p>Zwei Quellen, per {@code UNION} vereinigt (eine Zeile je Mandant): jeder Mandant mit
   * mindestens einem Firmenkopf in {@code TASK_VERBUND_FIRMA} in jedem Status (auch Grabsteine) und
   * jeder Mandant mit einer {@code DEAD}-Quittung des Firmenbeziehungs-Abgleichs in {@code
   * TASK_EREIGNIS_QUITTUNG} ({@code FIRMA_REF} gesetzt oder {@code ABTEILUNG_REF} leer). So
   * erreicht der Nachlauf auch einen Mandanten, dessen erste Signale alle bis zum Zustelllimit
   * scheiterten und der deshalb noch keinen Firmenkopf hat. {@code DEAD}-Quittungen mit {@code
   * ABTEILUNG_REF} gehoeren zum Abteilungs-Abgleich und zaehlen nicht; Quittungen ohne beide
   * Bezuege (auch der SPI-Pfad) zaehlen mit, ein zusaetzlicher Gesamtabruf ist harmlos. Die {@code
   * DEAD}-Spur gilt
   * bis zur Aufbewahrung der Quittungen ({@code receipt-retention}).
   *
   * @return eine Zeile je Mandant, nach Mandant sortiert
   */
  @GlobalQuery(
      reason =
          "Resync-Job gleicht die Verbund-Projektion jedes bekannten Mandanten per Gesamtabruf ab"
              + " (Firmenkopf oder DEAD-Quittung des Firmenbeziehungs-Abgleichs); liefert nur"
              + " Mandanten-Schluessel, danach runWithTenant je Zeile.")
  @NovaQuery(
      value =
          "SELECT v.TENANT_ID AS tenantId, f.EXTERNALID AS tenantUuid FROM TASK_VERBUND_FIRMA v"
              + " JOIN PROD_FIRMA f ON f.ID = v.TENANT_ID AND f.ENTITY_STATUS = 'ACTIVE'"
              + " UNION"
              + " SELECT q.TENANT_ID AS tenantId, f.EXTERNALID AS tenantUuid"
              + " FROM TASK_EREIGNIS_QUITTUNG q"
              + " JOIN PROD_FIRMA f ON f.ID = q.TENANT_ID AND f.ENTITY_STATUS = 'ACTIVE'"
              + " WHERE q.STATUS = 'DEAD'"
              + " AND (q.FIRMA_REF IS NOT NULL OR q.ABTEILUNG_REF IS NULL)"
              + " ORDER BY tenantId",
      mssql =
          "SELECT v.TENANT_ID AS tenantId, f.EXTERNALID AS tenantUuid"
              + " FROM [dbo].[TASK_VERBUND_FIRMA] v"
              + " JOIN [dbo].[PROD_FIRMA] f ON f.ID = v.TENANT_ID AND f.ENTITY_STATUS = 'ACTIVE'"
              + " UNION"
              + " SELECT q.TENANT_ID AS tenantId, f.EXTERNALID AS tenantUuid"
              + " FROM [dbo].[TASK_EREIGNIS_QUITTUNG] q"
              + " JOIN [dbo].[PROD_FIRMA] f ON f.ID = q.TENANT_ID AND f.ENTITY_STATUS = 'ACTIVE'"
              + " WHERE q.STATUS = 'DEAD'"
              + " AND (q.FIRMA_REF IS NOT NULL OR q.ABTEILUNG_REF IS NULL)"
              + " ORDER BY tenantId")
  List<FirmRelationResyncTenantRow> findTenantsForResync();

  /**
   * Aktive Firmenkoepfe des Kontext-Mandanten (zuletzt mit 200 abgerufen). Der Gesamtabruf
   * bestaetigt damit lokal aktive Firmen, die application nicht mehr liefert.
   *
   * @return die aktiven Koepfe, nach Firma sortiert
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_VERBUND_FIRMA WHERE TENANT_ID = :tenantId"
              + " AND ENTITY_STATUS = 'ACTIVE' ORDER BY FIRMA_REF",
      mssql =
          "SELECT * FROM [dbo].[TASK_VERBUND_FIRMA] WHERE TENANT_ID = :tenantId"
              + " AND ENTITY_STATUS = 'ACTIVE' ORDER BY FIRMA_REF")
  List<TaskFirmRelation> findActiveHeads();
}
