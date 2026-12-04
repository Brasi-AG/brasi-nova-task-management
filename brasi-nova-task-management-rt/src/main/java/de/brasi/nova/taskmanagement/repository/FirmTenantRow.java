package de.brasi.nova.taskmanagement.repository;

import java.util.UUID;

/**
 * Zeile der mandantenuebergreifenden Abfrage {@code
 * TaskFirmRelationQueryRepository#findTenantsOfFirms} (Intake #153, Thema 2): eine Firma mit dem
 * Mandanten, in dem ihr Kopf projiziert ist. KSF mappt die SQL-Aliase {@code tenantId}/{@code
 * tenantUuid}/{@code firmRef} per Konstruktor (wie {@link DivisionResyncRow}).
 *
 * @param tenantId interne Mandanten-ID ({@code TENANT_ID} des Kopfs)
 * @param tenantUuid Mandanten-UUID ({@code PROD_FIRMA.EXTERNALID})
 * @param firmRef UUID der Firma in application ({@code FIRMA_REF})
 */
public record FirmTenantRow(long tenantId, UUID tenantUuid, UUID firmRef) {}
