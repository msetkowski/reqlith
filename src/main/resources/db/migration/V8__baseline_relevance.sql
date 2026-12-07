-- Baseline requirements a project marked as not relevant (e.g. no usability baseline for an API). A project
-- setting like external links: not part of snapshots, so marking one never changes the project's state or versions.
create table project_baseline_exclusion (
    id           uniqueidentifier not null primary key,
    project_id   uniqueidentifier not null references project (id) on delete cascade,
    baseline_key nvarchar(16)     not null,
    reason       nvarchar(500)    null,
    created_at   datetimeoffset   not null,
    created_by   uniqueidentifier not null references app_user (id),
    constraint uq_project_baseline_exclusion unique (project_id, baseline_key)
);
create index ix_project_baseline_exclusion_key on project_baseline_exclusion (baseline_key);
