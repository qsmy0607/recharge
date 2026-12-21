CREATE TABLE gateway_profile (
 id INT PRIMARY KEY, name VARCHAR(64) NOT NULL, val VARCHAR(512) NOT NULL DEFAULT ''
);
INSERT INTO gateway_profile(id,name) VALUES (1,'主网关'),(2,'备用网关1'),(3,'备用网关2');
CREATE TABLE gateway_node (
 id INT PRIMARY KEY, name VARCHAR(64) NOT NULL, param VARCHAR(96) NOT NULL DEFAULT 'CHATPROXY',
 applied VARCHAR(512), active_id INT, target_id INT, desired VARCHAR(512), job VARCHAR(36),
 state VARCHAR(32) NOT NULL DEFAULT 'idle', started BIGINT DEFAULT 0, seen BIGINT DEFAULT 0
);
INSERT INTO gateway_node(id,name) VALUES (1,'服务器 1'),(2,'服务器 2'),(3,'服务器 3');
