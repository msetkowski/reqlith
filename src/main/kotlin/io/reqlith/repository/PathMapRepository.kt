package io.reqlith.repository

import io.reqlith.model.entity.PathColumn
import io.reqlith.model.entity.PathLane
import io.reqlith.model.entity.PathMap
import io.reqlith.model.entity.PathStep
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface PathMapRepository : JpaRepository<PathMap, UUID> {
    fun findByProjectId(projectId: UUID): PathMap?
}

interface PathColumnRepository : JpaRepository<PathColumn, UUID> {
    fun findByMapIdOrderByPosition(mapId: UUID): List<PathColumn>
}

interface PathLaneRepository : JpaRepository<PathLane, UUID> {
    fun findByMapIdOrderByPosition(mapId: UUID): List<PathLane>
}

interface PathStepRepository : JpaRepository<PathStep, UUID> {
    fun findByMapId(mapId: UUID): List<PathStep>

    fun countByMapId(mapId: UUID): Long
}
