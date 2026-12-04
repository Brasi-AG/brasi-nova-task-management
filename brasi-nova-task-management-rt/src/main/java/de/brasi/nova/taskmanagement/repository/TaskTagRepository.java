package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskTag;
import io.keel.framework.api.annotation.db.DictionaryVisibilityExempt;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import java.util.List;
import java.util.Optional;
import org.springframework.data.repository.query.Param;

/**
 * Handgeschriebene Erweiterung des generierten {@link BaseTaskTagRepository} mit Tag-spezifischen
 * Abfragen.
 *
 * <p>Kein {@code tenantId}-Parameter: {@code :tenantId} wird automatisch vom KSF-{@code
 * NovaQueryTenantValidator} aus dem {@code TenantContextHolder} gebunden. Da Tags global sind
 * (TENANT_ID=0), muss der Aufrufer den globalen Scope per {@code
 * TenantContextHolder.runWithTenant(TenantInfo.global(), ...)} setzen.
 */
public interface TaskTagRepository extends BaseTaskTagRepository {

  /**
   * Liefert alle aktiven, aktuell gueltigen Tags des globalen Katalogs.
   *
   * <p>Eigener Methodenname (nicht {@code findAllActive}) notwendig, da {@code findAllActive} im
   * Basis-Interface {@link io.keel.framework.api.repository.NovaDictionaryEntryRepository} als
   * Criteria-Query vorbelegt ist und {@code @NovaQuery} dort nicht greift (KSF bevorzugt die
   * Criteria-Implementierung bei gleichem Methodennamen).
   *
   * <p>Filtert auf {@code ENTITY_STATUS='ACTIVE'}, vollstaendiges Gueltigkeitspruedikat (F-P2c:
   * {@code GUELTIG_VON <= CAST(GETDATE() AS DATE)} verhindert future-dated Tags; {@code GUELTIG_BIS
   * >= CAST(GETDATE() AS DATE)} nutzt Datumsvergleich statt datetime) und den gebundenen {@code
   * :tenantId} (= 0 im globalen Scope).
   *
   * @return Liste aller aktiven Tags, nach BEZEICHNUNG sortiert
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_TAG "
              + "WHERE /* NOVA:DICTIONARY_VISIBILITY */ "
              + "ENTITY_STATUS = 'ACTIVE' "
              + "AND GUELTIG_VON <= CAST(GETDATE() AS DATE) "
              + "AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) "
              + "AND TENANT_ID = :tenantId "
              + "ORDER BY BEZEICHNUNG",
      mssql =
          "SELECT * FROM [dbo].[TASK_TAG] "
              + "WHERE /* NOVA:DICTIONARY_VISIBILITY */ "
              + "ENTITY_STATUS = 'ACTIVE' "
              + "AND GUELTIG_VON <= CAST(GETDATE() AS DATE) "
              + "AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) "
              + "AND TENANT_ID = :tenantId "
              + "ORDER BY BEZEICHNUNG")
  List<TaskTag> findAllValidAndActive();

  /**
   * Laedt einen aktiven, aktuell gueltigen Tag anhand seiner externen UUID (F-P1).
   *
   * <p>Gibt {@code empty} zurueck wenn der Tag nicht existiert, inaktiv ist oder ausserhalb der
   * Gueltigkeit liegt. Wird in {@code TaskCommandService.patch} fuer die Tag-UUID-Aufloesung
   * verwendet, damit inaktive/abgelaufene Tags zum HTTP-400-Fehler fuehren (R-PATCH).
   *
   * @param externalId externe UUID als String
   * @return Optional mit dem Tag, oder empty wenn nicht aktiv/gueltig
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_TAG "
              + "WHERE /* NOVA:DICTIONARY_VISIBILITY */ "
              + "ENTITY_STATUS = 'ACTIVE' "
              + "AND GUELTIG_VON <= CAST(GETDATE() AS DATE) "
              + "AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) "
              + "AND TENANT_ID = :tenantId "
              + "AND EXTERNALID = :externalId",
      mssql =
          "SELECT * FROM [dbo].[TASK_TAG] "
              + "WHERE /* NOVA:DICTIONARY_VISIBILITY */ "
              + "ENTITY_STATUS = 'ACTIVE' "
              + "AND GUELTIG_VON <= CAST(GETDATE() AS DATE) "
              + "AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) "
              + "AND TENANT_ID = :tenantId "
              + "AND EXTERNALID = :externalId")
  Optional<TaskTag> findActiveByUuid(String externalId);

  /**
   * Laedt einen Tag per UUID ueber alle Eigentuemer (global und Verbund), unabhaengig vom Status
   * (Intake #153, Thema 4). Grundlage der Verbund-Tag-Pflege: Eigentuemer und Status prueft der
   * Aufrufer selbst.
   *
   * <p>Bewusst mandantenuebergreifend ({@link GlobalQuery}) ohne {@code :tenantId} und ohne
   * Dictionary-Sichtbarkeitsmarker; nur unter {@code TenantContextHolder.runAsSystem(...)}.
   *
   * @param externalId externe UUID als String
   * @return Optional mit dem Tag, leer wenn unbekannt
   */
  @NovaQuery(
      value = "SELECT * FROM TASK_TAG WHERE EXTERNALID = :externalId",
      mssql = "SELECT * FROM [dbo].[TASK_TAG] WHERE EXTERNALID = :externalId")
  @GlobalQuery(
      reason =
          "Verbund-Tags gehoeren einer obersten Mutter, nicht dem aktiven Mandanten; Eigentuemer-"
              + " und Rechtepruefung erfolgt im Aufrufer (GroupTagPermission).")
  @DictionaryVisibilityExempt(
      reason = "Sichtbarkeit nach Verbund prueft TagVisibilityPolicy, nicht der Mandanten-Marker.")
  Optional<TaskTag> findAnyByUuidAcrossOwners(@Param("externalId") String externalId);

  /**
   * Laedt einen aktiven, aktuell gueltigen Tag per UUID ueber alle Eigentuemer (global und
   * Verbund), Intake #153, Thema 4. Grundlage der Zuordnung: ob der Tag fuer die Firma waehlbar
   * ist, prueft der Aufrufer per {@code TagVisibilityPolicy}.
   *
   * <p>Bewusst mandantenuebergreifend ({@link GlobalQuery}) ohne {@code :tenantId} und ohne
   * Dictionary-Sichtbarkeitsmarker; nur unter {@code TenantContextHolder.runAsSystem(...)}.
   *
   * @param externalId externe UUID als String
   * @return Optional mit dem Tag, leer wenn unbekannt, nicht aktiv oder nicht gueltig
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_TAG "
              + "WHERE ENTITY_STATUS = 'ACTIVE' "
              + "AND GUELTIG_VON <= CAST(GETDATE() AS DATE) "
              + "AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) "
              + "AND EXTERNALID = :externalId",
      mssql =
          "SELECT * FROM [dbo].[TASK_TAG] "
              + "WHERE ENTITY_STATUS = 'ACTIVE' "
              + "AND GUELTIG_VON <= CAST(GETDATE() AS DATE) "
              + "AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) "
              + "AND EXTERNALID = :externalId")
  @GlobalQuery(
      reason =
          "Zuordnung von Verbund-Tags: der Tag gehoert einer obersten Mutter, nicht dem aktiven"
              + " Mandanten; Waehlbarkeit prueft der Aufrufer (TagVisibilityPolicy).")
  @DictionaryVisibilityExempt(
      reason = "Sichtbarkeit nach Verbund prueft TagVisibilityPolicy, nicht der Mandanten-Marker.")
  Optional<TaskTag> findActiveByUuidAcrossOwners(@Param("externalId") String externalId);

  /**
   * Laedt einen Tag per interner ID ueber alle Eigentuemer (global und Verbund), unabhaengig vom
   * Status (Intake #153, Thema 4). Grundlage der Zuordnungspflege: der Eigentuemer einer
   * bestehenden Zuordnung entscheidet ueber deren Sichtbarkeit ({@code TagVisibilityPolicy}).
   *
   * <p>Bewusst mandantenuebergreifend ({@link GlobalQuery}) ohne {@code :tenantId} und ohne
   * Dictionary-Sichtbarkeitsmarker; nur unter {@code TenantContextHolder.runAsSystem(...)}.
   *
   * @param id interne Tag-ID ({@code TASK_TAG.ID})
   * @return Optional mit dem Tag, leer wenn unbekannt
   */
  @NovaQuery(
      value = "SELECT * FROM TASK_TAG WHERE ID = :id",
      mssql = "SELECT * FROM [dbo].[TASK_TAG] WHERE ID = :id")
  @GlobalQuery(
      reason =
          "Zuordnungen koennen Verbund-Tags tragen, die einer obersten Mutter gehoeren; die"
              + " Sichtbarkeit prueft der Aufrufer (TagVisibilityPolicy).")
  @DictionaryVisibilityExempt(
      reason = "Sichtbarkeit nach Verbund prueft TagVisibilityPolicy, nicht der Mandanten-Marker.")
  Optional<TaskTag> findAnyByIdAcrossOwners(@Param("id") Long id);

  /**
   * Liest die Zeile eines Tags per interner ID ueber alle Eigentuemer, in jedem Status, und sperrt
   * sie bis zum Ende der umgebenden Transaktion (Intake #153, Thema 4). Auf MSSQL nimmt {@code
   * UPDLOCK, ROWLOCK} eine Update-Sperre auf genau diese Zeile: sie wartet auf jede offene Sperre
   * der Zeile und haelt jeden zweiten Sperrer bis zum Commit auf; der Hinweis wirkt auch unter
   * {@code READ_COMMITTED_SNAPSHOT}, wo ein gewoehnlicher SELECT nicht wartet.
   *
   * <p>Serialisiert das Loeschen eines Verbund-Tags mit dem Anlegen einer Zuordnung: wer die Sperre
   * zuerst haelt, laesst den anderen warten; dieser liest danach den festgeschriebenen Stand.
   * Aufrufer pruefen den Status am gelieferten, gesperrten Stand erneut. Nur in einer
   * {@code @Transactional}-Methode und nur unter {@code TenantContextHolder.runAsSystem(...)}
   * aufrufen.
   *
   * @param id interne Tag-ID ({@code TASK_TAG.ID})
   * @return Optional mit dem gesperrten Tag, leer wenn unbekannt
   */
  @NovaQuery(
      value = "SELECT * FROM TASK_TAG WHERE ID = :id",
      mssql = "SELECT * FROM [dbo].[TASK_TAG] WITH (UPDLOCK, ROWLOCK) WHERE ID = :id")
  @GlobalQuery(
      reason =
          "Sperre auf einen Verbund-Tag, der einer obersten Mutter gehoert; Loeschen und Zuordnen"
              + " serialisieren mandantenuebergreifend, die Sichtbarkeit prueft der Aufrufer.")
  @DictionaryVisibilityExempt(
      reason = "Sichtbarkeit nach Verbund prueft TagVisibilityPolicy, nicht der Mandanten-Marker.")
  Optional<TaskTag> lockByIdAcrossOwners(@Param("id") Long id);

  /**
   * Liefert alle Verbund-Tags ({@code TENANT_ID <> 0}) im Status {@code ACTIVE} oder {@code
   * DEACTIVE}, ueber alle Eigentuemer (Intake #153, Thema 4). Filter auf den Verbund des aktiven
   * Mandanten erfolgt im Aufrufer per {@code TagVisibilityPolicy}.
   *
   * <p>Bewusst mandantenuebergreifend ({@link GlobalQuery}) ohne {@code :tenantId} und ohne
   * Dictionary-Sichtbarkeitsmarker; nur unter {@code TenantContextHolder.runAsSystem(...)}.
   *
   * @return Verbund-Tags, nach BEZEICHNUNG sortiert
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_TAG "
              + "WHERE TENANT_ID <> 0 "
              + "AND ENTITY_STATUS IN ('ACTIVE', 'DEACTIVE') "
              + "ORDER BY BEZEICHNUNG",
      mssql =
          "SELECT * FROM [dbo].[TASK_TAG] "
              + "WHERE TENANT_ID <> 0 "
              + "AND ENTITY_STATUS IN ('ACTIVE', 'DEACTIVE') "
              + "ORDER BY BEZEICHNUNG")
  @GlobalQuery(
      reason =
          "Verbund-Tags liegen bei der obersten Mutter in fremden Mandanten; Filter auf den"
              + " Verbund des aktiven Mandanten erfolgt im Aufrufer (TagVisibilityPolicy).")
  @DictionaryVisibilityExempt(
      reason = "Sichtbarkeit nach Verbund prueft TagVisibilityPolicy, nicht der Mandanten-Marker.")
  List<TaskTag> findAllGroupTags();
}
