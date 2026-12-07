-- Path to production: one planning map per project (columns = phases, lanes = teams, steps in between), with
-- current and target estimates. It refers to an approved version of the requirements (version_no) but not to single
-- requirements, and is not part of snapshots or the PRD: changing it never changes the project's state.
create table path_map (
    id          uniqueidentifier not null primary key,
    project_id  uniqueidentifier not null references project (id) on delete cascade,
    version_no  int              null,
    created_at  datetimeoffset   not null,
    created_by  uniqueidentifier not null references app_user (id),
    updated_at  datetimeoffset   not null,
    updated_by  uniqueidentifier not null references app_user (id),
    row_version int              not null,
    constraint uq_path_map_project unique (project_id)
);

create table path_column (
    id       uniqueidentifier not null primary key,
    map_id   uniqueidentifier not null references path_map (id) on delete cascade,
    name     nvarchar(120)    not null,
    note     nvarchar(200)    null,
    position int              not null
);
create index ix_path_column_map on path_column (map_id);

create table path_lane (
    id          uniqueidentifier not null primary key,
    map_id      uniqueidentifier not null references path_map (id) on delete cascade,
    name        nvarchar(120)    not null,
    description nvarchar(200)    null,
    position    int              not null
);
create index ix_path_lane_map on path_lane (map_id);

-- Columns, lanes and parallel steps are removed by the application before their steps' references would dangle.
create table path_step (
    id                uniqueidentifier not null primary key,
    map_id            uniqueidentifier not null references path_map (id) on delete cascade,
    column_id         uniqueidentifier not null references path_column (id),
    lane_id           uniqueidentifier not null references path_lane (id),
    position          int              not null,
    title             nvarchar(200)    not null,
    automated         bit              not null,
    work_days         decimal(6, 1)    not null,
    wait_days         decimal(6, 1)    not null,
    wait_reason       nvarchar(1000)   null,
    environment       nvarchar(120)    null,
    bottleneck        bit              not null,
    parallel_with     uniqueidentifier null references path_step (id),
    target_work_days  decimal(6, 1)    null,
    target_wait_days  decimal(6, 1)    null,
    target_change     nvarchar(500)    null
);
create index ix_path_step_map on path_step (map_id);
