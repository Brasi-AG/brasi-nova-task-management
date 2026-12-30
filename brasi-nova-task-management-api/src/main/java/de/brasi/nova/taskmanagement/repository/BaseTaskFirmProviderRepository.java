/*
 * Copyright (C) 2026 Keel GmbH. Alle Rechte vorbehalten.
 */
package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import de.brasi.nova.taskmanagement.records.summary.TaskFirmProviderSummary;
import de.brasi.nova.taskmanagement.repository.provider.BaseTaskFirmProviderQueryProviders;
import io.keel.framework.api.annotation.db.NovaCriteriaQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.repository.InfoRepository;
import io.keel.framework.api.repository.NovaRepository;
import java.util.List;
import org.springframework.data.repository.query.Param;

public interface BaseTaskFirmProviderRepository extends NovaRepository<TaskFirmProvider>, InfoRepository {

    @Override
    @NovaQuery(
        value    = "SELECT ID AS id, EXTERNALID AS uuid  FROM TASK_FIRMA_DIENSTLEISTER WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId",
        postgres = "SELECT \"ID\" AS id, \"EXTERNALID\" AS uuid  FROM \"TASK_FIRMA_DIENSTLEISTER\" WHERE \"ENTITY_STATUS\" = 'ACTIVE' AND \"TENANT_ID\" = :tenantId",
        mssql    = "SELECT ID AS id, EXTERNALID AS uuid  FROM dbo.TASK_FIRMA_DIENSTLEISTER WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId")
    List<TaskFirmProviderSummary> findAllInfoSummaries();

    @Override
    @NovaQuery(
        value    = "SELECT ID AS id, EXTERNALID AS uuid  FROM TASK_FIRMA_DIENSTLEISTER WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId AND ID = :id",
        postgres = "SELECT \"ID\" AS id, \"EXTERNALID\" AS uuid  FROM \"TASK_FIRMA_DIENSTLEISTER\" WHERE \"ENTITY_STATUS\" = 'ACTIVE' AND \"TENANT_ID\" = :tenantId AND \"ID\" = :id",
        mssql    = "SELECT ID AS id, EXTERNALID AS uuid  FROM dbo.TASK_FIRMA_DIENSTLEISTER WHERE ENTITY_STATUS = 'ACTIVE' AND TENANT_ID = :tenantId AND ID = :id")
    TaskFirmProviderSummary findInfoSummary(@Param("id") Long id);

    // --- AUTO-GENERATED FK-FINDER METHODS ---
}
