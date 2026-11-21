.PHONY: help oauth2 web kamal docker vault

VERSION ?= 1.1.0
DEST ?= invalid
MAX_ATTEMPTS ?= 10
COMPOSE_PROJECT_DIR ?= .
LOG_OUT_DIR ?= .logs
LOG_DUMP_LINES ?= 2500000
SERVICES := svc-monolith
DEPLOY_TARGETS := $(addprefix deploy-, $(SERVICES))
LOG_DUMP_TARGETS := $(addprefix dump-logs-, $(SERVICES))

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
	$(call run_with_retry,docker compose --project-directory $(COMPOSE_PROJECT_DIR) exec keycloak /opt/keycloak/bin/kcadm.sh config credentials --server http://localhost:8080 --realm master --user admin --password admin > /dev/null 2>&1)
	@printf "\033[0;32mDisabling SSL requirement for master realm...\033[0m\n"
	@docker compose --project-directory $(COMPOSE_PROJECT_DIR) exec keycloak /opt/keycloak/bin/kcadm.sh update realms/master -s sslRequired=NONE > /dev/null 2>&1
	@printf "\033[0;32m✅ Keycloak master realm configured.\033[0m\n"