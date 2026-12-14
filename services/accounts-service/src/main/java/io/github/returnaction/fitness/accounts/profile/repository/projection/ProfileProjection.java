package io.github.returnaction.fitness.accounts.profile.repository.projection;

import io.github.returnaction.fitness.accounts.profile.entity.ProfileVisibility;

import java.time.LocalDate;

/** Поля собственного профиля для чтения и результата UPDATE RETURNING. */
public interface ProfileProjection {

    String getNickname();
    String getFirstName();
    String getLastName();
    String getBio();
    LocalDate getDateOfBirth();
    String getTimezone();
    ProfileVisibility getVisibility();
    Long getVersion();
}
