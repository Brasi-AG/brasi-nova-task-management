-- Abrufstand liegt im technischen KSF-Mandanten, auch ohne lokale Firma.
-- Deshalb bewusst kein Fremdschluessel auf PROD_FIRMA fuer TENANT_ID.
CREATE TABLE [dbo].[TASK_STAMMDATEN_ABRUF] (
    [ID]               bigint           NOT NULL,
    [ENTITY_STATUS]    nvarchar(255)    NOT NULL DEFAULT ('ACTIVE'),
    [ANGELEGT_VON]     nvarchar(255)    NOT NULL DEFAULT (suser_sname()),
    [AKTUALISIERT_VON] nvarchar(255)    NULL,
    [GELOESCHT_VON]    nvarchar(255)    NULL,
    [ANGELEGT_AM]      datetime2(7)     NOT NULL DEFAULT (getdate()),
    [AKTUALISIERT_AM]  datetime2(7)     NULL,
    [GELOESCHT_AM]     datetime2(7)     NULL,
    [EXTERNALID]       uniqueidentifier NOT NULL DEFAULT (newid()),
    [VERSION]          int              NOT NULL DEFAULT ((1)),
    [TENANT_ID]        bigint           NOT NULL,
    [ART]              nvarchar(20)     NOT NULL,
    [QUELL_REF]        uniqueidentifier NOT NULL,
    [MANDANT_REF]      uniqueidentifier NOT NULL,
    [ABRUFSTART]       datetime2(7)     NOT NULL,
    [ERGEBNIS]         nvarchar(20)     NOT NULL,
    [FEHLERGRUND]      nvarchar(255)    NULL,
    CONSTRAINT [PK_TASK_STAMMDATEN_ABRUF] PRIMARY KEY CLUSTERED ([ID]),
    CONSTRAINT [UQ_TASK_STAMMDATEN_ABRUF_EXTERNALID] UNIQUE ([EXTERNALID]),
    CONSTRAINT [UQ_TASK_STAMMDATEN_ABRUF_QUELLE] UNIQUE ([ART], [QUELL_REF]),
    CONSTRAINT [CK_TASK_STAMMDATEN_ABRUF_ART] CHECK ([ART] IN ('FIRM', 'EMPLOYEE')),
    CONSTRAINT [CK_TASK_STAMMDATEN_ABRUF_ERGEBNIS]
        CHECK ([ERGEBNIS] IN ('APPLIED', 'SKIPPED', 'ERROR', 'CONFLICT'))
)
GO
CREATE NONCLUSTERED INDEX [IX_TASK_STAMMDATEN_ABRUF_FEHLER]
    ON [dbo].[TASK_STAMMDATEN_ABRUF] ([ERGEBNIS], [ART], [QUELL_REF])
GO

-- SQL Server erlaubt im ungefilterten eindeutigen Index nur eine NULL-Nummer.
SET QUOTED_IDENTIFIER ON
SET ANSI_NULLS ON
GO
IF OBJECT_ID(N'[dbo].[PROD_FIRMA]', N'U') IS NOT NULL
   AND EXISTS (
       SELECT 1 FROM sys.indexes
       WHERE object_id = OBJECT_ID(N'[dbo].[PROD_FIRMA]')
         AND name = N'UX_PF_DIAMANT_MANDANT'
         AND has_filter = 0
   )
BEGIN
    DROP INDEX [UX_PF_DIAMANT_MANDANT] ON [dbo].[PROD_FIRMA];
    CREATE UNIQUE NONCLUSTERED INDEX [UX_PF_DIAMANT_MANDANT]
        ON [dbo].[PROD_FIRMA] ([DIAMAND_MANDANT_NR])
        WHERE [DIAMAND_MANDANT_NR] IS NOT NULL;
END
GO
