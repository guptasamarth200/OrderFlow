create table users (
    id char(36) primary key,
    email varchar(320) not null unique,
    password_hash varchar(255) not null,
    role varchar(32) not null,
    enabled boolean not null default true,
    created_at timestamp(6) not null default current_timestamp(6)
);

create table roles (
    name varchar(32) primary key,
    created_at timestamp(6) not null default current_timestamp(6)
);

create table refresh_tokens (
    id char(36) primary key,
    user_id char(36) not null,
    token_hash varchar(128) not null unique,
    expires_at timestamp(6) not null,
    revoked_at timestamp(6),
    constraint fk_refresh_tokens_user foreign key (user_id) references users(id)
);

create index idx_refresh_tokens_user on refresh_tokens(user_id);
insert ignore into roles(name) values ('USER'), ('ADMIN');
