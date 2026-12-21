# Current task (2026-12-18)

Implement and verify in server/organization.py, server/personal_semesters.py, server/dispatcher.py and tests. Do not edit db.py or schemas.py (another agent owns them).

1. Manual lock wins. Respect explicit recordings.content_type meeting/course before transcript heuristics. Explicit course can retain its kind without inventing a lesson reference. Existing automatic classification test fixtures must explicitly upload content_type=auto. Fix existing cloud_agent full HTTP regression, preserving its explicit meeting expectation.
2. A successful immutable semester publication must enqueue owner-scoped durable reclassification inside its publication transaction. Add tables in init_organization. Dispatcher processes bounded batches. Read transcript.txt (legacy transcript.md compatible) outside HTTP and outside write transactions. Recheck owner, recording/note version, directory, manual_revision, body SHA and locks before saving. A new publication generation resets the scan so conflicts and deleted lessons update old unlocked classes. Restart must retain progress. Missing files and changing versions must remain retryable without starving other recordings.
3. Test explicit type, owner isolation, locks, publication conflict/removal, new-generation rescan, restart and input change. Run related tests.
4. Record actual results in docs/development/execution-organization-2026-12-18.md. Preserve all existing work; no reset/clean, no private content in outputs.
