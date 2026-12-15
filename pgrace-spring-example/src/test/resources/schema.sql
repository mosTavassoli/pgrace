CREATE TABLE item (
    id integer PRIMARY KEY,
    stock integer NOT NULL
);

CREATE TABLE reservation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    item_id integer NOT NULL REFERENCES item(id)
);

INSERT INTO item (id, stock) VALUES (1, 1);
