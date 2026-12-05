package de.brasi.nova.taskmanagement.tag;

import java.util.Optional;

/**
 * Sichtbarkeitsregel fuer Tags nach Eigentuemer (Intake #153, Thema 4 Verbund-Tags, Ebene 2).
 *
 * <p>Ein Tag gehoert entweder dem globalen Katalog ({@link #GLOBAL_OWNER}) oder einem Verbund,
 * vertreten durch eine oberste Mutter ({@code TASK_TAG.TENANT_ID} = {@code PROD_FIRMA.ID}). Ein
 * Verbund-Tag ist fuer eine Firma waehlbar und sichtbar, wenn Eigentuemer und Firma am heutigen
 * Stichtag eine gemeinsame oberste Mutter haben. Seit Thema 6 wertet die Sichtbarkeit einer
 * Zuordnung zusaetzlich die setzende Firma und den Mandanten der Aufgabe aus (Tags auf
 * Dienstleister-Aufgaben).
 */
public interface TagVisibilityPolicy {

  /** Eigentuemer der Tags des globalen Katalogs ({@code TASK_TAG.TENANT_ID = 0}). */
  long GLOBAL_OWNER = 0L;

  /**
   * Ob eine Firma einen Tag des Eigentuemers waehlen (zuordnen, im Katalog sehen) darf.
   *
   * @param ownerTenantId Eigentuemer des Tags ({@code TASK_TAG.TENANT_ID}); 0 = global
   * @param firmId Firma ({@code PROD_FIRMA.ID}), meist der aktive Mandant
   * @return {@code true} fuer globale Tags immer; fuer Verbund-Tags nur bei gemeinsamer oberster
   *     Mutter; {@code false}, wenn die Verbund-Projektion nicht verfuegbar ist
   */
  boolean isSelectable(long ownerTenantId, long firmId);

  /**
   * Ob eine bestehende Tag-Zuordnung fuer die betrachtende Firma sichtbar ist (Intake #153, Thema
   * 6).
   *
   * <p>Globale Tags sind immer sichtbar. Eine Verbund-Zuordnung (Eigentuemer O, setzende Firma S)
   * auf einer Aufgabe des Mandanten T ist fuer den Betrachter V sichtbar, wenn {@code
   * isSelectable(O, V) || (S == T && isSelectable(O, T))}: der Betrachter sieht Tags seines eigenen
   * Verbunds, und ein fremder Teilnehmer sieht zusaetzlich die Verbund-Tags, die der Mandant der
   * Aufgabe selbst gesetzt hat und noch sehen darf. Fuer {@code V == T} (eigener Pfad, Inbox,
   * Archiv) ist das genau {@link #isSelectable} mit dem Betrachter.
   *
   * @param ownerTenantId Eigentuemer des Tags; 0 = global
   * @param settingFirmId Firma, die die Zuordnung gesetzt hat ({@code SETZENDE_FIRMA_ID}); bei
   *     Altbestand ohne Wert setzt der Aufrufer den Mandanten der Aufgabe ein
   * @param viewerFirmId betrachtende Firma ({@code PROD_FIRMA.ID})
   * @param taskTenantId Mandant der Aufgabe ({@code TASK.TENANT_ID})
   * @return {@code true}, wenn die Zuordnung angezeigt werden darf
   */
  boolean isAssignmentVisible(
      long ownerTenantId, long settingFirmId, long viewerFirmId, long taskTenantId);

  /**
   * Eigentuemer eines neuen Verbund-Tags, den die angegebene Firma anlegt: ihre oberste(n)
   * Mutter/Muetter am heutigen Stichtag, abgebildet auf {@code PROD_FIRMA.ID}, davon die kleinste
   * ID. Eine Firma ohne Mutter ist selbst oberste Mutter.
   *
   * @param creatingFirmId anlegende Firma ({@code PROD_FIRMA.ID})
   * @return Eigentuemer-ID; leer, wenn Firma oder oberste Mutter nicht aufloesbar sind oder die
   *     Verbund-Projektion nicht verfuegbar ist
   */
  Optional<Long> ownerFor(long creatingFirmId);

  /**
   * Sichtbarkeitsregel fuer EINEN Aufruf (Liste, Anfrage): sie darf die Verbund-Projektion
   * hoechstens einmal lesen und fuer alle Pruefungen des Aufrufs wiederverwenden. Kein Cache ueber
   * den Aufruf hinaus; die Instanz ist nicht thread-sicher und wird nicht aufbewahrt.
   *
   * <p>Die Standardumsetzung liefert die Regel selbst (ohne Wiederverwendung).
   *
   * @return Regel mit gleicher Bedeutung, begrenzt auf den laufenden Aufruf
   */
  default TagVisibilityPolicy scoped() {
    return this;
  }
}
