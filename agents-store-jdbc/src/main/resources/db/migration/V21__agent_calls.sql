-- Calls to agents outside eval runs, counted apart. Until now each of them was added to runs and case_runs, and so was
-- every case an eval ran on an agent. Days recorded before this keep those counts: what they were made of is not known.
alter table usage_daily add column agent_calls integer not null default 0;
