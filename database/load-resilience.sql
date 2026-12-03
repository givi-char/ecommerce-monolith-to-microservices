-- Additive tables. Each service owns its own operation journal.
CREATE TABLE IF NOT EXISTS checkout_requests (
  user_id BIGINT NOT NULL,
  key_hash VARCHAR(64) NOT NULL,
  request_hash VARCHAR(64) NOT NULL,
  saga_id VARCHAR(36) NOT NULL UNIQUE,
  state VARCHAR(20) NOT NULL,
  order_id BIGINT NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (user_id,key_hash),
  INDEX idx_checkout_recovery (state,updated_at)
);
CREATE TABLE IF NOT EXISTS product_inventory_outbox (
  product_id BIGINT PRIMARY KEY,
  state VARCHAR(30) NOT NULL,
  next_attempt DATETIME(6) NOT NULL,
  INDEX idx_inventory_provisioning (state,next_attempt)
);
CREATE TABLE IF NOT EXISTS inventory_operations (
  operation_id VARCHAR(36) PRIMARY KEY,
  product_id BIGINT NOT NULL,
  quantity INT NOT NULL,
  state VARCHAR(20) NOT NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS order_stock_operations (
  operation_id VARCHAR(36) PRIMARY KEY,
  saga_id VARCHAR(36) NOT NULL,
  product_id BIGINT NOT NULL,
  quantity INT NOT NULL,
  state VARCHAR(20) NOT NULL,
  order_id BIGINT NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_stock_saga (saga_id),
  INDEX idx_stock_recovery (state, updated_at)
);
