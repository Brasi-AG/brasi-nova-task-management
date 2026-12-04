package de.brasi.nova.taskmanagement.tag.model;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * Reine OpenAPI-Beschreibung der Antwort von {@code GET /api/v1/group-tags} (Intake #153, Thema 4).
 * Zur Laufzeit liefert der Endpunkt eine {@code List} von {@link TagModel}; diese Klassen
 * beschreiben genau die Wire-Form dieser Liste, werden aber nie instanziiert.
 *
 * <p>Warum eigene Schemas: Das von springdoc erzeugte Schema von {@link TagModel} verweist auf die
 * gemeinsamen Komponenten {@code Links}/{@code Link} und auf die KSF-Felder {@code id}, {@code
 * modelState} und {@code createdAt} ohne Beschreibung, und es beschreibt {@code modelState} als
 * Zeichenkette, obwohl die Antwort ein Objekt ({@code key}, {@code label}, {@code color}, {@code
 * icon}) traegt. Eine Aenderung der gemeinsamen Komponenten wuerde die Fundstellen der
 * Nachbar-Operationen in der Basisliste des OpenAPI-Gates verschieben (Karte {@code
 * task-management/openapi-gate}). Die Pflegeliste ist ein schlichtes JSON-Array ohne {@code
 * _links}; {@code createdAt} und {@code version} gehen nicht ins Wire. Die Feldmenge von {@link
 * Item} haelt {@code GroupTagSchemaTest} deckungsgleich mit {@link TagModel} und dem Beispiel.
 */
public final class GroupTagSchema {

  private GroupTagSchema() {}

  /**
   * Ein Verbund-Tag der Pflegeliste (Wire-Form von {@link TagModel}).
   *
   * @param id externe UUID des Verbund-Tags
   * @param name Tag-Name
   * @param severityCode Schweregrad-CODE oder null
   * @param color UI-Farbe als Hex oder null
   * @param modelState Lebenszyklus-Zustand
   */
  @Schema(name = "GroupTagItem", description = "Verbund-Tag der Pflegeliste.")
  public record Item(
      @Schema(
              description = "Externe UUID des Verbund-Tags.",
              example = "bb0e8400-e29b-41d4-a716-446655440020")
          UUID id,
      @Schema(description = "Tag-Name.", example = "Verbund-Projekt") String name,
      @Schema(
              description =
                  "Schweregrad-CODE des Tags (z.B. PRIMARY, DANGER, WARNING); null bei"
                      + " color-only/neutralem Tag.",
              example = "PRIMARY",
              nullable = true)
          String severityCode,
      @Schema(
              description =
                  "UI-Farbe des Tags als Hex-String (#RRGGBB oder #RGB, normalisiert"
                      + " Grossbuchstaben); null = keine Farbe.",
              example = "#60A5FA",
              nullable = true)
          String color,
      @Schema(
              description =
                  "Lebenszyklus-Zustand des Verbund-Tags; deaktivierte Tags stehen in der Liste.")
          State modelState) {}

  /**
   * Lebenszyklus-Zustand eines Verbund-Tags (Anzeigeform des KSF-Zustands).
   *
   * @param key Zustandsschluessel
   * @param label Anzeigetext
   * @param color Anzeigefarbe
   * @param icon Symbolname
   */
  @Schema(name = "GroupTagState", description = "Lebenszyklus-Zustand in Anzeigeform.")
  public record State(
      @Schema(description = "Zustandsschluessel: ACTIVE oder DEACTIVE.", example = "ACTIVE")
          String key,
      @Schema(description = "Anzeigetext des Zustands.", example = "Aktiv") String label,
      @Schema(description = "Anzeigefarbe des Zustands als Hex-String.", example = "#22c55e")
          String color,
      @Schema(description = "Symbolname des Zustands.", example = "check_circle") String icon) {}
}
