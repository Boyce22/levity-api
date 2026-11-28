package dev.levity.core.access;

import dev.levity.core.Tx;

import java.util.UUID;

public interface ProfileAccess {
    void setAvatarKey(Tx tx, UUID userId, String key);
}
