package dev.levity.modules.identity;

import dev.levity.core.Actor;
import dev.levity.core.Clock;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.UnitOfWork;
import dev.levity.platform.security.AccessTokens;
import dev.levity.platform.security.Passwords;
import dev.levity.platform.security.RateLimiter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.UUID;

@ApplicationScoped
public class AuthCommands {
    private static final Logger LOG = Logger.getLogger(AuthCommands.class);

    private final UserRepository users;
    private final UnitOfWork unitOfWork;
    private final Passwords passwords;
    private final AccessTokens tokens;
    private final Clock clock;
    private final RateLimiter limiter;
    /** Hash checked when the username does not exist, so both paths pay one bcrypt and take the same time. */
    private volatile String decoyHash;

    @Inject
    public AuthCommands(UserRepository users, UnitOfWork unitOfWork, Passwords passwords, AccessTokens tokens, Clock clock,
                        RateLimiter limiter) {
        this.users = users;
        this.unitOfWork = unitOfWork;
        this.passwords = passwords;
        this.tokens = tokens;
        this.clock = clock;
        this.limiter = limiter;
    }

    private String decoyHash() {
        String hash = decoyHash;
        if (hash == null) {
            hash = passwords.hash(UUID.randomUUID().toString());
            decoyHash = hash;
        }
        return hash;
    }

    /**
     * @throws DomainException UNAUTHORIZED when the username is unknown, the password does not match, or the account is suspended.
     *                         Suspended accounts use the same code as a bad password so the response does not reveal the account.
     */
    public AuthView login(String username, String password) {
        if (limiter.loginBlocked(username)) {
            throw DomainException.of(ErrorCode.RATE_LIMITED);
        }
        String hash = unitOfWork.run(tx -> users.findLiveByUsername(tx, username).map(UserRepository.UserRow::passwordHash).orElse(null), Isolation.READ_COMMITTED);
        // Unknown names also run bcrypt; otherwise the response time tells which usernames exist.
        boolean matches = passwords.matches(password, hash == null ? decoyHash() : hash);
        if (hash == null || !matches) {
            limiter.loginFailed(username);
            throw DomainException.of(ErrorCode.UNAUTHORIZED);
        }
        return unitOfWork.run(tx -> {
            UserRepository.UserRow user = users.findLiveByUsername(tx, username).orElseThrow(() -> DomainException.of(ErrorCode.UNAUTHORIZED));
            if (!"ACTIVE".equals(user.accountStatus())) {
                throw DomainException.of(ErrorCode.UNAUTHORIZED);
            }
            users.touchLastLogin(tx, user.id(), clock.now());
            Actor actor = new Actor(user.id(), user.username());
            LOG.infof("module=identity user logged in");
            return new AuthView(tokens.sign(actor), new PublicUser(user.id(), user.username()));
        }, Isolation.READ_COMMITTED);
    }

    /**
     * @throws DomainException CONFLICT when the live username or email already exists.
     */
    public AuthView register(String username, String password, String email) {
        String hashed = passwords.hash(password);
        String avatar = "https://api.dicebear.com/7.x/avataaars/svg?seed=" + UUID.randomUUID();
        return unitOfWork.run(tx -> {
            UUID userId = UUID.randomUUID();
            users.insert(tx, userId, username, hashed, email, avatar, clock.now());
            users.touchLastLogin(tx, userId, clock.now());
            Actor actor = new Actor(userId, username);
            LOG.infof("module=identity user registered");
            return new AuthView(tokens.sign(actor), new PublicUser(userId, username));
        }, Isolation.READ_COMMITTED);
    }

    public record PublicUser(UUID id, String username) {
    }

    public record AuthView(String accessToken, PublicUser user) {
    }
}
