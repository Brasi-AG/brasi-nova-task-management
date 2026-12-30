/*
 * Copyright (C) 2026 Keel GmbH. Alle Rechte vorbehalten.
 */
package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskDivisionMember;
import de.brasi.nova.taskmanagement.records.summary.TaskDivisionMemberSummary;
import de.brasi.nova.taskmanagement.repository.provider.BaseTaskDivisionMemberQueryProviders;
import io.keel.framework.api.annotation.db.NovaCriteriaQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.repository.InfoRepository;
import io.keel.framework.api.repository.NovaRepository;
import java.util.List;
import org.springframework.data.repository.query.Param;

public interface BaseTaskDivisionMemberRepository extends NovaRepository<TaskDivisionMember>, InfoRepository {

    @Override
    @NovaQuery(
        value    = "SELECT ID AS id, EXTERNALID AS uuid  FROM TASK_ABTEILUNG_MITGLIED WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId",
        postgres = "SELECT \"ID\" AS id, \"EXTERNALID\" AS uuid  FROM \"TASK_ABTEILUNG_MITGLIED\" WHERE \"ENTITY_STATUS\" = 'ACTIVE' AND \"TENANT_ID\" = :tenantId",
        mssql    = "SELECT ID AS id, EXTERNALID AS uuid  FROM dbo.TASK_ABTEILUNG_MITGLIED WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId")
    List<TaskDivisionMemberSummary> findAllInfoSummaries();

    @Override
    @NovaQuery(
        value    = "SELECT ID AS id, EXTERNALID AS uuid  FROM TASK_ABTEILUNG_MITGLIED WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId AND ID = :id",
        postgres = "SELECT \"ID\" AS id, \"EXTERNALID\" AS uuid  FROM \"TASK_ABTEILUNG_MITGLIED\" WHERE \"ENTITY_STATUS\" = 'ACTIVE' AND \"TENANT_ID\" = :tenantId AND \"ID\" = :id",
        mssql    = "SELECT ID AS id, EXTERNALID AS uuid  FROM dbo.TASK_ABTEILUNG_MITGLIED WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId AND ID = :id")
    TaskDivisionMemberSummary findInfoSummary(@Param("id") Long id);

    // --- AUTO-GENERATED FK-FINDER METHODS ---
}
