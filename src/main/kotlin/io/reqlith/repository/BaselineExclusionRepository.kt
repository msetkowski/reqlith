package io.reqlith.repository

import io.reqlith.model.entity.BaselineExclusion
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface BaselineExclusionRepository : JpaRepository<BaselineExclusion, UUID> {
    fun findByProjectId(projectId: UUID): List<BaselineExclusion>

    fun findByProjectIdAndBaselineKey(projectId: UUID, baselineKey: String): BaselineExclusion?

    fun findByBaselineKey(baselineKey: String): List<BaselineExclusion>

    fun deleteByBaselineKey(baselineKey: String): Long
}
