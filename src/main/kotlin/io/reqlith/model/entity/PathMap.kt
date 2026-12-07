package io.reqlith.model.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant
import java.util.UUID

/**
 * A project's path to production: a planning map of phases ([PathColumn]), teams ([PathLane]) and [PathStep]s with
 * current and target estimates. It refers to an approved version of the requirements ([versionNo], null before the
 * first approval) but not to single requirements, and lives outside version snapshots and the PRD.
 */
@Entity
@Table(name = "path_map")
class PathMap(
    @Column(name = "project_id", nullable = false, updatable = false)
    val projectId: UUID,
    @Column(name = "version_no")
    var versionNo: Int?,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "created_by", nullable = false, updatable = false)
    val createdBy: UUID,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
    @Column(name = "updated_by", nullable = false)
    var updatedBy: UUID,
    /** Given only when an existing row is rebuilt outside JPA (the MCP read model). */
    id: UUID = SequentialUuid.next(),
) : AbstractEntity(id) {
    @Version
    @Column(name = "row_version", nullable = false)
    var rowVersion: Int = 0
}
