package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskTagAssignment;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/**
 * Handgeschriebene Erweiterung des generierten {@link BaseTaskTagAssignmentRepository} mit
 * Assignment-spezifischen Abfragen.
 *
 * <p>Kein {@code tenantId}-Parameter: {@code :tenantId} wird automatisch vom KSF-{@code
 * NovaQueryTenantValidator} aus dem {@code TenantContextHolder} gebunden.
 */
public interface TaskTagAssignmentQueryRepository extends BaseTaskTagAssignmentRepository {

  /**
   * Liefert alle aktiven Tag-Zuordnungen fuer eine Aufgabe.
   *
   * <p>ENTITY_STATUS='ACTIVE' ist Pflicht (13a-Lektion: {@code @NovaQuery} filtert NICHT
   * automatisch).
   *
   * @param taskId interne Aufgaben-ID
   * @return Liste aller aktiven Tag-Zuordnungen fuer die Aufgabe
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_TAG_ASSIGNMENT "
              + "WHERE ENTITY_STATUS = 'ACTIVE' "
              + "AND TENANT_ID = :tenantId "
              + "AND TASK_ID = :taskId",
      mssql =
          "SELECT * FROM [dbo].[TASK_TAG_ASSIGNMENT] "
              + "WHERE ENTITY_STATUS = 'ACTIVE' "
              + "AND TENANT_ID = :tenantId "
              + "AND TASK_ID = :taskId")
  List<TaskTagAssignment> findActiveByTaskId(@Param("taskId") Long taskId);

  /**
   * Sucht eine bestehende Zuordnung (aktiv oder inaktiv) fuer eine Aufgabe+Tag-Kombination.
   *
   * <p>Ohne ENTITY_STATUS-Filter, da bei der UNIQUE-Constraint ([TASK_ID], [TAG_ID]) ein inaktiver
   * Eintrag reaktiviert werden muss statt einen neuen anzulegen.
   *
   * @param taskId interne Aufgaben-ID
   * @param tagId interne Tag-ID
   * @return Optional mit dem Eintrag (beliebiger Status) oder leer
   */
  @NovaQuery(
      value =
          "SELECT TOP 1 * FROM TASK_TAG_ASSIGNMENT "
              + "WHERE TENANT_ID = :tenantId "
              + "AND TASK_ID = :taskId "
              + "AND TAG_ID = :tagId",
      mssql =
          "SELECT TOP 1 * FROM [dbo].[TASK_TAG_ASSIGNMENT] "
              + "WHERE TENANT_ID = :tenantId "
              + "AND TASK_ID = :taskId "
              + "AND TAG_ID = :tagId")
  java.util.Optional<TaskTagAssignment> findByTaskIdAndTagId(
      @Param("taskId") Long taskId, @Param("tagId") Long tagId);

