-- Knowledge bases name their source type and options, so sources other than a workspace folder can plug in.
-- Rows written before this keep folder set and source_options null; they are read as type "folder".
alter table knowledge_bases add column source_type varchar(40) default 'folder' not null;
alter table knowledge_bases add column source_options text;
alter table knowledge_bases alter column folder drop not null;
