-- Identity-Zugehoerigkeiten; die eindeutige Stammzeile in PROD_BENUTZER bleibt unveraendert.
CREATE TABLE [dbo].[TASK_PERSON_FIRMA] (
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
    [PERSON_REF]       uniqueidentifier NOT NULL,
    [ABGERUFEN_AM]     datetime2(7)     NOT NULL,
    CONSTRAINT [PK_TASK_PERSON_FIRMA] PRIMARY KEY CLUSTERED ([ID]),
    CONSTRAINT [UQ_TASK_PERSON_FIRMA_EXTERNALID] UNIQUE ([EXTERNALID]),
    CONSTRAINT [UQ_TASK_PERSON_FIRMA_PERSON] UNIQUE ([PERSON_REF], [TENANT_ID]),
    CONSTRAINT [FK_TASK_PERSON_FIRMA_Firma] FOREIGN KEY ([TENANT_ID])
        REFERENCES [dbo].[PROD_FIRMA] ([ID])
)
GO
CREATE NONCLUSTERED INDEX [IX_TASK_PERSON_FIRMA_FIRMA]
    ON [dbo].[TASK_PERSON_FIRMA] ([TENANT_ID], [PERSON_REF])
GO
-- Namensaufloesung bestehender Beteiligungen ueber die global eindeutige Personen-UUID.
CREATE NONCLUSTERED INDEX [IX_TASK_PARTICIPANT_PERSON]
    ON [dbo].[TASK_PARTICIPANT] ([PARTICIPANT_REF], [PARTICIPANT_TENANT_ID])
    INCLUDE ([TENANT_ID], [PARTICIPANT_KIND])
GO
