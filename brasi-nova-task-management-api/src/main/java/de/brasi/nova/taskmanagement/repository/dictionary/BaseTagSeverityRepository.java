/*
 * Copyright (C) 2026 Keel GmbH. Alle Rechte vorbehalten.
 */
package de.brasi.nova.taskmanagement.repository.dictionary;

import de.brasi.nova.taskmanagement.entity.dictionary.TagSeverity;
import de.brasi.nova.taskmanagement.records.summary.dictionary.TagSeveritySummary;
import de.brasi.nova.taskmanagement.repository.provider.dictionary.BaseTagSeverityQueryProviders;
import io.keel.framework.api.annotation.db.NovaCriteriaQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.repository.InfoRepository;
import io.keel.framework.api.repository.NovaDictionaryEntryRepository;
import java.util.List;
import org.springframework.data.repository.query.Param;

public interface BaseTagSeverityRepository extends NovaDictionaryEntryRepository<TagSeverity>, InfoRepository {

    @Override
    @NovaQuery(
        value    = "SELECT ID AS id, EXTERNALID AS uuid , ENTRY_TYPE AS dictionaryEntryType, BEZEICHNUNG AS entry FROM DIC_TAG_SEVERITY WHERE /* NOVA:DICTIONARY_VISIBILITY */ ENTITY_STATUS = 'ACTIVE' AND GUELTIG_VON <= CAST(GETDATE() AS DATE) AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) AND (TENANT_ID = :tenantId OR (:dictPublicGlobal = 1 AND TENANT_ID = 0 AND ENTRY_TYPE = 'SYSTEM_PUBLIC'))",
        postgres = "SELECT \"ID\" AS id, \"EXTERNALID\" AS uuid , \"ENTRY_TYPE\" AS dictionaryEntryType, \"BEZEICHNUNG\" AS entry FROM \"DIC_TAG_SEVERITY\" WHERE /* NOVA:DICTIONARY_VISIBILITY */ \"ENTITY_STATUS\" = 'ACTIVE' AND \"GUELTIG_VON\" <= CURRENT_DATE AND (\"GUELTIG_BIS\" IS NULL OR \"GUELTIG_BIS\" >= CURRENT_DATE) AND (\"TENANT_ID\" = :tenantId OR (:dictPublicGlobal = 1 AND \"TENANT_ID\" = 0 AND \"ENTRY_TYPE\" = 'SYSTEM_PUBLIC'))",
        mssql    = "SELECT ID AS id, EXTERNALID AS uuid , ENTRY_TYPE AS dictionaryEntryType, BEZEICHNUNG AS entry FROM dbo.DIC_TAG_SEVERITY WHERE /* NOVA:DICTIONARY_VISIBILITY */ ENTITY_STATUS = 'ACTIVE' AND GUELTIG_VON <= CAST(GETDATE() AS DATE) AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) AND (TENANT_ID = :tenantId OR (:dictPublicGlobal = 1 AND TENANT_ID = 0 AND ENTRY_TYPE = 'SYSTEM_PUBLIC'))")
    List<TagSeveritySummary> findAllInfoSummaries();

    @Override
    @NovaQuery(
        value    = "SELECT ID AS id, EXTERNALID AS uuid , ENTRY_TYPE AS dictionaryEntryType, BEZEICHNUNG AS entry FROM DIC_TAG_SEVERITY WHERE /* NOVA:DICTIONARY_VISIBILITY */ ENTITY_STATUS = 'ACTIVE' AND GUELTIG_VON <= CAST(GETDATE() AS DATE) AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) AND (TENANT_ID = :tenantId OR (:dictPublicGlobal = 1 AND TENANT_ID = 0 AND ENTRY_TYPE = 'SYSTEM_PUBLIC')) AND ID = :id",
        postgres = "SELECT \"ID\" AS id, \"EXTERNALID\" AS uuid , \"ENTRY_TYPE\" AS dictionaryEntryType, \"BEZEICHNUNG\" AS entry FROM \"DIC_TAG_SEVERITY\" WHERE /* NOVA:DICTIONARY_VISIBILITY */ \"ENTITY_STATUS\" = 'ACTIVE' AND \"GUELTIG_VON\" <= CURRENT_DATE AND (\"GUELTIG_BIS\" IS NULL OR \"GUELTIG_BIS\" >= CURRENT_DATE) AND (\"TENANT_ID\" = :tenantId OR (:dictPublicGlobal = 1 AND \"TENANT_ID\" = 0 AND \"ENTRY_TYPE\" = 'SYSTEM_PUBLIC')) AND \"ID\" = :id",
        mssql    = "SELECT ID AS id, EXTERNALID AS uuid , ENTRY_TYPE AS dictionaryEntryType, BEZEICHNUNG AS entry FROM dbo.DIC_TAG_SEVERITY WHERE /* NOVA:DICTIONARY_VISIBILITY */ ENTITY_STATUS = 'ACTIVE' AND GUELTIG_VON <= CAST(GETDATE() AS DATE) AND (GUELTIG_BIS IS NULL OR GUELTIG_BIS >= CAST(GETDATE() AS DATE)) AND (TENANT_ID = :tenantId OR (:dictPublicGlobal = 1 AND TENANT_ID = 0 AND ENTRY_TYPE = 'SYSTEM_PUBLIC')) AND ID = :id")
    TagSeveritySummary findInfoSummary(@Param("id") Long id);

    // --- AUTO-GENERATED FK-FINDER METHODS ---
}
