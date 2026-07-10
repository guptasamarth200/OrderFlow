create table wallets (
    id char(36) primary key,
    user_id char(36) not null,
    asset varchar(16) not null,
    available decimal(38,18) not null default 0,
    reserved decimal(38,18) not null default 0,
    version bigint not null default 0,
    updated_at timestamp(6) not null default current_timestamp(6),
    constraint uk_wallet_user_asset unique(user_id, asset),
    constraint chk_wallet_non_negative check (available >= 0 and reserved >= 0)
);

create table wallet_transactions (
    id char(36) primary key,
    user_id char(36) not null,
    asset varchar(16) not null,
    available_delta decimal(38,18) not null,
    reserved_delta decimal(38,18) not null,
    reason varchar(80) not null,
    reference_id char(36),
    created_at timestamp(6) not null default current_timestamp(6)
);

create table balance_reservations (
    id char(36) primary key,
    user_id char(36) not null,
    order_id char(36) not null unique,
    asset varchar(16) not null,
    amount decimal(38,18) not null,
    status varchar(24) not null,
    created_at timestamp(6) not null default current_timestamp(6)
);

create index idx_wallets_user on wallets(user_id);
create index idx_wallet_tx_user on wallet_transactions(user_id, created_at desc);
create index idx_reservation_order on balance_reservations(order_id);
