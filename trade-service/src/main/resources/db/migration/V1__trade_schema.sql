create table trades (
    id char(36) primary key,
    symbol varchar(24) not null,
    buy_order_id char(36) not null,
    sell_order_id char(36) not null,
    buyer_user_id char(36) not null,
    seller_user_id char(36) not null,
    quantity decimal(38,18) not null,
    price decimal(38,18) not null,
    executed_at timestamp(6) not null
);
create index idx_trades_symbol_time on trades(symbol, executed_at desc);
create index idx_trades_buyer on trades(buyer_user_id);
create index idx_trades_seller on trades(seller_user_id);
