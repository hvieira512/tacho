-- Upserts, so this file can run again whenever it changes.
-- To stop watching a board, set its status to 'retired'; never delete the line.
insert into ref.company (id, name) values
    ('sofico',          'Sofico'),
    ('riskified',       'Riskified'),
    ('complyadvantage', 'ComplyAdvantage'),
    ('wellhub',         'Wellhub'),
    ('indiciumai',      'Indicium AI')
on conflict (id) do update set name = excluded.name;

insert into ref.board (id, company_id, system, slug, status) values
    ('greenhouse:soficonv',        'sofico',          'greenhouse', 'soficonv', 'active'),
    ('greenhouse:riskified',       'riskified',       'greenhouse', 'riskified', 'active'),
    ('greenhouse:complyadvantage', 'complyadvantage', 'greenhouse', 'complyadvantage', 'active'),
    ('greenhouse:gympass',         'wellhub',         'greenhouse', 'gympass', 'active'),
    ('greenhouse:indiciumai',      'indiciumai',      'greenhouse', 'indiciumai', 'active')
on conflict (id) do update set company_id = excluded.company_id, status = excluded.status;
