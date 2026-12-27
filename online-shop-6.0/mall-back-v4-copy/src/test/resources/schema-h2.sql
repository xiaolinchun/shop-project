-- ============================================================
-- 接口测试用 H2（MySQL 兼容模式）表结构
-- 与 online_shop_v4.sql 保持一致，仅去掉 MySQL 专有引擎/字符集声明
-- ============================================================

-- Agent 阶段二：视图依赖 product_sku / product，先删视图
DROP VIEW IF EXISTS v_agent_sku_sellable;
DROP VIEW IF EXISTS v_agent_sku_feed;
DROP TABLE IF EXISTS agent_chat_message;
DROP TABLE IF EXISTS agent_checkout_callback_log;
DROP TABLE IF EXISTS agent_checkout_message;
DROP TABLE IF EXISTS agent_checkout_session_item;
DROP TABLE IF EXISTS agent_checkout_session;
DROP TABLE IF EXISTS agent_cart_item;
DROP TABLE IF EXISTS agent_cart;
DROP TABLE IF EXISTS product_sku;

DROP TABLE IF EXISTS mock_channel_txn;
DROP TABLE IF EXISTS refund_record;
DROP TABLE IF EXISTS payment_record;
DROP TABLE IF EXISTS review;
DROP TABLE IF EXISTS after_sales_order;
DROP TABLE IF EXISTS logistics_tracking;
DROP TABLE IF EXISTS logistics_provider;
DROP TABLE IF EXISTS address;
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

CREATE TABLE category (
    id            INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    parent_id     INT          NOT NULL DEFAULT 0,
    category_name VARCHAR(128) NOT NULL,
    CONSTRAINT uk_parent_name UNIQUE (parent_id, category_name)
);

CREATE TABLE buyer_account (
    id                     INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    username               VARCHAR(64)  NOT NULL,
    password_hash          VARCHAR(255) NOT NULL,
    phone                  VARCHAR(64)  NOT NULL,
    default_trade_location VARCHAR(255),
    token                  VARCHAR(64),
    created_at             TIMESTAMP    NOT NULL,
    CONSTRAINT uk_buyer_username UNIQUE (username),
    CONSTRAINT uk_buyer_token UNIQUE (token)
);

CREATE TABLE product (
    id            INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name          VARCHAR(255)  NOT NULL,
    description   CLOB,
    image_urls    CLOB,
    price         DECIMAL(10, 2) NOT NULL,
    sale_price    DECIMAL(10, 2),
    sale_start_at TIMESTAMP,
    sale_end_at   TIMESTAMP,
    status        VARCHAR(20)   NOT NULL,
    off_reason    VARCHAR(20),
    stock         INT           NOT NULL DEFAULT 0,
    published_at  TIMESTAMP     NOT NULL,
    closed_at     TIMESTAMP,
    seller_id     VARCHAR(64)   NOT NULL,
    category_id   INT           NOT NULL,
    CONSTRAINT fk_product_seller FOREIGN KEY (seller_id) REFERENCES seller (username),
    CONSTRAINT fk_product_category FOREIGN KEY (category_id) REFERENCES category (id)
);

-- Agent 阶段一/二：SKU 表（对应 A-交付 01-sku-model-migration.sql）
CREATE TABLE product_sku (
    id               INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    product_id       INT           NOT NULL,
    sku_code         VARCHAR(64)   NOT NULL,
    spec_name        VARCHAR(128)  NOT NULL DEFAULT '标准版',
    attributes       CLOB,
    price_cents      INT           NOT NULL,
    sale_price_cents INT,
    sale_start_at    TIMESTAMP,
    sale_end_at      TIMESTAMP,
    stock            INT           NOT NULL DEFAULT 0,
    status           VARCHAR(20)   NOT NULL DEFAULT 'ONLINE',
    image_urls       CLOB,
    published_at     TIMESTAMP,
    created_at       TIMESTAMP     NOT NULL,
    updated_at       TIMESTAMP     NOT NULL,
    CONSTRAINT uk_sku_code UNIQUE (sku_code)
);

