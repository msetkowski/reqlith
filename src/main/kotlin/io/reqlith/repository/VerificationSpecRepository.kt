package io.reqlith.repository

import io.reqlith.model.entity.VerificationSpec
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface VerificationSpecRepository : JpaRepository<VerificationSpec, UUID> {
    fun findByProjectIdOrderByCreatedAt(projectId: UUID): List<VerificationSpec>

    fun findByProjectIdAndKey(projectId: UUID, key: String): VerificationSpec?

    fun countByProjectId(projectId: UUID): Long
}
