-- How many times a scorer failed in the finished run. Null while it runs, and for runs that finished before this migration.
alter table eval_runs add column scorer_errors int;
