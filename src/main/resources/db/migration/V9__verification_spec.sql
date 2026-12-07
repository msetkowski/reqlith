-- Verification specs: one SpecTest document per row, covering the project's requirements. Not part of snapshots:
-- they always refer to the latest working copy, so changing one never changes the project's state or its versions.
-- (V9: V8 is the baseline relevance migration.)
create table verification_spec (
    id            uniqueidentifier not null primary key,
    project_id    uniqueidentifier not null references project (id) on delete cascade,
    spec_key      nvarchar(16)     not null,
    title         nvarchar(300)    not null,
    source        nvarchar(max)    not null,
    problem_count int              not null,
    created_at    datetimeoffset   not null,
    created_by    uniqueidentifier not null references app_user (id),
    updated_at    datetimeoffset   not null,
    updated_by    uniqueidentifier not null references app_user (id),
    row_version   int              not null,
    constraint uq_verification_spec_key unique (project_id, spec_key)
);
