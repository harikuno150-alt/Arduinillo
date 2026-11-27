CREATE TABLE IF NOT EXISTS schema_migration (
    version INT PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS barrier (
    id VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    key_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    position VARCHAR(10) CHECK (position IN ('ABIERTA', 'CERRADA')),
    last_seen BIGINT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS account (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    password_hash TEXT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    deleted BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS department (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(60) NOT NULL UNIQUE,
    admin_id BIGINT NOT NULL UNIQUE,
    barrier_id VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    FOREIGN KEY (admin_id) REFERENCES account(id),
    FOREIGN KEY (barrier_id) REFERENCES barrier(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS resident (
    account_id BIGINT PRIMARY KEY,
    department_id BIGINT NOT NULL,
    FOREIGN KEY (account_id) REFERENCES account(id),
    FOREIGN KEY (department_id) REFERENCES department(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS credential (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    uid VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    kind VARCHAR(10) NOT NULL CHECK (kind IN ('TARJETA', 'LLAVERO')),
    state VARCHAR(10) NOT NULL CHECK (state IN ('ACTIVO', 'INACTIVO', 'PERDIDO', 'BLOQUEADO')),
    department_id BIGINT NOT NULL,
    owner_id BIGINT NOT NULL,
    registered_by BIGINT NOT NULL,
    CHECK (REGEXP_LIKE(uid, '^([0-9A-F]{8}|[0-9A-F]{14}|[0-9A-F]{20})$', 'c')),
    FOREIGN KEY (department_id) REFERENCES department(id),
    FOREIGN KEY (owner_id) REFERENCES account(id),
    FOREIGN KEY (registered_by) REFERENCES account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS access_event (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    barrier_id VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    department_id BIGINT,
    actor_id BIGINT,
    actor_name VARCHAR(120),
    credential_id BIGINT,
    uid VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin,
    source VARCHAR(10) NOT NULL CHECK (source IN ('RFID', 'DIGITAL', 'REVISION', 'MANUAL')),
    result VARCHAR(10) NOT NULL CHECK (result IN ('PERMITIDO', 'DENEGADO', 'PENDIENTE', 'VENCIDO')),
    reason VARCHAR(40),
    created_at BIGINT NOT NULL,
    expires_at BIGINT,
    decided_by BIGINT,
    app_actor_id BIGINT GENERATED ALWAYS AS (CASE WHEN source <> 'RFID' THEN actor_id END) STORED,
    rfid_barrier_id VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (CASE WHEN source = 'RFID' THEN barrier_id END) STORED,
    UNIQUE KEY event_app_request (app_actor_id, request_id),
    UNIQUE KEY event_rfid_request (rfid_barrier_id, request_id),
    KEY event_department_time (department_id, created_at DESC),
    FOREIGN KEY (barrier_id) REFERENCES barrier(id),
    FOREIGN KEY (department_id) REFERENCES department(id),
    FOREIGN KEY (actor_id) REFERENCES account(id),
    FOREIGN KEY (credential_id) REFERENCES credential(id),
    FOREIGN KEY (decided_by) REFERENCES account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS barrier_order (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    position VARCHAR(10) NOT NULL CHECK (position IN ('ABIERTA', 'CERRADA', 'DENEGAR')),
    state VARCHAR(10) NOT NULL CHECK (state IN ('EN_COLA', 'ENVIADA', 'CONFIRMADA', 'VENCIDA')),
    expires_at BIGINT NOT NULL,
    confirmed_at BIGINT,
    KEY barrier_order_state (state, expires_at),
    FOREIGN KEY (id) REFERENCES access_event(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS app_session (
    token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    account_id BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    FOREIGN KEY (account_id) REFERENCES account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

INSERT INTO schema_migration (version) VALUES (1) ON DUPLICATE KEY UPDATE version = 1;
