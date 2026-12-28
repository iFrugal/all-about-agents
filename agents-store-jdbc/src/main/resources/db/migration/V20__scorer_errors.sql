-- How many times a scorer failed in a run, so the list of runs can say when a passing run was not fully checked.
alter table experiments add column scorer_errors int not null default 0;
