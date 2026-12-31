package de.brasi.nova.taskmanagement.repository;

import java.util.UUID;

/** Ausschliesslich oeffentliche UUIDs fuer den Nachtlauf, ohne Namen oder Login. */
public record MasterDataResyncRow(UUID tenantRef, UUID sourceRef) {}
