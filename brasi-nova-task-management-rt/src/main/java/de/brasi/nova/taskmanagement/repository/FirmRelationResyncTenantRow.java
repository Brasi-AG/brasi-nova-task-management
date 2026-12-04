package de.brasi.nova.taskmanagement.repository;

import java.util.UUID;

/**
 * Zeile der mandantenuebergreifenden Resync-Liste {@code
 * TaskFirmRelationQueryRepository#findTenantsForResync} (Intake #153, Thema 2): ein Mandant, dessen
 * Verbund-Projektion der Nachtlauf per Gesamtabruf abgleicht. KSF mappt die SQL-Aliase {@code
 * tenantId}/{@code tenantUuid} per Konstruktor (wie {@link DivisionResyncRow}).
 *
 * @param tenantId interne Mandanten-ID ({@code TENANT_ID} des Firmenkopfs oder der Quittung)
 * @param tenantUuid Mandanten-UUID ({@code PROD_FIRMA.EXTERNALID})
 */
public record FirmRelationResyncTenantRow(long tenantId, UUID tenantUuid) {}
