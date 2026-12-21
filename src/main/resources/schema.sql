create table if not exists hooks (event_id varchar(100) primary key, body text not null, arrived timestamp default current_timestamp);
create table if not exists reports (name varchar(100) primary key, body text not null);
