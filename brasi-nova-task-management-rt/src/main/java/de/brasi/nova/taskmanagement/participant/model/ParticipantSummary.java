package de.brasi.nova.taskmanagement.participant.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * Kompakte Zusammenfassung eines Teilnehmer-Benutzers.
 *
 * @param userRef externe UUID des Benutzers (PROD_BENUTZER.EXTERNALID)
 * @param loginName Login-Name (PROD_BENUTZER.LOGIN_NAME)
 * @param fullName vollstaendiger Anzeigename (PROD_BENUTZER.VOLLER_NAME)
 * @param firmId UUID der Firma des Benutzers (PROD_FIRMA.EXTERNALID); in der Kandidatensuche immer
 *     gesetzt, sonst {@code null} und nicht serialisiert (Intake #153)
 */
public record ParticipantSummary(
    @Schema(
            description =
                "Externe Benutzer-UUID; Referenz fuer assignees, participants, Uebergabe und"
                    + " mentions.",
            example = "550e8400-e29b-41d4-a716-446655440000")
        UUID userRef,
    @Schema(
            description = "Login-Name des Benutzers (i.d.R. die Mailadresse).",
            example = "max.mustermann@example.com")
        String loginName,
    @Schema(
            description = "Anzeigename des Benutzers; zur Anzeige und Sortierung im Frontend.",
            example = "Max Mustermann")
        String fullName,
    @Schema(
            description =
                "UUID der Firma des Benutzers. In der Kandidatensuche (GET"
                    + " /api/v1/tasks/participants) immer gesetzt: ohne firmId der eigene"
                    + " Mandant, mit firmId die gewaehlte Firma. Ist sie nicht der eigene"
                    + " Mandant, beim Aufnehmen als Firmenangabe (participantFirms,"
                    + " assigneeFirms) zu diesem userRef mitgeben. An anderen Stellen fehlt das"
                    + " Feld.",
            example = "3f6c2a1e-8b4d-4e2f-9a7c-1d2e3f4a5b6c",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        @JsonInclude(JsonInclude.Include.NON_NULL)
        UUID firmId) {}
