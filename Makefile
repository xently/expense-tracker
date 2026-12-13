.PHONY: help oauth2 web kamal docker vault destroy update-hosts keycloak setup-keycloak deploy deploy-server deploy-server-dev deploy-web deploy-check-secrets deploy-check-web-secrets deploy-teardown deploy-server-teardown deploy-server-dev-teardown deploy-web-teardown fix-ruby ruby-upgrade

VERSION ?= 1.1.0
DEST ?= invalid
MAX_ATTEMPTS ?= 5
COMPOSE_PROJECT_DIR ?= .
LOG_OUT_DIR ?= .logs
LOG_DUMP_LINES ?= 2500000
SERVICES := svc-monolith
DEPLOY_TARGETS := $(addprefix deploy-, $(SERVICES))
LOG_DUMP_TARGETS := $(addprefix dump-logs-, $(SERVICES))

# Disable pseudo-TTY allocation for `docker compose exec` when stdin is not a
# terminal (e.g. in CI), otherwise the command fails with "the input device is
# not a TTY".
EXEC_FLAGS ?= $(shell [ -t 0 ] || echo -T)

# Host directories mounted into the server container (see `volumes` in config/deploy.yml and config/deploy.dev.yml).
KAMAL_VOLUME_DIRS ?= /repos/expense-tracker/logs
KAMAL_DEV_VOLUME_DIRS ?= /repos/expense-tracker-dev/logs
# UID:GID of the `app` user the container runs as (see config/core/Dockerfile).
KAMAL_APP_UID ?= 1000:1000

# Environment variables `.kamal/secrets` reads from the shell running `make deploy`. Kamal silently
# expands unset variables to empty strings, which then only surfaces as startup failures, so refuse
# to deploy unless every one of them is set and non-empty.
KAMAL_REQUIRED_SECRETS ?= $(shell [ -f .kamal/secrets ] && awk -F'=\\$$' '!/^[[:space:]]*\#/ && NF > 1 {sub(/[[:space:]].*/, "", $$2); if (!seen[$$2]++) print $$2}' .kamal/secrets)

# Safe List Reversal Function (prevents 'references itself' error)
reverse = $(if $(1),$(call reverse,$(wordlist 2,$(words $(1)),$(1)))) $(firstword $(1))
REVERSE_SERVICES := $(call reverse,$(SERVICES))
TEARDOWN_TARGETS := $(addprefix teardown-, $(REVERSE_SERVICES))

# --- THE REUSABLE MACRO ---
# $(1) = The full command to execute
define run_with_retry
	@printf "▶️ Running: \033[0;36m$(1)\033[0m...\n"; \
	attempt=0; \
	until $(1); do \
		attempt=$$((attempt + 1)); \
		if [ $$attempt -eq $(MAX_ATTEMPTS) ]; then \
			printf "\033[0;31m❌ \033[0;33m$(1)\033[0;31m failed after $(MAX_ATTEMPTS) attempts!\033[0m\n"; \
			exit 1; \
		fi; \
		wait=$$((attempt * 3)); \
		printf "\033[0;33m$(1)\033[0m failed! Retrying in $${wait}s...\n"; \
		sleep $$wait; \
	done; \
	printf "\033[0;32m✅ \033[0;36m$(1)\033[0;32m succeeded!\033[0m\n"
endef

help: ## Display this help message.
	@echo "Please use \`make <target>\` where <target> is one of:"
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | sort | awk 'BEGIN {FS = ":.*?## "}; \
	{printf "\033[36m%-40s\033[0m %s\n", $$1, $$2}'

# 1. Define the directory creator target
$(COMPOSE_PROJECT_DIR):
	mkdir -p $@

# 2. Define the file initializer target (using order-only dependency on the directory)
$(COMPOSE_PROJECT_DIR)/.env: | $(COMPOSE_PROJECT_DIR)
	touch $@

# --- DOCKER & LOCAL DEV ---

destroy: ## Stop docker compose services.
	docker compose --project-directory $(COMPOSE_PROJECT_DIR) down --volumes --remove-orphans

update-hosts: ## Update hosts file.
	@printf "\033[0;33mUpdating hosts file if necessary...\033[0m\n"
	@if ! grep -q -F "host.docker.internal" /etc/hosts; then \
		echo "127.0.0.1  host.docker.internal" | sudo tee -a /etc/hosts > /dev/null && printf "\033[0;32m✅ hosts file updated.\033[0m\n" || printf "\033[0;31m❌ Failed to update hosts file.\033[0m\n"; \
	else \
		printf "\033[0;32m✅ Entry already exists. No changes made.\033[0m\n"; \
	fi

keycloak: update-hosts ## Start only the keycloak Docker Compose service and its direct dependencies.
	$(call run_with_retry,docker compose --project-directory $(COMPOSE_PROJECT_DIR) up --detach --build --remove-orphans keycloak)
	@$(MAKE) setup-keycloak

docker: update-hosts $(COMPOSE_PROJECT_DIR)/.env ## Start docker compose services.
	$(call run_with_retry,docker compose --project-directory $(COMPOSE_PROJECT_DIR) up --detach --build --remove-orphans)
	@$(MAKE) setup-keycloak

