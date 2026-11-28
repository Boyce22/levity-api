package dev.levity.core;

import java.util.UUID;

/** Identity taken from a verified credential, never from a JSON body. */
public record Actor(UUID id, String username) {
}
