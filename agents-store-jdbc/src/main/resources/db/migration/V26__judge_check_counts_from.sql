-- When a judge check's cron starts to count: it was created, turned on or given a new cron. Until now only its creation was known.
alter table judge_checks add column counts_from timestamp;
update judge_checks set counts_from = created_at;
