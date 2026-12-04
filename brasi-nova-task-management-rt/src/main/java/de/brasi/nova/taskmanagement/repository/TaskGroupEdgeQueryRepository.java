package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/**
 * KSF-Repository der Konzern-Kanten ({@code TASK_KONZERN_KANTE}, Intake #153, Thema 2). Dieselbe
 * Kante kann in mehreren Mandanten liegen (je Mandant der beobachtenden Firma). Mandantengebunden
 * ueber {@code :tenantId} sind {@link #findTouchingFirm} und {@link #findByEdgeRef}; {@link
 * #findAllForGraph} und {@link #findAllByEdgeRef} sind {@code @GlobalQuery} und laufen nur unter
 * {@code runAsSystem}.
 */
public interface TaskGroupEdgeQueryRepository extends BaseTaskGroupEdgeRepository {

  /**
   * Alle Kanten-Zeilen aller Mandanten in jedem Status: Grundlage des {@code CorporateGroupGraph}
   * (Auswahl der neuesten Zeile je Kante, Gueltigkeit beim Lesen).
   *
   * @return alle Zeilen, nach Kante und ID sortiert
   */
  @GlobalQuery(
      reason =
          "Konzern-Graph: Verbuende reichen ueber Mandantengrenzen; Lesen der obersten Mutter und"
              + " Zykluspruefung vor dem Schreiben brauchen alle Kanten.")
  @NovaQuery(
      value = "SELECT * FROM TASK_KONZERN_KANTE ORDER BY KANTE_REF, ID",
      mssql = "SELECT * FROM [dbo].[TASK_KONZERN_KANTE] ORDER BY KANTE_REF, ID")
  List<TaskGroupEdge> findAllForGraph();

  /**
   * Kanten des Kontext-Mandanten, an denen die Firma als Mutter oder Tochter haengt, in jedem
   * Status.
   *
   * @param firmRef UUID der Firma in application
   * @return die Zeilen, nach Kante sortiert
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_KONZERN_KANTE WHERE TENANT_ID = :tenantId"
              + " AND (MUTTER_REF = :firmRef OR TOCHTER_REF = :firmRef) ORDER BY KANTE_REF",
      mssql =
          "SELECT * FROM [dbo].[TASK_KONZERN_KANTE] WHERE TENANT_ID = :tenantId"
              + " AND (MUTTER_REF = :firmRef OR TOCHTER_REF = :firmRef) ORDER BY KANTE_REF")
  List<TaskGroupEdge> findTouchingFirm(@Param("firmRef") UUID firmRef);

  /**
   * Liest und sperrt die Zeile einer Kante im Kontext-Mandanten bis zum Ende der Transaktion, in
   * jedem Status. Die Sperre ({@code UPDLOCK, HOLDLOCK} auf {@code (TENANT_ID, KANTE_REF)})
   * serialisiert die Abrufe beider Endpunkte derselben Kante, auch bei der Erstanlage.
   *
   * @param edgeRef UUID der Kante in application
   * @return die gesperrte Zeile, leer, wenn die Kante im Mandanten nie gesehen wurde
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_KONZERN_KANTE WHERE TENANT_ID = :tenantId"
              + " AND KANTE_REF = :edgeRef",
      mssql =
          "SELECT * FROM [dbo].[TASK_KONZERN_KANTE] WITH (UPDLOCK, HOLDLOCK)"
              + " WHERE TENANT_ID = :tenantId AND KANTE_REF = :edgeRef")
  Optional<TaskGroupEdge> findByEdgeRef(@Param("edgeRef") UUID edgeRef);

  /**
   * Alle Zeilen einer Kante in allen Mandanten, in jedem Status. Das Kanten-Signal bestimmt damit
   * die Endpunkte (Mutter und Tochter stehen nicht in den Headern).
   *
   * @param edgeRef UUID der Kante in application
   * @return die Zeilen, nach Mandant sortiert; leer, wenn die Kante nirgends bekannt ist
   */
  @GlobalQuery(
      reason =
          "Kanten-Signal: Mutter und Tochter der Kante stehen nur in der lokalen Projektion, in"
              + " beliebigen Mandanten; liefert nur die Endpunkte, danach runWithTenant je Firma.")
  @NovaQuery(
      value = "SELECT * FROM TASK_KONZERN_KANTE WHERE KANTE_REF = :edgeRef ORDER BY TENANT_ID",
      mssql =
          "SELECT * FROM [dbo].[TASK_KONZERN_KANTE] WHERE KANTE_REF = :edgeRef ORDER BY TENANT_ID")
  List<TaskGroupEdge> findAllByEdgeRef(@Param("edgeRef") UUID edgeRef);
}
