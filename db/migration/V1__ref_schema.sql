-- Reference data: changes rarely, and by hand.
create schema ref;

create table ref.company (
    id   text primary key,
    name text not null
);

create table ref.board (
    id          text primary key,
    company_id  text not null references ref.company,
    system      text not null check (system in ('greenhouse')),
    slug        text not null,
    -- Boards are retired, never deleted, so old job ids keep pointing somewhere.
    status      text not null default 'active' check (status in ('active', 'retired')),
    -- The site opted out of text and data mining: keep only a fingerprint of the text.
    tdm_opt_out boolean not null default false,
    created_at  timestamptz not null default now(),
    constraint id_is_system_and_slug check (id = system || ':' || slug)
);
