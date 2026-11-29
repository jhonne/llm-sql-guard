CREATE TABLE customers (id integer PRIMARY KEY, tenant_id integer NOT NULL, name text NOT NULL, city text, email text);
CREATE TABLE orders (id integer PRIMARY KEY, tenant_id integer NOT NULL, customer_id integer NOT NULL REFERENCES customers (id), total numeric(10, 2) NOT NULL);
CREATE TABLE products (id integer PRIMARY KEY, name text NOT NULL, price numeric(10, 2) NOT NULL);
CREATE TABLE audit_log (id serial PRIMARY KEY, message text);

INSERT INTO customers VALUES (1, 1, 'Ana', 'Lisbon', 'ana@example.com'), (2, 2, 'Carla', 'Recife', 'carla@example.com');
INSERT INTO orders VALUES (10, 1, 1, 120.00), (11, 1, 1, 80.00), (20, 2, 2, 999.00);
INSERT INTO products SELECT g, 'product ' || g, g * 2 FROM generate_series(1, 20) AS g;

-- Last barrier: the application role reads three tables and nothing else.
CREATE ROLE llm_reader LOGIN PASSWORD 'reader';
GRANT USAGE ON SCHEMA public TO llm_reader;
GRANT SELECT ON customers, orders, products TO llm_reader;
