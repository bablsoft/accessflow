-- Made-up shop data, so that someone trying the server on Glama has something to query.
CREATE TABLE customers (
    id        INTEGER PRIMARY KEY,
    full_name TEXT NOT NULL,
    email     TEXT NOT NULL UNIQUE,
    country   TEXT NOT NULL,
    joined_on DATE NOT NULL
);
CREATE TABLE products (
    id    INTEGER PRIMARY KEY,
    name  TEXT NOT NULL,
    price NUMERIC(8, 2) NOT NULL
);
CREATE TABLE orders (
    id          INTEGER PRIMARY KEY,
    customer_id INTEGER NOT NULL REFERENCES customers (id),
    status      TEXT NOT NULL CHECK (status IN ('PENDING', 'SHIPPED', 'DELIVERED', 'CANCELLED')),
    ordered_at  TIMESTAMPTZ NOT NULL
);
CREATE TABLE order_items (
    order_id   INTEGER NOT NULL REFERENCES orders (id),
    product_id INTEGER NOT NULL REFERENCES products (id),
    quantity   INTEGER NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, product_id)
);

INSERT INTO customers
SELECT n, 'Customer ' || n, 'customer' || n || '@example.com',
       (ARRAY['DE', 'FR', 'US', 'JP', 'BR'])[1 + n % 5], DATE '2026-01-01' + n * 3
FROM generate_series(1, 50) n;

INSERT INTO products VALUES
    (1, 'Desk lamp', 39.90), (2, 'Notebook', 6.50), (3, 'Office chair', 189.00),
    (4, 'Keyboard', 74.00), (5, 'Monitor stand', 45.25), (6, 'Water bottle', 18.00);

INSERT INTO orders
SELECT n, 1 + n * 7 % 50,
       (ARRAY['PENDING', 'SHIPPED', 'DELIVERED', 'DELIVERED', 'CANCELLED'])[1 + n % 5],
       TIMESTAMPTZ '2026-06-01 09:00:00Z' + n * INTERVAL '11 hours'
FROM generate_series(1, 200) n;

INSERT INTO order_items
SELECT o, 1 + (o + k) % 6, 1 + (o * k) % 4 FROM generate_series(1, 200) o, generate_series(1, 2) k;

GRANT SELECT ON ALL TABLES IN SCHEMA public TO shop_reader;
