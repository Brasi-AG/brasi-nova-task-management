package de.brasi.nova.taskmanagement.participant.model;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * Gewuenschte Beteiligung einer Person ueber genau eine Firma (Thema {@code
 * tm-multi-firm-participation}).
 *
 * <p>Ein Paar aus Person und Firma; mehrere Paare derselben Person beteiligen sie in EINEM Aufruf
 * ueber mehrere Firmen ({@code participantMemberships} in {@link ParticipantAddInput}, {@code
 * assigneeMemberships} in {@link AssigneeUpdateInput}). Die Form (kein {@code null}, Person in der
 * Anfrage genannt) prueft {@link ParticipantFirms#validMemberships}; der Konstruktor wirft nicht.
 *
 * @param userRef UUID der Person (Benutzer-UUID wie in {@code participantIds} und {@code
 *     assignees})
 * @param firmId UUID der Firma der Beteiligung ({@code PROD_FIRMA.EXTERNALID}), auch der Mandant
 *     der Aufgabe
 */
@Schema(
    name = "MembershipTarget",
    description =
        "Gewuenschte Beteiligung einer Person ueber genau eine Firma. Mehrere Eintraege derselben"
            + " Person beteiligen sie in einem Aufruf ueber mehrere Firmen.")
public record MembershipTarget(
    @Schema(
            description =
                "UUID der Person (Benutzer-UUID wie in participantIds und assignees); muss in"
                    + " derselben Anfrage in participantIds bzw. assignees stehen.",
            example = "550e8400-e29b-41d4-a716-446655440000",
            requiredMode = Schema.RequiredMode.REQUIRED)
        UUID userRef,
    @Schema(
            description =
                "UUID der Firma, ueber die die Person beteiligt werden soll (FIRMA.EXTERNALID);"
                    + " Mandant der Aufgabe oder fremde Firma, die eine Aufnahme-Regel zulaesst.",
            example = "770e8400-e29b-41d4-a716-446655440020",
            requiredMode = Schema.RequiredMode.REQUIRED)
        UUID firmId) {}