CREATE TABLE cart_item (
    id               INT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    buyer_account_id INT       NOT NULL,
    product_id       INT       NOT NULL,
    quantity         INT       NOT NULL DEFAULT 1,
    created_at       TIMESTAMP NOT NULL,
    updated_at       TIMESTAMP NOT NULL,
    CONSTRAINT uk_cart_buyer_product UNIQUE (buyer_account_id, product_id),
    CONSTRAINT fk_cart_buyer FOREIGN KEY (buyer_account_id) REFERENCES buyer_account (id),
    CONSTRAINT fk_cart_product FOREIGN KEY (product_id) REFERENCES product (id)
);

CREATE TABLE favorite (
    id               INT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    buyer_account_id INT       NOT NULL,
    product_id       INT       NOT NULL,
    created_at       TIMESTAMP NOT NULL,
    CONSTRAINT uk_fav_buyer_product UNIQUE (buyer_account_id, product_id),
    CONSTRAINT fk_favorite_buyer FOREIGN KEY (buyer_account_id) REFERENCES buyer_account (id),
    CONSTRAINT fk_favorite_product FOREIGN KEY (product_id) REFERENCES product (id)
);

CREATE TABLE address (
    id               INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    buyer_account_id INT          NOT NULL,
    name             VARCHAR(64)  NOT NULL,
    phone            VARCHAR(32)  NOT NULL,
    province         VARCHAR(64)  NOT NULL,
    city             VARCHAR(64)  NOT NULL,
    district         VARCHAR(64)  NOT NULL,
    detail           VARCHAR(255) NOT NULL,
    is_default       BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMP    NOT NULL,
    updated_at       TIMESTAMP    NOT NULL,
    CONSTRAINT fk_address_buyer FOREIGN KEY (buyer_account_id) REFERENCES buyer_account (id)
);

CREATE TABLE orders (
    id                 INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_no           VARCHAR(32)   NOT NULL,
    status             VARCHAR(20)   NOT NULL,
    total_amount       DECIMAL(10, 2) NOT NULL,
    buyer_account_id   INT           NOT NULL,
    payment_channel    VARCHAR(20),
    paid_at            TIMESTAMP,
    address_name       VARCHAR(64)   NOT NULL,
    address_phone      VARCHAR(32)   NOT NULL,
    address_province   VARCHAR(64)   NOT NULL,
    address_city       VARCHAR(64)   NOT NULL,
    address_district   VARCHAR(64)   NOT NULL,
    address_detail     VARCHAR(255)  NOT NULL,
    logistics_provider VARCHAR(128),
    waybill_no         VARCHAR(64),
    created_at         TIMESTAMP     NOT NULL,
    updated_at         TIMESTAMP     NOT NULL,
    CONSTRAINT uk_order_no UNIQUE (order_no),
    CONSTRAINT fk_order_buyer FOREIGN KEY (buyer_account_id) REFERENCES buyer_account (id)
);

CREATE TABLE order_item (
    id           INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id     INT           NOT NULL,
    product_id   INT           NOT NULL,
    product_name VARCHAR(255)  NOT NULL,
    unit_price   DECIMAL(10, 2) NOT NULL,
    quantity     INT           NOT NULL,
    CONSTRAINT fk_item_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT fk_item_product FOREIGN KEY (product_id) REFERENCES product (id)
);

CREATE TABLE payment_record (
    id             INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    payment_no     VARCHAR(32)   NOT NULL,
    order_no       VARCHAR(32)   NOT NULL,
    order_id       INT           NOT NULL,
    channel        VARCHAR(20)   NOT NULL,
    amount         DECIMAL(10, 2) NOT NULL,
    status         VARCHAR(20)   NOT NULL,
    channel_txn_no VARCHAR(64),
    paid_at        TIMESTAMP,
    created_at     TIMESTAMP     NOT NULL,
    CONSTRAINT uk_payment_no UNIQUE (payment_no),
    CONSTRAINT uk_channel_txn_no UNIQUE (channel_txn_no),
    CONSTRAINT fk_payment_order FOREIGN KEY (order_id) REFERENCES orders (id)
);

