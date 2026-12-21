-- Read model (CQRS) kept up to date from RabbitMQ events.

create table read_model (
    entity_type varchar(30) not null,
    entity_key varchar(500) not null,
    content text,
    version bigint,
    stamp bigint not null,
    stamp_node varchar(255) not null,
    deleted boolean not null,
    primary key (entity_type, entity_key)
);
