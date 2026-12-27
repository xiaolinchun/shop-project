-- 测试库结构（H2 MySQL 兼容模式），与 online_shop_v3.sql 保持一致
DROP TABLE IF EXISTS order_item;
DROP TABLE IF EXISTS orders;
DROP TABLE IF EXISTS cart_item;
DROP TABLE IF EXISTS favorite;
DROP TABLE IF EXISTS product;
DROP TABLE IF EXISTS category;
DROP TABLE IF EXISTS buyer_account;
DROP TABLE IF EXISTS seller;

CREATE TABLE seller (
    username      VARCHAR(64)  NOT NULL PRIMARY KEY,
    password_hash VARCHAR(255) NOT NULL,
    token         VARCHAR(64)
);

CREATE TABLE buyer_account (
    id                    INT AUTO_INCREMENT PRIMARY KEY,
    username              VARCHAR(64)  NOT NULL,
    password_hash         VARCHAR(255) NOT NULL,
    phone                 VARCHAR(64)  NOT NULL,
    default_trade_location VARCHAR(255),
    token                 VARCHAR(64),
    created_at            TIMESTAMP    NOT NULL,
    CONSTRAINT uk_buyer_username UNIQUE (username)
);

CREATE TABLE category (
    id            INT AUTO_INCREMENT PRIMARY KEY,
    parent_id     INT          NOT NULL DEFAULT 0,
    category_name VARCHAR(128) NOT NULL,
    CONSTRAINT uk_parent_name UNIQUE (parent_id, category_name)
);

CREATE TABLE product (
    id           INT AUTO_INCREMENT PRIMARY KEY,
    name         VARCHAR(255)   NOT NULL,
    description  TEXT,
    image_urls   TEXT,
    price        DECIMAL(10, 2) NOT NULL,
    sale_price   DECIMAL(10, 2),
    sale_start_at TIMESTAMP,
    sale_end_at  TIMESTAMP,
    status       VARCHAR(20)    NOT NULL,
    off_reason   VARCHAR(20),
    stock        INT            NOT NULL DEFAULT 0,
    published_at TIMESTAMP      NOT NULL,
    closed_at    TIMESTAMP,
    seller_id    VARCHAR(64)    NOT NULL,
    category_id  INT            NOT NULL
);

CREATE TABLE orders (
    id               INT AUTO_INCREMENT PRIMARY KEY,
    order_no         VARCHAR(32)    NOT NULL,
    status           VARCHAR(20)    NOT NULL,
    total_amount     DECIMAL(10, 2) NOT NULL,
    buyer_account_id INT            NOT NULL,
    created_at       TIMESTAMP      NOT NULL,
    updated_at       TIMESTAMP      NOT NULL,
    CONSTRAINT uk_order_no UNIQUE (order_no)
);

CREATE TABLE order_item (
    id           INT AUTO_INCREMENT PRIMARY KEY,
    order_id     INT            NOT NULL,
    product_id   INT            NOT NULL,
    product_name VARCHAR(255)   NOT NULL,
    unit_price   DECIMAL(10, 2) NOT NULL,
    quantity     INT            NOT NULL
);

CREATE TABLE cart_item (
    id               INT AUTO_INCREMENT PRIMARY KEY,
    buyer_account_id INT NOT NULL,
    product_id       INT NOT NULL,
    quantity         INT NOT NULL DEFAULT 1,
    created_at       TIMESTAMP NOT NULL,
    updated_at       TIMESTAMP NOT NULL,
    CONSTRAINT uk_cart_buyer_product UNIQUE (buyer_account_id, product_id)
);

CREATE TABLE favorite (
    id               INT AUTO_INCREMENT PRIMARY KEY,
    buyer_account_id INT NOT NULL,
    product_id       INT NOT NULL,
    created_at       TIMESTAMP NOT NULL,
    CONSTRAINT uk_favorite_buyer_product UNIQUE (buyer_account_id, product_id)
);
