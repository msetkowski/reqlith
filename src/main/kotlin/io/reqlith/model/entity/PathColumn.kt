package io.reqlith.model.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.util.UUID

/** A phase of the path (Requirements processing, Review …); [note] says how work flows in it ("cadence per squad"). */
@Entity
@Table(name = "path_column")
class PathColumn(
    @Column(name = "map_id", nullable = false, updatable = false)
    val mapId: UUID,
    @Column(nullable = false)
    var name: String,
    @Column
    var note: String?,
    @Column(nullable = false)
    var position: Int,
    /** Given only when an existing row is rebuilt outside JPA (the MCP read model). */
    id: UUID = SequentialUuid.next(),
) : AbstractEntity(id)