CREATE TABLE refund_record (
    id             INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    refund_no      VARCHAR(32)   NOT NULL,
    payment_no     VARCHAR(32)   NOT NULL,
    after_sales_no VARCHAR(32),
    order_id       INT           NOT NULL,
    amount         DECIMAL(10, 2) NOT NULL,
    channel        VARCHAR(20)   NOT NULL,
    status         VARCHAR(20)   NOT NULL,
    created_at     TIMESTAMP     NOT NULL,
    CONSTRAINT uk_refund_no UNIQUE (refund_no),
    CONSTRAINT fk_refund_order FOREIGN KEY (order_id) REFERENCES orders (id)
);

CREATE TABLE after_sales_order (
    id                  INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    after_sales_no      VARCHAR(32)   NOT NULL,
    order_id            INT           NOT NULL,
    order_item_id       INT           NOT NULL,
    buyer_account_id    INT           NOT NULL,
    product_id          INT           NOT NULL,
    product_name        VARCHAR(255)  NOT NULL,
    title               VARCHAR(128)  NOT NULL,
    description         VARCHAR(1000) NOT NULL,
    images              CLOB,
    status              VARCHAR(20)   NOT NULL,
    result              VARCHAR(32),
    result_at           TIMESTAMP,
    return_waybill_no   VARCHAR(64),
    exchange_waybill_no VARCHAR(64),
    created_at          TIMESTAMP     NOT NULL,
    updated_at          TIMESTAMP     NOT NULL,
    CONSTRAINT uk_after_sales_no UNIQUE (after_sales_no),
    CONSTRAINT fk_as_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT fk_as_item FOREIGN KEY (order_item_id) REFERENCES order_item (id)
);

CREATE TABLE review (
    id               INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id         INT          NOT NULL,
    order_item_id    INT          NOT NULL,
    product_id       INT          NOT NULL,
    buyer_account_id INT          NOT NULL,
    rating           INT          NOT NULL,
    content          VARCHAR(200),
    images           CLOB,
    created_at       TIMESTAMP    NOT NULL,
    CONSTRAINT uk_review_item UNIQUE (order_item_id),
    CONSTRAINT fk_review_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT fk_review_item FOREIGN KEY (order_item_id) REFERENCES order_item (id)
);

CREATE TABLE logistics_provider (
    id         INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name       VARCHAR(128) NOT NULL,
    created_at TIMESTAMP    NOT NULL,
    CONSTRAINT uk_provider_name UNIQUE (name)
);

CREATE TABLE logistics_tracking (
    id          INT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id    INT          NOT NULL,
    waybill_no  VARCHAR(64)  NOT NULL,
    status      VARCHAR(32)  NOT NULL,
    description VARCHAR(255),
    tracked_at  TIMESTAMP    NOT NULL,
    created_at  TIMESTAMP    NOT NULL,
    CONSTRAINT fk_tracking_order FOREIGN KEY (order_id) REFERENCES orders (id)
);

CREATE TABLE mock_channel_txn (
    id             INT           NOT NULL AUTO_INCREMENT PRIMARY KEY,
    channel_txn_no VARCHAR(64)   NOT NULL,
    payment_no     VARCHAR(32)   NOT NULL,
    channel        VARCHAR(20)   NOT NULL,
    amount         DECIMAL(10, 2) NOT NULL,
    mock_result    VARCHAR(20)   NOT NULL,
    callback_at    TIMESTAMP     NOT NULL,
    created_at     TIMESTAMP     NOT NULL,
    CONSTRAINT uk_txn_no UNIQUE (channel_txn_no)
);

