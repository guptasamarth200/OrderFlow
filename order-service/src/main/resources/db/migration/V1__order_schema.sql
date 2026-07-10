create table orders (
    id char(36) primary key,
    user_id char(36) not null,
    symbol varchar(24) not null,
    side varchar(8) not null,
    type varchar(8) not null,
    quantity decimal(38,18) not null,
    price decimal(38,18),
    filled_quantity decimal(38,18) not null default 0,
    status varchar(24) not null,
    created_at timestamp(6) not null default current_timestamp(6),
    updated_at timestamp(6)
);

create table order_events (
    id char(36) primary key,
    order_id char(36) not null,
    status varchar(24) not null,
    reason varchar(512),
    created_at timestamp(6) not null default current_timestamp(6),
    constraint fk_order_events_order foreign key (order_id) references orders(id)
);

create table idempotency_keys (
    id char(36) primary key,
    user_id char(36) not null,
    idempotency_key varchar(120) not null,
    order_id char(36) not null,
    created_at timestamp(6) not null default current_timestamp(6),
    constraint fk_idempotency_order foreign key (order_id) references orders(id),
    constraint uk_idempotency_user_key unique(user_id, idempotency_key)
);

create index idx_orders_user_status on orders(user_id, status);
create index idx_orders_symbol_status on orders(symbol, status);
create index idx_order_events_order on order_events(order_id, created_at);
