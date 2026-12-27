INSERT INTO one_auth_principal (token_sha256,user_id,tenant_id,dept_id,device_scopes,role,enabled,expires_at) VALUES
('6bbd31d6ef9ab9433fa345dbbe74d514396c9ca5faa13eb86e83cbedfb01a888','DEMO-D74-R1-USER','d74','DEMO-D74','["DEV-X9-001"]','USER',1,DATE_ADD(NOW(),INTERVAL 1 DAY)),
('c7c75e4fe35aa93bc9bcf5d31ad3de98b367b167a35559cbec7aa1c649b95545','DEMO-D74-R1-ADMIN','d74','DEMO-D74','["*"]','ADMIN',1,DATE_ADD(NOW(),INTERVAL 1 DAY)),
('f2759771bb029c20e524dd81531e66d152bb56c71d13104e79eb7f1cd7d5e353','DEMO-D74-R1-DIS','d74','DEMO-D74','["DEV-X9-001"]','USER',0,DATE_ADD(NOW(),INTERVAL 1 DAY))
ON DUPLICATE KEY UPDATE enabled=VALUES(enabled);