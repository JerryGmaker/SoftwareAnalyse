-- Use an offline, read-only copy. No user content or credentials in the output.
SELECT
    (SELECT MAX(CAST(version AS INTEGER)) FROM flyway_schema_history WHERE success AND version IS NOT NULL) AS schema_version,
    (SELECT revision FROM catalog_release WHERE id=1) AS catalog_version,
    (SELECT COUNT(*) FROM work) AS works,
    (SELECT COUNT(*) FROM work_revision) AS work_versions,
    (SELECT COUNT(*) FROM contributor_revision) AS contributors,
    (SELECT COUNT(*) FROM research_record) AS relations,
    (SELECT COUNT(*) FROM reading_list_item) AS list_items,
    (SELECT COUNT(*) FROM team_work) AS team_items,
    (SELECT COUNT(*) FROM team_entry) AS team_entries,
    (SELECT COUNT(*) FROM study_project) AS studies,
    (SELECT COUNT(*) FROM study_evidence) AS evidence_rows,
    (SELECT COUNT(*) FROM study_evidence WHERE corrections_json<>'{}') AS corrected_rows,
    (SELECT COUNT(*) FROM research_file) AS attachments,
    (SELECT COUNT(*) FROM private_pdf_mark) AS annotations,
    (SELECT COUNT(*) FROM desk_message) AS notifications,
    (SELECT COUNT(*) FROM contributor_revision c LEFT JOIN work_revision w
       ON w.id=c.work_id AND w.revision=c.revision WHERE w.id IS NULL) AS orphan_contributors,
    (SELECT COUNT(*) FROM research_record r LEFT JOIN work w ON w.id=r.work_id
       LEFT JOIN work t ON t.id=r.target_id WHERE w.id IS NULL OR (r.target_id IS NOT NULL AND t.id IS NULL)) AS orphan_relations,
    (SELECT COUNT(*) FROM reading_list_item i LEFT JOIN reading_list l ON l.id=i.list_id
       LEFT JOIN work w ON w.id=i.work_id WHERE l.id IS NULL OR w.id IS NULL) AS orphan_list_items,
    (SELECT COUNT(*) FROM team_work i LEFT JOIN research_team t ON t.id=i.team_id
       LEFT JOIN work w ON w.id=i.work_id WHERE t.id IS NULL OR w.id IS NULL) AS orphan_team_items,
    (SELECT COUNT(*) FROM study_evidence e LEFT JOIN study_project p ON p.id=e.project_id
       LEFT JOIN work_revision w ON w.id=e.work_id AND w.revision<=p.catalog_revision
       AND (w.valid_to IS NULL OR w.valid_to>p.catalog_revision) WHERE p.id IS NULL OR w.id IS NULL) AS missing_evidence_sources,
    (SELECT COUNT(*) FROM private_pdf_mark m LEFT JOIN research_file f ON f.id=m.file_id
       WHERE f.id IS NULL) AS orphan_annotations;
