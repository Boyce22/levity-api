package dev.levity.modules.workspace;

import dev.levity.core.Clock;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.Tx;
import dev.levity.core.UnitOfWork;
import dev.levity.core.access.BoardAccess;
import dev.levity.platform.idempotency.IdempotencyStore;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AcceptInviteTest {
    private static final UUID WORKSPACE = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @Test
    void rollbackRestoresTheQuotaWhenTheGrantFails() {
        FakeTx tx = new FakeTx();
        RecordingInvites invites = new RecordingInvites();
        WorkspaceCommands commands = commands(tx, invites, new BoardAccess() {
            @Override
            public void grant(Tx transaction, UUID boardId, UUID userId, String boardRole) {
                throw DomainException.of(ErrorCode.NOT_FOUND);
            }

            public void assertMember(Tx transaction, UUID userId, UUID boardId) {
            }

            public void assertWriter(Tx transaction, UUID userId, UUID boardId) {
            }

            public UUID workspaceIdOf(Tx transaction, UUID boardId) {
                return null;
            }

            public BoardSeed seed(Tx transaction, UUID workspaceId, String name, UUID userId, double position) {
                return null;
            }

            public List<HomeBoard> listForMember(Tx transaction, UUID workspaceId, UUID userId) {
                return List.of();
            }

            public boolean issueOnBoard(Tx transaction, UUID issueId, UUID boardId) {
                return false;
            }

            public List<IssueScore> scores(Tx transaction, List<UUID> issueIds) {
                return List.of();
            }

            public java.util.Set<UUID> activeMemberIds(Tx transaction, UUID boardId, List<UUID> userIds) {
                return java.util.Set.of();
            }

            public Optional<IssueRef> findIssue(Tx transaction, UUID issueId) {
                return Optional.empty();
            }

            public void revokeInWorkspace(Tx transaction, UUID workspaceId, UUID userId, Instant now) {
            }
        });
        DomainException failure = assertThrows(DomainException.class,
                () -> commands.accept(UUID.randomUUID(), WORKSPACE, UUID.randomUUID(), null, "hash"));
        assertEquals(ErrorCode.NOT_FOUND, failure.code());
        assertEquals(0, invites.uses);
        assertEquals(1, invites.grantsRead, "the failure must come from the grant, not from the workspace check");
    }

    @Test
    void tokenFromAnotherWorkspaceIsNotFoundAndKeepsTheQuota() {
        FakeTx tx = new FakeTx();
        RecordingInvites invites = new RecordingInvites();
        WorkspaceCommands commands = commands(tx, invites, null);
        DomainException failure = assertThrows(DomainException.class,
                () -> commands.accept(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, "hash"));
        assertEquals(ErrorCode.NOT_FOUND, failure.code());
        assertEquals(0, invites.uses);
        assertEquals(0, invites.grantsRead);
    }

    private static WorkspaceCommands commands(FakeTx tx, RecordingInvites invites, BoardAccess boards) {
        return new WorkspaceCommands(
                new FakeUnitOfWork(tx),
                new WorkspaceRepository(),
                new MemberRepository() {
                    @Override
                    public MemberRow upsertActive(Tx transaction, UUID workspaceId, UUID userId, String role) {
                        ((FakeTx) transaction).requireOpen();
                        return new MemberRow(UUID.randomUUID(), workspaceId, userId, role, "ACTIVE",
                                Instant.parse("2026-01-01T00:00:00Z"), null, null, null, null, null, null);
                    }
                },
                new MemberListRead() {
                    @Override
                    public Optional<MemberRepository.MemberRow> findActive(Tx transaction, UUID workspaceId, UUID userId) {
                        return Optional.of(new MemberRepository.MemberRow(
                                UUID.randomUUID(), workspaceId, userId, "MEMBER", "ACTIVE",
                                Instant.parse("2026-01-01T00:00:00Z"), null, null, "ada", null, null, null));
                    }
                },
                invites,
                new CatalogRepository(),
                boards,
                (Clock) () -> Instant.parse("2026-01-01T00:00:00Z"),
                new IdempotencyStore() {
                    @Override
                    public Optional<Receipt> find(Tx transaction, UUID actorId, String key) {
                        return Optional.empty();
                    }
                },
                tools.jackson.databind.json.JsonMapper.builder().build()
        );
    }

    static final class FakeTx implements Tx {
        private final List<Runnable> undos = new ArrayList<>();
        private boolean open = true;

        void onRollback(Runnable undo) {
            undos.add(undo);
        }

        void rollback() {
            for (int index = undos.size() - 1; index >= 0; index--) {
                undos.get(index).run();
            }
            open = false;
        }

        void requireOpen() {
            if (!open) {
                throw new IllegalStateException("transaction is closed");
            }
        }
    }

    static final class FakeUnitOfWork implements UnitOfWork {
        private final FakeTx tx;

        FakeUnitOfWork(FakeTx tx) {
            this.tx = tx;
        }

        @Override
        public <T> T run(Function<Tx, T> work, Isolation isolation) {
            try {
                return work.apply(tx);
            } catch (RuntimeException ex) {
                tx.rollback();
                throw ex;
            }
        }
    }

    static final class RecordingInvites extends InviteRepository {
        int uses;
        int grantsRead;

        @Override
        public Optional<InviteRow> consume(Tx tx, UUID token) {
            ((FakeTx) tx).requireOpen();
            if (uses >= 1) {
                return Optional.empty();
            }
            uses++;
            ((FakeTx) tx).onRollback(() -> uses--);
            return Optional.of(new InviteRow(UUID.randomUUID(), WORKSPACE, token, UUID.randomUUID(),
                    1, 1, null, null, "MEMBER", Instant.parse("2026-01-01T00:00:00Z")));
        }

        @Override
        public void insertRedemption(Tx tx, UUID inviteId, UUID userId) {
            ((FakeTx) tx).requireOpen();
            ((FakeTx) tx).onRollback(() -> {
            });
        }

        @Override
        public List<Grant> grants(Tx tx, UUID inviteId) {
            ((FakeTx) tx).requireOpen();
            grantsRead++;
            return List.of(new Grant(UUID.randomUUID(), "EDITOR"));
        }
    }
}
