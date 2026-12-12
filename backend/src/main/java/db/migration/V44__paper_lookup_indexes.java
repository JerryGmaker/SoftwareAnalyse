package db.migration;

import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V44__paper_lookup_indexes extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws SQLException {
        var connection = context.getConnection();
        if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return;
        try (var ddl = connection.createStatement()) {
            // Extract only the paper's own links. Identifiers in references must not match.
            ddl.execute("""
                CREATE FUNCTION academic_arxiv_ids(details text) RETURNS text[]
                LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
                    SELECT array_remove(array_agg(substring(lower(link) FROM
                        '^https?://arxiv[.]org/(?:abs|pdf|html)/([0-9]{4}[.][0-9]{4,5}|[a-z-]+(?:[.][a-z-]+)?/[0-9]{7})(?:v[1-9][0-9]{0,3})?(?:[.]pdf)?$')), NULL)
                    FROM (VALUES (details::jsonb #>> '{paperAccess,oaLandingPage}'),
                                 (details::jsonb #>> '{paperAccess,oaPdfUrl}')) AS urls(link)
                $$
                """);
            ddl.execute("""
                CREATE INDEX paper_arxiv_ids_idx ON work_revision USING gin (academic_arxiv_ids(details_json))
                WHERE type='PAPER' AND oa_status='OPEN'
                """);
            ddl.execute("""
                CREATE INDEX paper_author_name_idx ON contributor_revision
                USING gin (lower(name) gin_trgm_ops) WHERE role='AUTHOR'
                """);
            ddl.execute("""
                CREATE INDEX paper_institution_name_idx ON paper_source_institution USING gin (lower(name) gin_trgm_ops)
                """);
            ddl.execute("CREATE INDEX paper_institution_key_idx ON paper_source_institution(lower(institution_key))");
        }
    }
}
