package io.github.returnaction.fitness.challenge.publication.entity;

import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * Publication assigns IDs before insertion. Spring Data must persist these new rows,
 * including versioned rows whose initial version is already 1.
 */
@MappedSuperclass
abstract class NewPublicationEntity implements Persistable<UUID> {
    @Transient
    private boolean newEntity = true;

    @Override
    public boolean isNew() {
        return newEntity;
    }

    @PostLoad
    @PostPersist
    void markStored() {
        newEntity = false;
    }
}
