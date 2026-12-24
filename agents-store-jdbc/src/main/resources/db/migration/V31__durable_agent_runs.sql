-- What lets an agentic run be found after a restart: the server process running it, when it last reported the
-- run alive, and the task and access groups it can be started again with.
alter table agent_runs add column owner varchar(64);
alter table agent_runs add column heartbeat_at timestamp;
alter table agent_runs add column task text;
alter table agent_runs add column access_groups text;
create index agent_runs_unfinished on agent_runs (finished_at, heartbeat_at);
