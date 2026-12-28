-- Why a sampled call has no verdict: the agent call failed, or a check could not run.
alter table online_scores add column error varchar(500);
