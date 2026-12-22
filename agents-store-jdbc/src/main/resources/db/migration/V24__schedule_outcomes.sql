-- When a schedule's cron starts to count (it was created, turned on or given a new cron), how its last attempt ended, and
-- whether an alert was delivered. A schedule that has never run counts from this migration, so an upgrade does not run it.
alter table canary_schedules add column counts_from timestamp;
alter table canary_schedules add column last_outcome varchar(16);
alter table canary_schedules add column last_error varchar(500);
update canary_schedules set counts_from = current_timestamp where last_run_at is null;
alter table alerts add column delivery varchar(16);
alter table alerts add column delivery_detail varchar(500);
