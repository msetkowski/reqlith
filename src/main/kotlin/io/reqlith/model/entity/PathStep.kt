package io.reqlith.model.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.math.BigDecimal
import java.util.UUID

/**
 * A step of the path: done by a lane in a column, with work and wait in days. A step [parallelWith] another one runs
 * alongside it (the group counts once, with its longest step). Target values estimate the step after improvements;
 * null means unchanged.
 */
@Entity
@Table(name = "path_step")
class PathStep(
    @Column(name = "map_id", nullable = false, updatable = false)
    val mapId: UUID,
    @Column(name = "column_id", nullable = false)
    var columnId: UUID,
    @Column(name = "lane_id", nullable = false)
    var laneId: UUID,
    @Column(nullable = false)
    var position: Int,
    @Column(nullable = false)
    var title: String,
    @Column(nullable = false)
    var automated: Boolean,
    @Column(name = "work_days", nullable = false)
    var workDays: BigDecimal,
    @Column(name = "wait_days", nullable = false)
    var waitDays: BigDecimal,
    /** Given only when an existing row is rebuilt outside JPA (the MCP read model). */
    id: UUID = SequentialUuid.next(),
) : AbstractEntity(id) {
    @Column(name = "wait_reason")
    var waitReason: String? = null

    @Column
    var environment: String? = null

    @Column(nullable = false)
    var bottleneck: Boolean = false

    @Column(name = "parallel_with")
    var parallelWith: UUID? = null

    @Column(name = "target_work_days")
    var targetWorkDays: BigDecimal? = null

    @Column(name = "target_wait_days")
    var targetWaitDays: BigDecimal? = null

    @Column(name = "target_change")
    var targetChange: String? = null
}
