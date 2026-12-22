-- True for a call to an agent that an eval run made, so that the list of traces can show real use alone. Which of the
-- traces stored until now came from an eval is not known; they stay visible as real use.
alter table traces add column in_eval boolean not null default false;
