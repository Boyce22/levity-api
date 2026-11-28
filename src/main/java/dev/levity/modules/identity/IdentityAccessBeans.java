package dev.levity.modules.identity;

import dev.levity.core.Tx;
import dev.levity.core.access.IdentityLookup;
import dev.levity.core.access.ProfileAccess;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.List;
import java.util.UUID;

@ApplicationScoped
public final class IdentityAccessBeans implements ProfileAccess, IdentityLookup {
    private final UserRepository users;

    @Inject
    public IdentityAccessBeans(UserRepository users) {
        this.users = users;
    }

    @Override
    public void setAvatarKey(Tx tx, UUID userId, String key) {
        users.setAvatarKey(tx, userId, key);
    }

    @Override
    public List<NamedUser> liveByUsernames(Tx tx, List<String> usernames) {
        return users.liveByUsernames(tx, usernames);
    }
}
