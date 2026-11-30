package io.github.returnaction.fitness.challenge.publication.catalog;

import lombok.Getter;

@Getter
public class InvalidTaskField extends IllegalArgumentException {
    private final String field;
    private final String code;

    InvalidTaskField(String field, String code) {
        super(field);
        this.field = field;
        this.code = code;
    }
}
