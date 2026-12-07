package io.reqlith.model.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A baseline requirement one project marked as not relevant, e.g. the usability baseline for an API. It lives
 * outside version snapshots, like the baseline itself, so it can be changed in any state.
 */
@Entity
@Table(name = "project_baseline_exclusion")
class BaselineExclusion(
    @Column(name = "project_id", nullable = false, updatable = false)
    val projectId: UUID,
    @Column(name = "baseline_key", nullable = false, updatable = false)
    val baselineKey: String,
    @Column
    val reason: String?,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "created_by", nullable = false, updatable = false)
    val createdBy: UUID,
) : AbstractEntity()
