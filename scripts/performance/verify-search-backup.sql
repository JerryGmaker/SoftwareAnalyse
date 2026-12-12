-- Read-only PostgreSQL restore checks for the demo catalogue.
-- Compare the entire row from the quiescent source and its restored copy.
SELECT
 (SELECT max(version::integer) FROM flyway_schema_history WHERE success) AS flyway_version,
 (SELECT count(*) FROM flyway_schema_history WHERE success) AS applied_migrations,
 (SELECT revision FROM catalog_release WHERE id=1) AS catalog_revision,
 (SELECT count(*) FROM work_revision WHERE valid_to IS NULL AND lifecycle_state<>'DELETED') AS live_works,
 (SELECT count(*) FROM work_revision) AS revisions,
 (SELECT count(*) FROM contributor_revision) AS contributors,
 (SELECT count(*) FROM work_institution_revision) AS affiliations,
 (SELECT count(*) FROM search_document) AS indexed_docs,
 (SELECT count(*) FROM search_term) AS postings,
 (SELECT count(*) FROM search_concept_vector) AS vectors,
 (SELECT count(*) FROM contributor_revision c
     LEFT JOIN work_revision w ON w.id=c.work_id AND w.revision=c.revision
     LEFT JOIN scholar s ON s.id=c.scholar_id
     WHERE w.id IS NULL OR (c.scholar_id IS NOT NULL AND s.id IS NULL)) AS orphan_contributors,
 (SELECT count(*) FROM work_institution_revision a
     LEFT JOIN work_revision w ON w.id=a.work_id AND w.revision=a.revision
     LEFT JOIN institution i ON i.id=a.institution_id
     WHERE w.id IS NULL OR i.id IS NULL) AS orphan_affiliations,
 (SELECT count(*) FROM search_document d
     LEFT JOIN work_revision w ON w.id=d.work_id AND w.revision=d.revision
     WHERE w.id IS NULL) AS orphan_docs,
 (SELECT count(*) FROM search_term t
     LEFT JOIN search_document d ON d.work_id=t.work_id AND d.revision=t.revision
     WHERE d.work_id IS NULL) AS orphan_postings,
 (SELECT md5(string_agg(id || ':' || revision, ',' ORDER BY id,revision)) FROM work_revision) AS work_version_digest,
 (SELECT md5(string_agg(work_id || ':' || revision || ':' || position || ':' || COALESCE(scholar_id,''), ','
        ORDER BY work_id,revision,position)) FROM contributor_revision) AS contribution_digest;
