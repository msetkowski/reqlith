package io.reqlith.model.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant
import java.util.UUID

/**
 * A verification spec (VS-01): one SpecTest document with rules, examples and probes that cover the project's
 * requirements. It lives outside version snapshots and always refers to the working copy, so it can be changed in
 * any state. [title] is copied from the `spec "…"` line; [problemCount] counts errors when it was saved.
 */
@Entity
@Table(name = "verification_spec")
class VerificationSpec(
    @Column(name = "project_id", nullable = false, updatable = false)
    val projectId: UUID,
    @Column(name = "spec_key", nullable = false, updatable = false)
    val key: String,
    @Column(nullable = false)
    var title: String,
    @Column(nullable = false)
    var source: String,
    @Column(name = "problem_count", nullable = false)
    var problemCount: Int,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "created_by", nullable = false, updatable = false)
    val createdBy: UUID,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
    @Column(name = "updated_by", nullable = false)
    var updatedBy: UUID,
) : AbstractEntity() {
    /** JSON: what each covered requirement looked like when last confirmed (see VerificationService). */
    @Column(name = "confirmed_requirements")
    var confirmedRequirements: String? = null

    @Version
    @Column(name = "row_version", nullable = false)
    var rowVersion: Int = 0
}