setup-keycloak: ## Configure Keycloak master realm SSL policy.
	$(call run_with_retry,docker compose --project-directory $(COMPOSE_PROJECT_DIR) exec $(EXEC_FLAGS) keycloak /opt/keycloak/bin/kcadm.sh config credentials --server http://localhost:8080 --realm master --user admin --password admin > /dev/null 2>&1)
	@printf "\033[0;32mDisabling SSL requirement for master realm...\033[0m\n"
	@docker compose --project-directory $(COMPOSE_PROJECT_DIR) exec $(EXEC_FLAGS) keycloak /opt/keycloak/bin/kcadm.sh update realms/master -s sslRequired=NONE > /dev/null 2>&1
	@printf "\033[0;32m✅ Keycloak master realm configured.\033[0m\n"

# --- KAMAL DEPLOYMENT ---

deploy-check-secrets: ## Fail fast when any secret required by .kamal/secrets is missing from the environment.
	@missing=""; \
	for name in $(KAMAL_REQUIRED_SECRETS); do \
		eval "value=\$${$$name}"; \
		if [ -z "$$value" ]; then missing="$$missing $$name"; fi; \
	done; \
	if [ -n "$$missing" ]; then \
		printf "\033[0;31m❌ Refusing to deploy: the following environment variables are unset or empty:\033[0;33m%s\033[0m\n" "$$missing"; \
		printf "   Export them in the shell running \`make deploy\` (they are forwarded to the containers via .kamal/secrets).\n"; \
		exit 1; \
	fi; \
	printf "\033[0;32m✅ All required deployment secrets are set.\033[0m\n"

kamal-boot-%:
	$(call run_with_retry,bundle exec kamal accessory boot $*)

# Pre-creates the host directories backing the volumes and hands them to the container's `app`
# user. Docker creates missing bind-mount sources as root, and directories left behind that way by
# earlier deploys would stop the container from writing logs. The SSH user cannot chown root-owned
# directories, so the chown runs through Docker (non-recursive: files the app creates are already
# owned by the `app` user).
deploy-server: deploy-check-secrets ## Deploy server application with Kamal and run database migrations.
	$(call run_with_retry,bundle exec kamal server exec 'mkdir -p $(KAMAL_VOLUME_DIRS) && docker run --rm $(foreach dir,$(KAMAL_VOLUME_DIRS),-v $(dir):$(dir)) alpine:3 chown $(KAMAL_APP_UID) $(KAMAL_VOLUME_DIRS)')
	$(call run_with_retry,bundle exec kamal setup)
	$(call run_with_retry,bundle exec kamal app exec --reuse --roles web -- 'java -jar /app/server.jar --database migrate')

deploy-server-dev: deploy-check-secrets ## Deploy dev server application with Kamal and run database migrations.
	$(call run_with_retry,bundle exec kamal server exec -c config/deploy.dev.yml 'mkdir -p $(KAMAL_DEV_VOLUME_DIRS) && docker run --rm $(foreach dir,$(KAMAL_DEV_VOLUME_DIRS),-v $(dir):$(dir)) alpine:3 chown $(KAMAL_APP_UID) $(KAMAL_DEV_VOLUME_DIRS)')
	$(call run_with_retry,bundle exec kamal setup -c config/deploy.dev.yml)
	$(call run_with_retry,bundle exec kamal app exec -c config/deploy.dev.yml --reuse --roles web -- 'java -jar /app/server.jar --database migrate')

deploy-web: deploy-check-secrets ## Deploy web application with Kamal.
	$(call run_with_retry,bundle exec kamal server exec -c config/deploy.web.yml '(docker network inspect kamal >/dev/null 2>&1 || docker network create kamal)')
	$(call run_with_retry,bundle exec kamal setup -c config/deploy.web.yml)

deploy: deploy-server deploy-server-dev deploy-web ## Deploy server (prod and dev) and web applications with Kamal.

deploy-server-teardown: ## Take down server application.
	$(call run_with_retry,bundle exec kamal remove -y)

deploy-server-dev-teardown: ## Take down dev server application.
	$(call run_with_retry,bundle exec kamal remove -y -c config/deploy.dev.yml)

deploy-web-teardown: ## Take down web application.
	$(call run_with_retry,bundle exec kamal remove -y -c config/deploy.web.yml)

deploy-teardown: deploy-web-teardown deploy-server-dev-teardown deploy-server-teardown ## Take down server and web applications.

fix-ruby: ## Fix homebrew path misalignment.
	$(call run_with_retry,gem uninstall bundler --all --force)
	$(call run_with_retry,gem install bundler)
	$(call run_with_retry,gem update --system)
	$(call run_with_retry,brew postinstall ruby)
	$(call run_with_retry,gem install bundler -n /opt/homebrew/opt/ruby/bin --force)
	$(call run_with_retry,rm -rf .bundle/)
	$(call run_with_retry,bundle install)

ruby-upgrade: ## Upgrade bundler and gems.
	$(call run_with_retry,gem install bundler)
	$(call run_with_retry,bundle update --bundler)
	$(call run_with_retry,bundle update)
