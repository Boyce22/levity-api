package dev.levity.modules.diagram;

import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class DiagramRepository {
    public Optional<String> find(Tx tx, UUID issueId) {
        return Jdbc.queryOne(tx, "SELECT data::text FROM issue_diagrams WHERE issue_id = ? LIMIT 1",
                (rows) -> rows.getString(1), issueId);
    }

    public void save(Tx tx, UUID issueId, String json) {
        Jdbc.update(tx, """
                INSERT INTO issue_diagrams (id, issue_id, data)
                VALUES (?, ?, ?::jsonb)
                ON CONFLICT (issue_id) DO UPDATE SET data = EXCLUDED.data, updated_at = now()
                """, UUID.randomUUID(), issueId, json);
    }

    public void delete(Tx tx, UUID issueId) {
        Jdbc.update(tx, "DELETE FROM issue_diagrams WHERE issue_id = ?", issueId);
    }
}
