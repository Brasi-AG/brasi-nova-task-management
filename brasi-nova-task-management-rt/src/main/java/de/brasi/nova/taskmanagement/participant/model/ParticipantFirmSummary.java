package de.brasi.nova.taskmanagement.participant.model;

import de.brasi.nova.taskmanagement.participant.AdmissionReason;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/**
 * Eine fremde Firma, deren aktive Nutzer der eigene Mandant jetzt an Aufgaben beteiligen darf
 * (Intake #153, Thema {@code tm-foreign-participant-picker}).
 *
 * @param firmId UUID der Firma ({@code PROD_FIRMA.EXTERNALID})
 * @param name Firmenname ({@code PROD_FIRMA.NAME}), leer, wenn der Stammsatz keinen Namen hat
 * @param reasons alle Gruende der Zulassung in fester Reihenfolge (PROVIDER vor GROUP)
 */
@Schema(
    name = "ParticipantFirmSummary",
    description =
        "Fremde Firma, deren aktive Benutzer der eigene Mandant jetzt an Aufgaben beteiligen darf.")
public record ParticipantFirmSummary(
    @Schema(
            description =
                "UUID der Firma; als Firmenangabe (participantFirms, assigneeFirms) beim Aufnehmen"
                    + " eines Benutzers dieser Firma zu verwenden.",
            example = "3f6c2a1e-8b4d-4e2f-9a7c-1d2e3f4a5b6c")
        UUID firmId,
    @Schema(
            description = "Name der Firma; null, wenn der Stammsatz keinen Namen hat.",
            nullable = true,
            example = "Muster Handels GmbH")
        String name,
    @ArraySchema(
            arraySchema =
                @Schema(
                    description =
                        "Alle Gruende, aus denen die Firma jetzt beteiligt werden darf:"
                            + " PROVIDER (der eigene Mandant ist ihr Dienstleister), GROUP"
                            + " (gemeinsame oberste Konzernmutter). Nie leer; Reihenfolge"
                            + " PROVIDER vor GROUP."),
            schema = @Schema(implementation = AdmissionReason.class, example = "PROVIDER"))
        List<AdmissionReason> reasons) {}