  /**
   * FAITHFUL-Projektion der EXTERNALIDs aller aktiv zugeordneten Tags einer Aufgabe (per-Task
   * Read-Contract, {@code TaskDetailService}). JOIN TASK_TAG_ASSIGNMENT -> TASK_TAG ueber die
   * interne ID; liefert die Tag-UUID (als String) fuer JEDE aktive Zuordnung, UNABHAENGIG vom
   * Status ({@code ACTIVE}/{@code DEACTIVE}) oder der Katalog-Visibility des Tags. So geht KEIN
   * zugeordneter Tag im Detail verloren (kein stiller Verlust beim Read-modify-write); die
   * Konfliktpruefung (inaktiv/abgelaufen) bleibt beim PATCH ({@code findActiveByUuid}).
   *
   * <p>Bewusst KEINE Katalog-Visibility- und KEINE Status-/Gueltigkeitsfilterung auf {@code tag} -
   * die Autorisierung erfolgt auf Task-Ebene (TASK_READ + Tenant + aktive Aufgabe), nicht als
   * Katalog-Browsing. Nur die Assignment-Seite ist tenant-scoped ({@code a.TENANT_ID = :tenantId});
   * die Tag-Seite umfasst globale und Verbund-Tags (Intake #153, Thema 4). Unsichtbare Verbund-
   * Zuordnungen filtert der Aufrufer ueber {@link #findGroupTagRowsByTaskIds}. Genau EIN gebundener
   * {@code :taskId}-Parameter (plus auto-{@code :tenantId}) -> kein SQL-Parameterlimit-Risiko bei
   * vielen Zuordnungen.
   *
   * @param taskId interne Aufgaben-ID
   * @return EXTERNALIDs (UUID-Strings) der aktiv zugeordneten Tags (beliebige Reihenfolge)
   */
  @NovaQuery(
      value =
          "SELECT tag.EXTERNALID FROM TASK_TAG_ASSIGNMENT a"
              + " JOIN TASK_TAG tag ON a.TAG_ID = tag.ID"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId AND a.TASK_ID = :taskId",
      mssql =
          "SELECT tag.EXTERNALID FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
              + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId AND a.TASK_ID = :taskId")
  List<String> findActiveTagUuidsByTaskId(@Param("taskId") Long taskId);

  /**
   * Batch-/FAITHFUL-Projektion der Inbox-Read-Anreicherung (BE-1): liefert je aktiver Zuordnung der
   * uebergebenen Aufgaben-Seite genau EIN {@code (taskId, tagUuid)}-Paar in EINER Abfrage
   * (konstante Query-Zahl, kein N+1). Batch-Gegenstueck zum per-Task {@link
   * #findActiveTagUuidsByTaskId}.
   *
   * <p>Wie das per-Task-Pendant bewusst OHNE Katalog-Visibility- und OHNE
   * Status-/Gueltigkeitsfilter auf {@code tag}: jeder aktiv zugeordnete Tag erscheint, auch wenn
   * der Katalog-Tag inzwischen {@code DEACTIVE}/abgelaufen ist (kein stiller Verlust zugeordneter
   * Tags; BE-1-PLAN #1). Nur die Assignment-Seite ist tenant-scoped ({@code a.TENANT_ID =
   * :tenantId}); die Tag-Seite umfasst globale und Verbund-Tags, unsichtbare Verbund-Zuordnungen
   * filtert der Aufrufer ({@link #findGroupTagRowsByTaskIds}). Die Paarung ist je Ergebniszeile
   * gesichert (beide Spalten aus derselben Zeile, auf {@link TaskTagUuidRow} gemappt), nie ueber
   * Listenreihenfolge.
   *
   * <p>{@code taskIds} darf NIE leer sein (MSSQL {@code IN ()} -> Syntaxfehler); der Service
   * guardet die leere Seite. {@code :tenantId} wird automatisch vom KSF-NovaQueryTenantValidator
   * gebunden.
   *
   * @param taskIds interne Aufgaben-IDs der Seite (nicht leer)
   * @return {@code (taskId, tagUuid)}-Paare aller aktiven Zuordnungen dieser Aufgaben
   */
  @NovaQuery(
      value =
          "SELECT a.TASK_ID AS taskId, tag.EXTERNALID AS tagUuid FROM TASK_TAG_ASSIGNMENT a"
              + " JOIN TASK_TAG tag ON a.TAG_ID = tag.ID"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId"
              + " AND a.TASK_ID IN (:taskIds)",
      mssql =
          "SELECT a.TASK_ID AS taskId, tag.EXTERNALID AS tagUuid FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
              + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId"
              + " AND a.TASK_ID IN (:taskIds)")
  List<TaskTagUuidRow> findActiveTagUuidsByTaskIds(@Param("taskIds") Collection<Long> taskIds);

  /**
   * FAITHFUL-Anreicherung (Intake #138, Slice 138-1): liefert je aktiver Tag-Zuordnung einer
   * Aufgabe genau EIN {@code (uuid, name, color, settingFirmId)}-Tupel: Katalog-Tag und setzende
   * Firma der Zuordnung fuer das Detail-Feld {@link
   * de.brasi.nova.taskmanagement.task.model.TaskDetailModel#tags}.
   *
   * <p>Bewusst OHNE Katalog-Visibility- und OHNE Status-/Gueltigkeitsfilter auf {@code tag}: jeder
   * aktiv zugeordnete Tag erscheint mit Name und Farbe, auch wenn der Katalog-Tag inzwischen {@code
   * DEACTIVE}/abgelaufen ist (bewusst gelockerte Invariante, Intake #138-Leitgedanke: ein
   * deaktivierter-aber-zugeordneter Tag ist GEWOLLT). So rendert das Frontend auch retire-te Tags
   * korrekt, ohne dass sie im aktiven Katalog (GET /tags, snapshot.tags) wieder auftauchen. Nur die
   * Assignment-Seite ist tenant-scoped ({@code a.TENANT_ID = :tenantId}); die Tag-Seite umfasst
   * globale und Verbund-Tags, unsichtbare Verbund-Zuordnungen filtert der Aufrufer ({@link
   * #findGroupTagRowsByTaskIds}). Die setzende Firma der Zuordnung ({@code SETZENDE_FIRMA_ID},
   * Intake #153, Thema 6) liefert das Feld {@code removable} im Detail. Alle Spalten stammen je
   * Ergebniszeile aus derselben Zeile (auf {@link TaskTagRefRow} gemappt), nie ueber
   * Listenreihenfolge. Genau EIN gebundener {@code :taskId}-Parameter (plus auto-{@code :tenantId})
   * -&gt; kein SQL-Parameterlimit-Risiko.
   *
   * @param taskId interne Aufgaben-ID
   * @return {@code (uuid, name, color, settingFirmId)} der aktiv zugeordneten Tags (beliebige
   *     Reihenfolge)
   */
  @NovaQuery(
      value =
          "SELECT tag.EXTERNALID AS uuid, tag.BEZEICHNUNG AS name, tag.COLOR AS color,"
              + " a.SETZENDE_FIRMA_ID AS settingFirmId"
              + " FROM TASK_TAG_ASSIGNMENT a"
              + " JOIN TASK_TAG tag ON a.TAG_ID = tag.ID"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId AND a.TASK_ID = :taskId",
      mssql =
          "SELECT tag.EXTERNALID AS uuid, tag.BEZEICHNUNG AS name, tag.COLOR AS color,"
              + " a.SETZENDE_FIRMA_ID AS settingFirmId"
              + " FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
              + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId AND a.TASK_ID = :taskId")
  List<TaskTagRefRow> findActiveTagRefsByTaskId(@Param("taskId") Long taskId);

  /**
   * Liefert je aktiver Zuordnung eines Verbund-Tags ({@code tag.TENANT_ID <> 0}) der uebergebenen
   * Aufgaben Eigentuemer und setzende Firma (Intake #153, Thema 4). Grundlage der
   * Anzeige-Filterung: die Lesepfade ({@code TaskDetailService}, {@code InboxSnapshotService})
   * blenden Zuordnungen aus, die fuer den aktiven Mandanten nicht sichtbar sind ({@code
   * TagVisibilityPolicy}).
   *
   * <p>Bewusst OHNE Statusfilter auf {@code tag}: auch deaktivierte Verbund-Tags bleiben an der
   * Aufgabe sichtbar, sofern die Zuordnung sichtbar ist. Die Assignment-Seite ist tenant-scoped
   * ({@code a.TENANT_ID = :tenantId}, Mandant der Aufgabe); Fremd-Mandanten-Zuordnungen verlassen
   * die Abfrage nie. {@code taskIds} darf NIE leer sein (MSSQL {@code IN ()}); der Aufrufer
   * guardet.
   *
   * @param taskIds interne Aufgaben-IDs (nicht leer)
   * @return Verbund-Tag-Zuordnungen dieser Aufgaben, globale Tags sind nicht enthalten
   */
  @NovaQuery(
      value =
          "SELECT a.TASK_ID AS taskId, a.TAG_ID AS tagId, tag.EXTERNALID AS tagUuid,"
              + " tag.TENANT_ID AS ownerTenantId, a.SETZENDE_FIRMA_ID AS settingFirmId"
              + " FROM TASK_TAG_ASSIGNMENT a"
              + " JOIN TASK_TAG tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID <> 0"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId"
              + " AND a.TASK_ID IN (:taskIds)",
      mssql =
          "SELECT a.TASK_ID AS taskId, a.TAG_ID AS tagId, tag.EXTERNALID AS tagUuid,"
              + " tag.TENANT_ID AS ownerTenantId, a.SETZENDE_FIRMA_ID AS settingFirmId"
              + " FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
              + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID <> 0"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId"
              + " AND a.TASK_ID IN (:taskIds)")
  List<GroupTagAssignmentRow> findGroupTagRowsByTaskIds(@Param("taskIds") Collection<Long> taskIds);

  /**
   * Liefert die verschiedenen Eigentuemer ({@code TASK_TAG.TENANT_ID}) der Verbund-Tags, die an
   * aktiven Zuordnungen des aktiven Mandanten haengen (Intake #153, Thema 4). Grundlage der
   * Archivsuche: aus dieser kleinen Menge bestimmt der Service in Java (graphbasiert, {@code
   * TagVisibilityPolicy}), welche Eigentuemer fuer den aktiven Mandanten sichtbar sind, und gibt
   * sie an {@code TaskKeysetQueryRepository#findArchiveSearchPage}.
   *
   * <p>Wie {@link #findGroupTagRowsByTaskIds}: Assignment-Seite tenant-scoped ({@code a.TENANT_ID =
   * :tenantId}), ohne Statusfilter auf {@code tag}; globale Tags sind nicht enthalten. Die Menge
   * ist durch die Zahl der Verbuende begrenzt (ein Eigentuemer je Konzern), nicht durch die der
   * Tags.
   *
   * @return Eigentuemer-IDs der Verbund-Tags, die der aktive Mandant aktiv zugeordnet hat
   */
  @NovaQuery(
      value =
          "SELECT DISTINCT tag.TENANT_ID FROM TASK_TAG_ASSIGNMENT a"
              + " JOIN TASK_TAG tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID <> 0"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId",
      mssql =
          "SELECT DISTINCT tag.TENANT_ID FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
              + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID <> 0"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID = :tenantId")
  List<Long> findGroupTagOwnerIds();

  /**
   * Liefert die verschiedenen Eigentuemer ({@code TASK_TAG.TENANT_ID}) der Verbund-Tags, die an
   * aktiven Zuordnungen der fremden Aufgaben des Nutzers haengen (Intake #153, Thema 5 Teil 2):
   * Aufgaben der Eigentuemer-Mandanten {@code foreignOwnerIds}, an denen der Nutzer des aktiven
   * Mandanten eine aktive fremde PERSON-Zeile hat (wie {@code FOREIGN_READ_MEMBER} der
   * Archivsuche). Grundlage der Tag-Regel im fremden Zweig von {@code
   * TaskKeysetQueryRepository#findArchiveSearchPage}: aus dieser kleinen Menge bestimmt der Service
   * in Java, welche Eigentuemer der Kontext-Mandant und welche der jeweilige Aufgaben-Mandant
   * sieht.
   *
   * <p>Der aktive Mandant selbst ist ausgeschlossen (seine Zuordnungen liefert {@link
   * #findGroupTagOwnerIds}); globale Tags sind nicht enthalten. Die Menge ist durch die Zahl der
   * Verbuende begrenzt, die Liste {@code foreignOwnerIds} durch die Zahl der Eigentuemer-Mandanten
   * mit fremder Beteiligung des Nutzers.
   *
   * @param userRef UUID des Nutzers
   * @param foreignOwnerIds laufende und beendete Eigentuemer-Mandanten (Sentinel {@code -1})
   * @return Eigentuemer-IDs der Verbund-Tags an den fremden Aufgaben des Nutzers
   */
  @NovaQuery(
      value =
          "SELECT DISTINCT tag.TENANT_ID FROM TASK_TAG_ASSIGNMENT a"
              + " JOIN TASK_TAG tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID <> 0"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID IN (:foreignOwnerIds)"
              + " AND a.TENANT_ID <> :tenantId"
              + " AND EXISTS (SELECT 1 FROM TASK_PARTICIPANT pm"
              + " WHERE pm.TASK_ID = a.TASK_ID AND pm.PARTICIPANT_REF = :userRef"
              + " AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + " AND pm.TENANT_ID = a.TENANT_ID AND pm.PARTICIPANT_TENANT_ID = :tenantId)",
      mssql =
          "SELECT DISTINCT tag.TENANT_ID FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
              + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID <> 0"
              + " WHERE a.ENTITY_STATUS = 'ACTIVE' AND a.TENANT_ID IN (:foreignOwnerIds)"
              + " AND a.TENANT_ID <> :tenantId"
              + " AND EXISTS (SELECT 1 FROM [dbo].[TASK_PARTICIPANT] pm"
              + " WHERE pm.TASK_ID = a.TASK_ID AND pm.PARTICIPANT_REF = :userRef"
              + " AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
              + " AND pm.TENANT_ID = a.TENANT_ID AND pm.PARTICIPANT_TENANT_ID = :tenantId)")
  List<Long> findGroupTagOwnerIdsOfForeignTasks(
      @Param("userRef") UUID userRef, @Param("foreignOwnerIds") Collection<Long> foreignOwnerIds);

  /**
   * Zaehlt ALLE aktiven Assignments eines globalen Tags ueber ALLE Mandanten (Intake #138, Slice
   * 138-3): Grundlage der fail-closed DELETE-Pruefung ({@code TagCatalogService.delete}).
   *
   * <p>Bewusst mandantenuebergreifend ({@link GlobalQuery}) und daher OHNE {@code :tenantId}; darf
   * nur im System-Scope ({@code TenantContextHolder.runAsSystem(...)}) laufen. Zaehlt NUR die
   * Anzahl ({@code COUNT(*)}) - keine Fremd-Mandanten- oder PII-Daten verlassen die Query. Ein
   * globaler Tag (Tenant 0) kann von jedem Mandanten referenziert werden; genau deshalb muss der
   * Loesch-Guard mandantenuebergreifend zaehlen, sonst wuerde eine Referenz in einem fremden
   * Mandanten das Loeschen faelschlich erlauben und eine Dangling-Erwartung erzeugen.
   *
   * @param tagId interne ID des Katalog-Tags ({@code TASK_TAG.ID})
   * @return Anzahl aktiver {@code TASK_TAG_ASSIGNMENT}-Zeilen mit diesem {@code TAG_ID} ueber alle
   *     Mandanten
   */
  @NovaQuery(
      value =
          "SELECT COUNT(*) FROM TASK_TAG_ASSIGNMENT"
              + " WHERE TAG_ID = :tagId AND ENTITY_STATUS = 'ACTIVE'",
      mssql =
          "SELECT COUNT(*) FROM [dbo].[TASK_TAG_ASSIGNMENT]"
              + " WHERE TAG_ID = :tagId AND ENTITY_STATUS = 'ACTIVE'")
  @GlobalQuery(
      reason =
          "DELETE-Guard zaehlt aktive Tag-Zuordnungen eines globalen Tags mandantenuebergreifend;"
              + " nur COUNT(*), keine Fremd-Mandanten-/PII-Daten.")
  long countActiveAssignmentsByTagIdAcrossTenants(@Param("tagId") Long tagId);
}
