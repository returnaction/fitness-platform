package io.github.returnaction.fitness.challenge.publication.entity;

import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * Помогает Spring Data распознать новую запись с заранее выданным UUID. При первом сохранении её нужно
 * вставить в БД, в том числе когда начальная версия записи уже равна единице.
 */
@MappedSuperclass
abstract class NewPublicationEntity implements Persistable<UUID> {
    @Transient
    private boolean newEntity = true;

    /**
     * Сообщает Spring Data, требуется ли впервые вставить эту запись в базу.
     */
    @Override
    public boolean isNew() {
        return newEntity;
    }

    /**
     * После загрузки или вставки помечает запись как существующую для последующих сохранений.
     */
    @PostLoad
    @PostPersist
    void markStored() {
        newEntity = false;
    }
}
