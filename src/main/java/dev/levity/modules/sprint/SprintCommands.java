package dev.levity.modules.sprint;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.UnitOfWork;
import dev.levity.core.access.BoardAccess;
import dev.levity.modules.sprint.domain.SprintRules;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class SprintCommands {
    private final UnitOfWork unitOfWork;
    private final SprintRepository sprints;
    private final BoardAccess boards;

    @Inject
    public SprintCommands(UnitOfWork unitOfWork, SprintRepository sprints, BoardAccess boards) {
        this.unitOfWork = unitOfWork;
        this.sprints = sprints;
        this.boards = boards;
    }

    public List<SprintRepository.SprintRow> list(UUID userId, UUID boardId) {
        return unitOfWork.run(tx -> {
            boards.assertMember(tx, userId, boardId);
            return sprints.list(tx, boardId);
        }, Isolation.READ_COMMITTED);
    }

    public SprintRepository.SprintRow create(UUID userId, UUID boardId, String name, String goal, String start, String end,
                                            String tracking, Double capacity) {
        return unitOfWork.run(tx -> {
            boards.assertWriter(tx, userId, boardId);
            return sprints.insert(tx, UUID.randomUUID(), boardId, name, goal, start, end, tracking, capacity, userId);
        }, Isolation.READ_COMMITTED);
    }

    /** @throws DomainException CONFLICT when another sprint on the board is already ACTIVE (unique index). */
    public SprintRepository.SprintRow activate(UUID userId, UUID boardId, UUID sprintId) {
        return unitOfWork.run(tx -> {
            boards.assertWriter(tx, userId, boardId);
            SprintRepository.SprintRow sprint = sprints.find(tx, boardId, sprintId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            SprintRules.ensurePlanning(sprint.status());
            return sprints.activate(tx, boardId, sprintId);
        }, Isolation.READ_COMMITTED);
    }

    /**
     * @throws DomainException BAD_REQUEST SPRINT_NOT_ACTIVE when the sprint is not the active one.
     */
    public SprintRepository.SprintRow complete(UUID userId, UUID boardId, UUID sprintId, UUID carryTo) {
        return unitOfWork.run(tx -> {
            boards.assertWriter(tx, userId, boardId);
            SprintRepository.SprintRow sprint = sprints.find(tx, boardId, sprintId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            SprintRules.ensureActive(sprint.status());
            if (carryTo != null) {
                sprints.find(tx, boardId, carryTo).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            }
            List<UUID> issueIds = sprints.liveIssueIds(tx, sprintId);
            List<BoardAccess.IssueScore> scores = boards.scores(tx, issueIds);
            List<BoardAccess.IssueScore> completed = new ArrayList<>();
            List<UUID> incomplete = new ArrayList<>();
            for (BoardAccess.IssueScore score : scores) {
                int progress = score.progress() == null ? 0 : score.progress();
                if (progress == 100) {
                    completed.add(score);
                } else {
                    incomplete.add(score.issueId());
                }
            }
            if (carryTo != null) {
                for (UUID issueId : incomplete) {
                    sprints.carryOver(tx, sprintId, carryTo, issueId);
                }
            }
            double velocity = SprintRules.velocity(sprint.trackingMode(), completed);
            sprints.complete(tx, sprintId, velocity);
            return sprints.find(tx, boardId, sprintId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
        }, Isolation.READ_COMMITTED);
    }

    public void delete(UUID userId, UUID boardId, UUID sprintId) {
        unitOfWork.run(tx -> {
            boards.assertWriter(tx, userId, boardId);
            SprintRepository.SprintRow sprint = sprints.find(tx, boardId, sprintId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            SprintRules.ensurePlanning(sprint.status());
            sprints.deletePlanning(tx, sprintId);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public void addIssue(UUID userId, UUID boardId, UUID sprintId, UUID issueId, int position) {
        unitOfWork.run(tx -> {
            boards.assertWriter(tx, userId, boardId);
            sprints.find(tx, boardId, sprintId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            if (!boards.issueOnBoard(tx, issueId, boardId)) {
                throw DomainException.of(ErrorCode.NOT_FOUND);
            }
            sprints.addIssue(tx, sprintId, issueId, position);
            return null;
        }, Isolation.READ_COMMITTED);
    }
}
