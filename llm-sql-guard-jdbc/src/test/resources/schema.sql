CREATE TABLE customers (
    id        integer PRIMARY KEY,
    tenant_id integer NOT NULL,
    name      text    NOT NULL
);

CREATE TABLE orders (
    id          integer PRIMARY KEY,
    tenant_id   integer NOT NULL,
    customer_id integer NOT NULL REFERENCES customers (id),
    total       numeric(10, 2) NOT NULL,
    note        text
);

CREATE TABLE products (
    id    integer PRIMARY KEY,
    name  text NOT NULL,
    price numeric(10, 2) NOT NULL
);

CREATE TABLE secrets (
    id    integer PRIMARY KEY,
    value text NOT NULL
);

INSERT INTO customers VALUES (1, 1, 'Ana'), (2, 1, 'Bruno'), (3, 2, 'Carla');
INSERT INTO orders VALUES
    (10, 1, 1, 100.00, 'first'),
    (11, 1, 2, 250.00, NULL),
    (12, 1, 1, 75.50, 'gift'),
    (20, 2, 3, 999.99, 'tenant two'),
    (21, 2, 3, 10.00, NULL);
INSERT INTO products SELECT g, 'product ' || g, g * 1.5 FROM generate_series(1, 50) AS g;
INSERT INTO secrets VALUES (1, 'do not leak');

-- The role the application would use for LLM queries: it can read three tables and nothing else.
CREATE ROLE llm_reader LOGIN PASSWORD 'reader';
GRANT USAGE ON SCHEMA public TO llm_reader;
GRANT SELECT ON customers, orders, products TO llm_reader;
