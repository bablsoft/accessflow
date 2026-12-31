// The governed database the screenshots show: a small web shop, created next to AccessFlow's own
// database in the stack's Postgres. Eight tables, so the ER diagram stays readable. All people and
// addresses are generated, on the reserved example.com domain.
import { runSql } from './sql';

export const SHOP_DB = { databaseName: 'shop', username: 'shop_app', password: 'shop_app' };

export function createShopDatabase(): void {
  runSql(`
CREATE ROLE shop_app LOGIN PASSWORD 'shop_app';
CREATE DATABASE shop OWNER shop_app;
\\connect shop
SET ROLE shop_app;

CREATE TABLE customers (
  id              integer PRIMARY KEY,
  full_name       text NOT NULL,
  email           text NOT NULL,
  city            text NOT NULL,
  account_manager text NOT NULL,
  created_at      timestamptz NOT NULL
);
CREATE TABLE addresses (
  id          integer PRIMARY KEY,
  customer_id integer NOT NULL REFERENCES customers (id),
  street      text NOT NULL,
  postcode    text NOT NULL
);
CREATE TABLE products (
  id    integer PRIMARY KEY,
  sku   text NOT NULL,
  name  text NOT NULL,
  price numeric(8,2) NOT NULL,
  stock integer NOT NULL
);
CREATE TABLE orders (
  id          integer PRIMARY KEY,
  customer_id integer NOT NULL REFERENCES customers (id),
  status      text NOT NULL,
  total       numeric(8,2) NOT NULL,
  created_at  timestamptz NOT NULL
);
CREATE TABLE order_items (
  id         integer PRIMARY KEY,
  order_id   integer NOT NULL REFERENCES orders (id),
  product_id integer NOT NULL REFERENCES products (id),
  quantity   integer NOT NULL
);
CREATE TABLE payments (
  id       integer PRIMARY KEY,
  order_id integer NOT NULL REFERENCES orders (id),
  method   text NOT NULL,
  status   text NOT NULL,
  paid_at  timestamptz
);
CREATE TABLE shipments (
  id         integer PRIMARY KEY,
  order_id   integer NOT NULL REFERENCES orders (id),
  carrier    text NOT NULL,
  shipped_at timestamptz
);
CREATE TABLE login_events (
  id          integer PRIMARY KEY,
  customer_id integer NOT NULL REFERENCES customers (id),
  ip_address  inet NOT NULL,
  occurred_at timestamptz NOT NULL
);

INSERT INTO customers
SELECT g,
       n.full_name,
       lower(replace(n.full_name, ' ', '.')) || g || '@example.com',
       (ARRAY['Berlin','Milan','Prague','Oslo','Zurich','Lyon','Lisbon'])[1 + g % 7],
       (ARRAY['maya.chen@acme.example','priya.nair@acme.example','leo.martin@acme.example'])[1 + g % 3],
       now() - g * interval '1 day'
  FROM generate_series(1, 320) g
  CROSS JOIN LATERAL (
    SELECT (ARRAY['Anna','Marco','Lucia','Tom','Nora','Jonas','Elena','David','Sofia','Peter'])[1 + g % 10]
           || ' ' ||
           (ARRAY['Keller','Rossi','Novak','Berg','Lindt','Moreau','Silva','Hansen','Weber'])[1 + g % 9]
           AS full_name
  ) n;
INSERT INTO addresses SELECT g, g, (g % 90 + 1) || ' Market Street', lpad((10000 + g * 37)::text, 5, '0') FROM generate_series(1, 320) g;
INSERT INTO products
SELECT g, 'SKU-' || (1000 + g),
       (ARRAY['Canvas backpack','Steel bottle','Desk lamp','Wool scarf','Notebook set','Travel mug'])[1 + g % 6],
       round((9 + (g * 791) % 9000 / 100.0)::numeric, 2), (g * 17) % 120
  FROM generate_series(1, 60) g;
INSERT INTO orders
SELECT 1000 + g, 1 + (g * 37) % 320,
       (ARRAY['SHIPPED','SHIPPED','PROCESSING','DELIVERED','DELIVERED','CANCELLED'])[1 + g % 6],
       round((12 + (g * 7919) % 38000 / 100.0)::numeric, 2),
       now() - g * interval '27 minutes'
  FROM generate_series(1, 1480) g;
INSERT INTO order_items SELECT g, 1001 + g % 1480, 1 + g % 60, 1 + g % 3 FROM generate_series(1, 3000) g;
INSERT INTO payments SELECT g, 1000 + g, (ARRAY['CARD','CARD','PAYPAL','INVOICE'])[1 + g % 4], (ARRAY['PAID','PAID','PAID','PENDING'])[1 + g % 4], now() - g * interval '27 minutes' FROM generate_series(1, 1480) g;
INSERT INTO shipments SELECT g, 1000 + g, (ARRAY['DHL','UPS','PostNord'])[1 + g % 3], now() - g * interval '26 minutes' FROM generate_series(1, 1200) g;
INSERT INTO login_events SELECT g, 1 + g % 320, ('203.0.113.' || g % 254)::inet, now() - g * interval '19 minutes' FROM generate_series(1, 2000) g;
ANALYZE customers, addresses, products, orders, order_items, payments, shipments, login_events;
`);
}
