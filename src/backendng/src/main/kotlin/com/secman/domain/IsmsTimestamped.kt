package com.secman.domain

import io.micronaut.serde.annotation.Serdeable
import jakarta.persistence.Column
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import java.time.Instant

/**
 * Creation and modification times shared by the ISMS registers. The entity callbacks stamp
 * both columns, so no service ever sets them and an imported or replayed request cannot
 * backdate a record.
 */
@MappedSuperclass
@Serdeable
abstract class IsmsTimestamped {
    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant? = null

    /** Sets both timestamps on first insert, so a new row never reads as modified before it was created. */
    @PrePersist
    fun onCreate() {
        createdAt = Instant.now()
        updatedAt = createdAt
    }

    /** Moves the modification time forward on every update. */
    @PreUpdate
    fun onUpdate() {
        updatedAt = Instant.now()
    }
}
