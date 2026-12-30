-- Upserts, so this file can run again whenever it changes.
insert into ref.company (id, name) values
    ('sofico',          'Sofico'),
    ('riskified',       'Riskified'),
    ('complyadvantage', 'ComplyAdvantage'),
    ('wellhub',         'Wellhub'),
    ('indiciumai',      'Indicium AI')
on conflict (id) do update set name = excluded.name;

insert into ref.board (id, company_id, system, slug) values
    ('greenhouse:soficonv',        'sofico',          'greenhouse', 'soficonv'),
    ('greenhouse:riskified',       'riskified',       'greenhouse', 'riskified'),
    ('greenhouse:complyadvantage', 'complyadvantage', 'greenhouse', 'complyadvantage'),
    ('greenhouse:gympass',         'wellhub',         'greenhouse', 'gympass'),
    ('greenhouse:indiciumai',      'indiciumai',      'greenhouse', 'indiciumai')
on conflict (id) do update set company_id = excluded.company_id;
