-- True when the day's cost leaves out calls whose model has no configured price. Until now such calls were stored as
-- free, so a day with tokens and no cost is marked.
alter table usage_daily add column cost_unknown boolean not null default false;
update usage_daily set cost_unknown = true where cost_usd = 0 and input_tokens + output_tokens > 0;
