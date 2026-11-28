package dev.levity.http;

import dev.levity.core.Actor;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import jakarta.enterprise.context.RequestScoped;

@RequestScoped
public class CurrentActor {
    private Actor actor;

    public void set(Actor actor) {
        this.actor = actor;
    }

    public Actor optional() {
        return actor;
    }

    public Actor require() {
        if (actor == null) {
            throw DomainException.of(ErrorCode.UNAUTHORIZED);
        }
        return actor;
    }
}
