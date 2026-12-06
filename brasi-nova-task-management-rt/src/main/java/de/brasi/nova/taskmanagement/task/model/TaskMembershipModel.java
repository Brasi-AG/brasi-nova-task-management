package de.brasi.nova.taskmanagement.task.model;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * Beteiligung einer Person an einer Aufgabe ueber genau eine Firma (Thema {@code
 * tm-foreign-participant-picker}, Teil B).
 *
 * <p>Ein Eintrag je Beteiligungszeile: steht eine Person ueber zwei Firmen in der Aufgabe (z. B.
 * ueber den Mandanten der Aufgabe und eine betreute Firma), hat sie zwei Eintraege. {@code firmId}
 * ist der Wert fuer {@code DELETE /api/v1/tasks/{id}/participants/{userId}?firmId=}, mit dem genau
 * diese Zeile entfernt wird.
 *
 * @param userRef UUID der Person (Benutzer-UUID wie in {@code participantIds} und {@code
 *     assignees})
 * @param firmId UUID der Firma der Beteiligung ({@code PROD_FIRMA.EXTERNALID}); {@code null} nur,
 *     wenn die Firma im Firmenstamm fehlt
 * @param firmName Name der Firma oder {@code null}, wenn der Firmenstamm keinen Namen hat
 * @param assignee ob die Person ueber diese Firma zustaendig ist
 */
@Schema(
    description =
        "Beteiligung einer Person an der Aufgabe ueber genau eine Firma. Ein Eintrag je"
            + " Beteiligungszeile; eine Person, die ueber zwei Firmen beteiligt ist, hat zwei"
            + " Eintraege.")
public record TaskMembershipModel(
    @Schema(
            description =
                "UUID der Person (Benutzer-UUID wie in participantIds und assignees); Wert fuer"
                    + " userId in DELETE /api/v1/tasks/{id}/participants/{userId}.",
            example = "550e8400-e29b-41d4-a716-446655440000")
        UUID userRef,
    @Schema(
            description =
                "UUID der Firma, ueber die die Person beteiligt ist (Mandant der Aufgabe oder"
                    + " fremde Firma). Wert fuer firmId in DELETE"
                    + " /api/v1/tasks/{id}/participants/{userId}?firmId=, um genau diese"
                    + " Beteiligung zu entfernen. null nur, wenn die Firma im Firmenstamm fehlt.",
            example = "770e8400-e29b-41d4-a716-446655440020",
            nullable = true)
        UUID firmId,
    @Schema(
            description = "Name der Firma oder null, wenn der Firmenstamm keinen Namen fuehrt.",
            example = "Muster Steuerberatung GmbH",
            nullable = true)
        String firmName,
    @Schema(
            description =
                "Ob die Person ueber diese Firma zustaendig ist (Zustaendige wie in assignees).",
            example = "true")
        boolean assignee) {}
