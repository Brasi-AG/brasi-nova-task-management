-- =============================================================================
-- V20: Empfaengermandant RECIPIENT_TENANT_ID an TASK_REMINDER_RECEIPT (Intake #153)
-- =============================================================================
-- Zweck: die DUE-Quittung kannte bisher keinen Empfaengermandanten. Dieselbe
-- Person (UUID) als fremde Teilnehmerin in Firma X und Y erhielt deshalb nur
-- eine Faelligkeitserinnerung; die zweite scheiterte am Unique-Schluessel.
-- Neu gilt die Quittung je (Mandant der Aufgabe, Aufgabe, Empfaengermandant,
-- Empfaenger, Faelligkeitstag).
--
-- Spalte: bigint NOT NULL, kein Fremdschluessel (wie PARTICIPANT_TENANT_ID an
-- TASK_PARTICIPANT). Eigene Assignees tragen den Mandanten D der Aufgabe,
-- fremde Assignees ihre Firma X.
--
-- Altbestand: RECIPIENT_TENANT_ID = TENANT_ID der Aufgabe. Fremde DUE gibt es
-- erst seit PR #61; aeltere Zeilen sind exakt D, juengere fremde Quittungen
-- sind aus der UUID nicht eindeutig zuordenbar. Eine Quittung wirkt nur am
-- Faelligkeitstag selbst; schlimmstenfalls entsteht am Migrationstag ein
-- zweites DUE in X, verloren geht nichts.
--
-- Unique: UQ_TASK_REMINDER_IDEMPOTENZ behaelt den Namen und umfasst neu
-- (TENANT_ID, TASK_ID, RECIPIENT_TENANT_ID, RECIPIENT_REF, OCCURRENCE_DATE).
--
-- Idempotent: die Spalte wird nur angelegt, wenn sie fehlt; der Backfill
-- schreibt nur leere Werte; der Unique-Schluessel wird nur neu angelegt, wenn
-- er RECIPIENT_TENANT_ID noch nicht enthaelt. Das GO zwischen ALTER und UPDATE
-- ist Pflicht, weil SQL Server den Batch vor dem Anlegen der Spalte kompiliert.
-- Nova-Basisspalten bleiben unveraendert. V1..V19 bleiben unangetastet
-- (Flyway-Checksum).
-- =============================================================================

SET QUOTED_IDENTIFIER ON;
SET ANSI_NULLS ON;
GO

IF COL_LENGTH(N'dbo.TASK_REMINDER_RECEIPT', N'RECIPIENT_TENANT_ID') IS NULL
    ALTER TABLE [dbo].[TASK_REMINDER_RECEIPT] ADD [RECIPIENT_TENANT_ID] bigint NULL;
GO

-- Backfill: Altbestand erhaelt den Mandanten der Aufgabe
UPDATE [dbo].[TASK_REMINDER_RECEIPT]
SET [RECIPIENT_TENANT_ID] = [TENANT_ID]
WHERE [RECIPIENT_TENANT_ID] IS NULL;
GO

ALTER TABLE [dbo].[TASK_REMINDER_RECEIPT] ALTER COLUMN [RECIPIENT_TENANT_ID] bigint NOT NULL;
GO

-- Unique-Schluessel auf fuenf Spalten umstellen (Name bleibt)
IF NOT EXISTS (SELECT 1 FROM sys.indexes i
    JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
    JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
    WHERE i.object_id = OBJECT_ID(N'dbo.TASK_REMINDER_RECEIPT')
      AND i.name = N'UQ_TASK_REMINDER_IDEMPOTENZ' AND c.name = N'RECIPIENT_TENANT_ID')
BEGIN
    IF EXISTS (SELECT 1 FROM sys.key_constraints WHERE name = N'UQ_TASK_REMINDER_IDEMPOTENZ'
               AND parent_object_id = OBJECT_ID(N'dbo.TASK_REMINDER_RECEIPT'))
        ALTER TABLE [dbo].[TASK_REMINDER_RECEIPT] DROP CONSTRAINT [UQ_TASK_REMINDER_IDEMPOTENZ];
    ALTER TABLE [dbo].[TASK_REMINDER_RECEIPT] ADD CONSTRAINT [UQ_TASK_REMINDER_IDEMPOTENZ]
        UNIQUE ([TENANT_ID], [TASK_ID], [RECIPIENT_TENANT_ID], [RECIPIENT_REF], [OCCURRENCE_DATE]);
END
GO
