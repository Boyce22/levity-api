package dev.levity.modules.diagram;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.UnitOfWork;
import dev.levity.core.access.BoardAccess;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.UUID;

@ApplicationScoped
public class DiagramCommands {
    /** Matches the previous diagram schema: one drawing stays inside a single request. */
    public static final int MAX_ELEMENTS = 1000;
    public static final int MAX_POINTS = 2500;

    private final UnitOfWork unitOfWork;
    private final BoardAccess boards;
    private final DiagramRepository diagrams;

    @Inject
    public DiagramCommands(UnitOfWork unitOfWork, BoardAccess boards, DiagramRepository diagrams) {
        this.unitOfWork = unitOfWork;
        this.boards = boards;
        this.diagrams = diagrams;
    }

    public String load(UUID userId, UUID issueId) {
        return unitOfWork.run(tx -> {
            BoardAccess.IssueRef issue = boards.findIssue(tx, issueId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            boards.assertMember(tx, userId, issue.boardId());
            return diagrams.find(tx, issueId).orElse(null);
        }, Isolation.READ_COMMITTED);
    }

    /** @throws DomainException BAD_REQUEST DIAGRAM_LIMIT when the drawing exceeds the element or point ceiling. */
    public void save(UUID userId, UUID issueId, String json, int elements, int maxPoints) {
        if (elements > MAX_ELEMENTS || maxPoints > MAX_POINTS) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "DIAGRAM_LIMIT");
        }
        unitOfWork.run(tx -> {
            BoardAccess.IssueRef issue = boards.findIssue(tx, issueId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            boards.assertWriter(tx, userId, issue.boardId());
            diagrams.save(tx, issueId, json);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public void delete(UUID userId, UUID issueId) {
        unitOfWork.run(tx -> {
            BoardAccess.IssueRef issue = boards.findIssue(tx, issueId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            boards.assertWriter(tx, userId, issue.boardId());
            diagrams.delete(tx, issueId);
            return null;
        }, Isolation.READ_COMMITTED);
    }
}
