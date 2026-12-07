-- What each covered requirement looked like when the spec was saved with it or a change was dismissed (JSON, key to
-- hash, title and description), so a later change to the requirement shows on the spec until someone dismisses it.
alter table verification_spec add confirmed_requirements nvarchar(max) null;