-- ------------------------------------------------------------
-- Agent 阶段一/二：商品数据视图（H2 版，对应 A-交付 02-agent-product-views.sql）
-- 测试库无 sku_id 预占明细，可卖量简化为账面库存
-- ------------------------------------------------------------
CREATE VIEW v_agent_sku_feed AS
SELECT
    s.sku_code AS id,
    s.sku_code AS sku,
    s.product_id AS product_id,
    CONCAT(p.name,
           CASE WHEN s.spec_name = '标准版' THEN ''
                ELSE CONCAT(' ', s.spec_name) END) AS name,
    s.price_cents AS price_cents,
    s.sale_price_cents AS sale_price_cents,
    CASE
        WHEN s.sale_price_cents IS NOT NULL
         AND s.sale_start_at IS NOT NULL
         AND s.sale_end_at IS NOT NULL
         AND LOCALTIMESTAMP >= s.sale_start_at
         AND LOCALTIMESTAMP <= s.sale_end_at
        THEN s.sale_price_cents
        ELSE s.price_cents
    END AS current_price_cents,
    s.stock AS book_stock,
    GREATEST(s.stock, 0) AS stock,
    c.category_name AS category,
    p.category_id AS category_id,
    p.description AS description,
    COALESCE(s.image_urls, p.image_urls) AS images,
    s.attributes AS attributes,
    COALESCE(s.published_at, s.created_at) AS created_at,
    s.updated_at AS updated_at,
    s.published_at AS published_at,
    p.status AS spu_status,
    s.status AS sku_status
FROM product_sku s
JOIN product p ON p.id = s.product_id
LEFT JOIN category c ON c.id = p.category_id;

CREATE VIEW v_agent_sku_sellable AS
SELECT *
FROM v_agent_sku_feed
WHERE spu_status = 'ONLINE'
  AND sku_status = 'ONLINE';

-- ------------------------------------------------------------
-- Agent 阶段二（C）：购物车主表 / 行表
-- 与 Web 端 cart_item 相互独立，见 C-交付/sql/01-agent-cart-tables.sql
-- ------------------------------------------------------------
CREATE TABLE agent_cart (
    id          VARCHAR(64)  NOT NULL PRIMARY KEY,
    buyer_email VARCHAR(255),
    currency    VARCHAR(8)   NOT NULL,
    status      VARCHAR(16)  NOT NULL,
    expires_at  TIMESTAMP    NOT NULL,
    created_at  TIMESTAMP    NOT NULL,
    updated_at  TIMESTAMP    NOT NULL
);

CREATE TABLE agent_cart_item (
    id               VARCHAR(64)  NOT NULL PRIMARY KEY,
    cart_id          VARCHAR(64)  NOT NULL,
    sku_code         VARCHAR(64)  NOT NULL,
    sku_name         VARCHAR(255) NOT NULL,
    unit_price_cents INT          NOT NULL,
    quantity         INT          NOT NULL,
    sort_no          INT          NOT NULL,
    created_at       TIMESTAMP    NOT NULL,
    updated_at       TIMESTAMP    NOT NULL,
    CONSTRAINT fk_agent_cart_item FOREIGN KEY (cart_id) REFERENCES agent_cart (id)
);

-- ------------------------------------------------------------
-- Agent 阶段三（A）：结算会话主表 / 行快照 / 消息 / 回调日志
-- 对应 A2-交付/sql/03-agent-checkout-tables.sql
-- ------------------------------------------------------------
CREATE TABLE agent_checkout_session (
    id                  VARCHAR(64)  NOT NULL PRIMARY KEY,
    status              VARCHAR(16)  NOT NULL,
    currency            VARCHAR(8)   NOT NULL,
    buyer_id            VARCHAR(128),
    buyer_name          VARCHAR(128),
    buyer_email         VARCHAR(255),
    buyer_phone         VARCHAR(64),
    cart_id             VARCHAR(64),
    idempotency_key     VARCHAR(255),
    request_hash        CHAR(32),
    subtotal_cents      BIGINT       NOT NULL,
    total_cents         BIGINT       NOT NULL,
    expires_at          TIMESTAMP    NOT NULL,
    callback_url        VARCHAR(512),
    callback_status     VARCHAR(16)  NOT NULL,
    callback_attempts   INT          NOT NULL,
    last_callback_at    TIMESTAMP,
    last_callback_error VARCHAR(512),
    order_id            INT,
    order_no            VARCHAR(32),
    order_permalink_url VARCHAR(512),
    completed_at        TIMESTAMP,
    canceled_at         TIMESTAMP,
    created_at          TIMESTAMP    NOT NULL,
    updated_at          TIMESTAMP    NOT NULL,
    CONSTRAINT uk_checkout_session_idem UNIQUE (idempotency_key)
);

