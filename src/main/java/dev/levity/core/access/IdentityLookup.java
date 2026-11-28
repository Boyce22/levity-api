package dev.levity.core.access;

import dev.levity.core.Tx;

import java.util.List;

public interface IdentityLookup {
    List<NamedUser> liveByUsernames(Tx tx, List<String> usernames);

    record NamedUser(java.util.UUID id, String username) {
    }
}
