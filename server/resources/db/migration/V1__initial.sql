CREATE TABLE IF NOT EXISTS project_users
(
    id           uuid PRIMARY KEY,
    username     VARCHAR(255)                        NOT NULL,
    display_name VARCHAR(255)                        NOT NULL,
    email        VARCHAR(320)                        NOT NULL,
    created_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);
ALTER TABLE project_users
    ADD CONSTRAINT project_users_username_unique UNIQUE (username);
CREATE TABLE IF NOT EXISTS projects
(
    id            uuid PRIMARY KEY,
    "name"        VARCHAR(255)                        NOT NULL,
    description   TEXT                                NOT NULL,
    owner_user_id uuid                                NOT NULL,
    created_at    TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at    TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT fk_projects_owner_user_id__id FOREIGN KEY (owner_user_id) REFERENCES project_users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE TABLE IF NOT EXISTS project_memberships
(
    project_id uuid,
    user_id    uuid,
    "role"     VARCHAR(16)                         NOT NULL,
    joined_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_project_memberships PRIMARY KEY (project_id, user_id),
    CONSTRAINT fk_project_memberships_project_id__id FOREIGN KEY (project_id) REFERENCES projects (id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_project_memberships_user_id__id FOREIGN KEY (user_id) REFERENCES project_users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE TABLE IF NOT EXISTS project_expense_categories
(
    project_id      uuid,
    "position"      INT,
    category_name   VARCHAR(255)                        NOT NULL,
    normalized_name VARCHAR(255)                        NOT NULL,
    created_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_project_expense_categories PRIMARY KEY (project_id, "position"),
    CONSTRAINT fk_project_expense_categories_project_id__id FOREIGN KEY (project_id) REFERENCES projects (id) ON DELETE CASCADE ON UPDATE RESTRICT
);
ALTER TABLE project_expense_categories
    ADD CONSTRAINT uq_project_expense_category_name UNIQUE (project_id, normalized_name);
CREATE TABLE IF NOT EXISTS project_invitations
(
    id               uuid PRIMARY KEY,
    project_id       uuid                                NOT NULL,
    project_name     VARCHAR(255)                        NOT NULL,
    inviter_user_id  uuid                                NOT NULL,
    inviter_username VARCHAR(255)                        NOT NULL,
    invitee_user_id  uuid                                NOT NULL,
    invitee_username VARCHAR(255)                        NOT NULL,
    status           VARCHAR(16)                         NOT NULL,
    created_at       TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at       TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT fk_project_invitations_project_id__id FOREIGN KEY (project_id) REFERENCES projects (id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_project_invitations_inviter_user_id__id FOREIGN KEY (inviter_user_id) REFERENCES project_users (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_project_invitations_invitee_user_id__id FOREIGN KEY (invitee_user_id) REFERENCES project_users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE TABLE IF NOT EXISTS project_expenses
(
    id                uuid PRIMARY KEY,
    project_id        uuid                                NOT NULL,
    title             VARCHAR(255)                        NOT NULL,
    category          VARCHAR(64)                         NOT NULL,
    category_name     VARCHAR(255)                        NULL,
    total_amount      DECIMAL(19, 4)                      NOT NULL,
    currency          VARCHAR(8)                          NOT NULL,
    transaction_date  DATE                                NOT NULL,
    paying_partner_id uuid                                NOT NULL,
    notes             TEXT                                NOT NULL,
    created_at        TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at        TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT fk_project_expenses_project_id__id FOREIGN KEY (project_id) REFERENCES projects (id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_project_expenses_paying_partner_id__id FOREIGN KEY (paying_partner_id) REFERENCES project_users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE TABLE IF NOT EXISTS project_expense_splits
(
    expense_id   uuid,
    partner_id   uuid,
    share_amount DECIMAL(19, 4)                      NOT NULL,
    due_date     DATE                                NOT NULL,
    created_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_project_expense_splits PRIMARY KEY (expense_id, partner_id),
    CONSTRAINT fk_project_expense_splits_expense_id__id FOREIGN KEY (expense_id) REFERENCES project_expenses (id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_project_expense_splits_partner_id__id FOREIGN KEY (partner_id) REFERENCES project_users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE TABLE IF NOT EXISTS project_tranches
(
    id               uuid PRIMARY KEY,
    project_id       uuid                                NOT NULL,
    partner_id       uuid                                NOT NULL,
    amount           DECIMAL(19, 4)                      NOT NULL,
    payment_date     DATE                                NOT NULL,
    notes            TEXT                                NOT NULL,
    reference_number VARCHAR(255)                        NOT NULL,
    created_at       TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at       TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT fk_project_tranches_project_id__id FOREIGN KEY (project_id) REFERENCES projects (id) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT fk_project_tranches_partner_id__id FOREIGN KEY (partner_id) REFERENCES project_users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE TABLE IF NOT EXISTS legacy_partners
(
    id         uuid PRIMARY KEY,
    "name"     VARCHAR(255)                        NOT NULL,
    email      VARCHAR(320)                        NOT NULL,
    phone      VARCHAR(64)                         NOT NULL,
    fcm_token  TEXT                                NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);
CREATE TABLE IF NOT EXISTS legacy_expenses
(
    id         uuid PRIMARY KEY,
    payload    TEXT                                NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);
CREATE TABLE IF NOT EXISTS legacy_tranches
(
    id           uuid PRIMARY KEY,
    partner_id   uuid                                NOT NULL,
    payment_date DATE                                NOT NULL,
    payload      TEXT                                NOT NULL,
    created_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);
CREATE TABLE IF NOT EXISTS legacy_notifications
(
    id          uuid PRIMARY KEY,
    partner_id  uuid                                NOT NULL,
    "timestamp" TIMESTAMP                           NOT NULL,
    payload     TEXT                                NOT NULL,
    created_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);