CREATE TABLE agent_checkout_session_item (
    id               VARCHAR(64)  NOT NULL PRIMARY KEY,
    session_id       VARCHAR(64)  NOT NULL,
    sku_code         VARCHAR(64)  NOT NULL,
    sku_name         VARCHAR(255) NOT NULL,
    unit_price_cents BIGINT       NOT NULL,
    quantity         INT          NOT NULL,
    line_total_cents BIGINT       NOT NULL,
    sort_no          INT          NOT NULL,
    created_at       TIMESTAMP    NOT NULL,
    updated_at       TIMESTAMP    NOT NULL,
    CONSTRAINT uk_checkout_item_session_sku UNIQUE (session_id, sku_code),
    CONSTRAINT fk_checkout_item_session FOREIGN KEY (session_id) REFERENCES agent_checkout_session (id)
);

CREATE TABLE agent_checkout_message (
    id           VARCHAR(64)  NOT NULL PRIMARY KEY,
    session_id   VARCHAR(64)  NOT NULL,
    seq          INT          NOT NULL,
    message_role VARCHAR(16)  NOT NULL,
    message_type VARCHAR(16)  NOT NULL,
    content      TEXT         NOT NULL,
    param_path   VARCHAR(255),
    created_at   TIMESTAMP    NOT NULL,
    updated_at   TIMESTAMP    NOT NULL,
    CONSTRAINT uk_checkout_msg_session_seq UNIQUE (session_id, seq),
    CONSTRAINT fk_checkout_msg_session FOREIGN KEY (session_id) REFERENCES agent_checkout_session (id)
);

CREATE TABLE agent_checkout_callback_log (
    id            VARCHAR(64)  NOT NULL PRIMARY KEY,
    session_id    VARCHAR(64)  NOT NULL,
    event_type    VARCHAR(64)  NOT NULL,
    target_url    VARCHAR(512),
    payload       TEXT         NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    attempts      INT          NOT NULL,
    max_attempts  INT          NOT NULL,
    next_retry_at TIMESTAMP,
    last_error    VARCHAR(512),
    created_at    TIMESTAMP    NOT NULL,
    updated_at    TIMESTAMP    NOT NULL,
    CONSTRAINT fk_checkout_cb_session FOREIGN KEY (session_id) REFERENCES agent_checkout_session (id)
);

-- ------------------------------------------------------------
-- Agent 阶段四（B）：商家智能体对话消息表
-- 对应 B2-交付/sql/02-agent-chat-message-table.sql
-- ------------------------------------------------------------
CREATE TABLE agent_chat_message (
    id              VARCHAR(64)  NOT NULL PRIMARY KEY,
    chat_session_id VARCHAR(128) NOT NULL,
    seq             INT          NOT NULL,
    message_role    VARCHAR(16)  NOT NULL,
    message_type    VARCHAR(16)  NOT NULL,
    content         TEXT         NOT NULL,
    product_ids     VARCHAR(512),
    param_path      VARCHAR(255),
    created_at      TIMESTAMP    NOT NULL,
    updated_at      TIMESTAMP    NOT NULL,
    CONSTRAINT uk_chat_msg_session_seq UNIQUE (chat_session_id, seq)
);

-- ------------------------------------------------------------
-- Agent access (deliverable B): idempotency cache table
-- ------------------------------------------------------------
DROP TABLE IF EXISTS agent_idempotency;
CREATE TABLE agent_idempotency (
    idem_key      VARCHAR(255) NOT NULL,
    endpoint      VARCHAR(255) NOT NULL,
    request_hash  CHAR(32)     NOT NULL,
    response_code INT          NOT NULL,
    response_body TEXT,
    created_at    TIMESTAMP    NOT NULL,
    PRIMARY KEY (idem_key, endpoint)
);
