package io.reqlith.model.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.util.UUID

/** A team the path runs through (Product, QA …), with who is in it ([description]). */
@Entity
@Table(name = "path_lane")
class PathLane(
    @Column(name = "map_id", nullable = false, updatable = false)
    val mapId: UUID,
    @Column(nullable = false)
    var name: String,
    @Column
    var description: String?,
    @Column(nullable = false)
    var position: Int,
    /** Given only when an existing row is rebuilt outside JPA (the MCP read model). */
    id: UUID = SequentialUuid.next(),
) : AbstractEntity(id)
