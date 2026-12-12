package db.migration;

import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V42__paper_connections extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws SQLException {
        var connection = context.getConnection();
        try (var ddl = connection.createStatement()) {
            ddl.execute("CREATE INDEX paper_theme_related_idx ON paper_theme(theme,work_id,work_revision)");
            ddl.execute("CREATE INDEX work_alias_by_paper_idx ON work_identifier_alias(work_id,revision,identifier_value)");
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return;
            // Keep only structured reference IDs in the GIN index. Neither free-form citation text
            // nor numbers appearing in unrelated metadata can generate a reverse-citation edge.
            ddl.execute("""
                CREATE FUNCTION academic_reference_keys(details text) RETURNS text[]
                LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
                    SELECT ARRAY(
                        SELECT CASE WHEN NULLIF(btrim(ref->>'doi'),'') IS NOT NULL
                            THEN 'd:' || regexp_replace(lower(btrim(ref->>'doi')),
                                '^(https?://(dx[.])?doi[.]org/|doi:[[:space:]]*)','')
                            ELSE 'o:' || btrim(ref->>'openAlexId') END
                        FROM jsonb_array_elements(details::jsonb #> '{paperAccess,references}') AS items(ref)
                        WHERE ref->>'doi' IS NOT NULL OR ref->>'openAlexId' IS NOT NULL
                    )
                $$
                """);
            ddl.execute("""
                CREATE INDEX paper_citation_keys_idx ON work_revision USING gin (academic_reference_keys(details_json))
                WHERE type='PAPER' AND lifecycle_state<>'DELETED' AND details_json LIKE '%"references"%'
                """);
        }
    }
}
