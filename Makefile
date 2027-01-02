# The settings of this machine, which compose reads too, see dev-tools/shared-traefik.env. The scripts take the mkcert CA from CAROOT
# and the domain of the environment from IDP_DOMAIN.
-include .env
IDP_DOMAIN ?= idp.test
export CAROOT IDP_DOMAIN

FRONTEND := docker compose run --rm frontend corepack pnpm
GRADLE := cd backend && ./gradlew
TERRAFORM := docker compose run --rm terraform
TERRAFORM_ROOTS := bootstrap environments/staging environments/production
TERRAFORM_TESTED_MODULES := modules/alarms modules/app modules/canary modules/cluster modules/data modules/edge modules/egress modules/erasure-journal modules/iam modules/mail modules/network modules/pki modules/registry \
  modules/release modules/static modules/telemetry modules/valkey
TFLINT := docker compose run --rm tflint --config /repo/infra/terraform/.tflint.hcl

.PHONY: install up up-observability stop clean cleanup dns-mapping setup-ssl smoke jars java-image build test test-backend test-frontend test-deploy test-agent test-infra test-e2e load lint lint-backend lint-frontend lint-infra frontend-install ops-web web-release deploy-install check-registries sbom image-sbom checkout-image-sboms vulnerabilities release-smoke smoke-sso

install: dns-mapping setup-ssl frontend-install jars

# Docker on Linux would create the missing mount of SimpleSAMLphp as root, and fetch-idp-metadata.sh could not write there.
up:
	$(MAKE) -j2 jars java-image
	$(MAKE) deploy-install
	mkdir -p dev-tools/simplesamlphp/metadata
	docker compose up -d --wait --wait-timeout 180
	@command -v open >/dev/null && open https://dashboard.$(IDP_DOMAIN) || xdg-open https://dashboard.$(IDP_DOMAIN) || true

up-observability: export COMPOSE_PROFILES = observability
up-observability: export OTEL_EXPORTER_OTLP_ENDPOINT = http://lgtm:4318
up-observability: export OTEL_METRICS_EXPORTER = otlp
up-observability: up

stop:
	docker compose --profile '*' stop

clean:
	docker compose --profile '*' down -v

cleanup:
	./dev-tools/cleanup.sh

dns-mapping:
	./dev-tools/dns-mapping.sh

setup-ssl:
	./dev-tools/ssl-setup.sh

smoke:
	./dev-tools/smoke.sh

# The JVM without a jar, which the local services share. Docker keeps its layers, so only a change of its Dockerfile takes time.
java-image:
	docker compose build --quiet app

jars: ops-web
	$(GRADLE) bootJar

# The pages of ops, built in Docker into frontend/apps/ops/dist, which Gradle packs into ops.jar. A release passes -PrequireOpsWeb to
# Gradle, so ops.jar never goes out without them.
ops-web: frontend-install
	docker compose run --rm --no-deps -e APP_VERSION=$(or $(APP_VERSION),dev) frontend corepack pnpm --filter @idp/ops build

build: ops-web
	$(GRADLE) assemble
	$(FRONTEND) -r --filter '!@idp/ops' --if-present build

test: test-backend test-frontend test-deploy test-agent

test-backend:
	$(GRADLE) check

test-frontend: frontend-install
	$(FRONTEND) test
	$(FRONTEND) -r --filter '!e2e' test
	docker compose run --rm frontend node --test '/app/infra/web/*.test.mjs' '/app/dev-tools/scim/*.test.mjs'

# The frontend of a release, built with its version into frontend/release for `release-assets.mjs stage`, as .github/workflows/deploy.yml does.
# The pages of ops go into ops.jar instead, see ops-web.
web-release: frontend-install
	$(if $(APP_VERSION),,$(error APP_VERSION is required))
	docker compose run --rm --no-deps -e APP_VERSION=$(APP_VERSION) -e WEB_OUT_DIR=/app/frontend/release frontend \
	  corepack pnpm -r --filter '!e2e' --filter '!@idp/ops' --if-present build

# The release scripts against fakes of S3, ECS and the IdP, in the image of the frontend with the packages of infra/deploy alone,
# the check that the roots of staging and production stay alike, and the one that every module of the backend has a group in CI.
test-deploy: deploy-install
	docker compose run --rm --no-deps -v "$(CURDIR)/infra/terraform/environments:/app/infra/terraform/environments:ro" \
	  -v "$(CURDIR)/.github/workflows:/app/.github/workflows:ro" \
	  -v "$(CURDIR)/backend/settings.gradle.kts:/app/backend/settings.gradle.kts:ro" frontend \
	  node --test '/app/infra/deploy/*.test.mjs'

# The scripts of dev-tools/agent, which run on the host with its Python and no packages.
test-agent:
	python3 -m unittest discover -s dev-tools/agent

# infra/deploy is a pnpm project of its own, so the smoke test brings no package into the pages, see docs/release.md. The local
# products check their logins with the same packages.
deploy-install:
	docker compose run --rm --no-deps -v "$(CURDIR)/infra/deploy:/deploy" -w /deploy frontend corepack pnpm install --frozen-lockfile

# Maven Central, the Gradle Plugin Portal, Shibboleth for OpenSAML and npm only, see docs/security/dependencies.md.
check-registries:
	docker compose run --rm --no-deps -v "$(CURDIR):/repo:ro" -w /repo frontend node infra/deploy/registries.mjs

# The CycloneDX SBOMs of what a release ships, into build/sbom: the runtime classpath of the jars and the production packages of the
# apps and of the canary. Then Trivy matches them with known vulnerabilities, and the release stops on one past its time frame.
sbom:
	$(GRADLE) cyclonedxBom
	mkdir -p build/sbom
	cp backend/build/reports/cyclonedx/bom.json build/sbom/backend.cdx.json
	docker compose run --rm --no-deps -v "$(CURDIR)/build/sbom:/sbom" frontend corepack pnpm --filter './apps/*' sbom \
	  --sbom-format cyclonedx --sbom-type application --sbom-spec-version 1.6 --prod --lockfile-only --out '/sbom/%s.cdx.json'
	docker compose run --rm --no-deps -v "$(CURDIR)/build/sbom:/sbom" -w /app/infra/deploy frontend corepack pnpm sbom \
	  --sbom-format cyclonedx --sbom-type application --sbom-spec-version 1.6 --prod --lockfile-only --out /sbom/idp-canary.cdx.json

# The CycloneDX SBOM of an image in a registry with its OS packages, into build/sbom for `vulnerabilities`, as deploy.yml makes
# one of every image a release runs: `make image-sbom NAME=app IMAGE=<repository>:<tag>`, with TRIVY_USERNAME and TRIVY_PASSWORD
# for a private registry.
image-sbom:
	$(if $(and $(NAME),$(IMAGE)),,$(error NAME and IMAGE are required))
	mkdir -p build/sbom
	docker compose run --rm -e TRIVY_USERNAME -e TRIVY_PASSWORD trivy image --quiet --image-src remote --platform linux/arm64 \
	  --format cyclonedx --output "build/sbom/image-$(NAME).cdx.json" "$(IMAGE)"

# The SBOMs of the images of infra/ and of the image of the backend without a jar, as the checkout builds them, for the weekly check,
# which has no registry of an environment.
PLATFORM ?= linux/arm64

checkout-image-sboms:
	mkdir -p build/sbom
	for name in db-bootstrap otel-collector egress-proxy backend; do \
	  if [ "$$name" = backend ]; then source="--target java backend"; else source="infra/$$name"; fi; \
	  docker build --platform $(PLATFORM) --tag "idp-scan/$$name" $$source \
	    && docker save --output build/sbom/image.tar "idp-scan/$$name" \
	    && docker compose run --rm trivy image --quiet --input build/sbom/image.tar \
	      --format cyclonedx --output "build/sbom/image-$$name.cdx.json" || exit 1; \
	done

# `make vulnerabilities AHEAD=14` also fails on what goes past its time frame in the next 14 days.
AHEAD ?= 0

vulnerabilities:
	for bom in build/sbom/*.cdx.json; do \
	  docker compose run --rm trivy sbom --quiet --format json --output "$${bom%.cdx.json}.trivy.json" "$$bom" || exit 1; \
	done
	docker compose run --rm --no-deps -v "$(CURDIR):/repo:ro" -w /repo frontend node infra/deploy/vulnerabilities.mjs \
	  $$(for bom in build/sbom/*.cdx.json; do printf -- '--sbom %s --report %s ' "$$bom" "$${bom%.cdx.json}.trivy.json"; done) \
	  --accepted infra/deploy/accepted-vulnerabilities.json --ahead $(AHEAD)

# The synthetic tenant of the release smoke test, set up once like in an environment, and the smoke test against it.
release-smoke: deploy-install
	dev-tools/release-smoke.sh

smoke-sso: deploy-install
	cp "$${CAROOT:-$$(mkcert -CAROOT)}/rootCA.pem" dev-tools/certs/rootCA.pem
	SMOKE_LOGIN="$$(cat dev-tools/release-smoke/login.json)" docker compose run --rm --no-deps release-smoke \
	  node infra/deploy/smoke-sso.mjs --host release-smoke.$(IDP_DOMAIN)

# terraform test against a mocked AWS provider: plans only, reads no state and calls no AWS API.
test-infra:
	for module in $(TERRAFORM_TESTED_MODULES); do \
	  $(TERRAFORM) -chdir=$$module init -backend=false -input=false -lockfile=readonly >/dev/null && \
	  $(TERRAFORM) -chdir=$$module test || exit 1; \
	done

# Runs against the environment of `make up`. SimpleSAMLphp needs the metadata of acme, Node in the container the mkcert CA, and the
# tests fresh invitations. CI runs the same target.
test-e2e: frontend-install
	dev-tools/simplesamlphp/fetch-idp-metadata.sh
	cp "$${CAROOT:-$$(mkcert -CAROOT)}/rootCA.pem" dev-tools/certs/rootCA.pem
	dev-tools/e2e-invitation.sh
	docker compose run --rm e2e test $(if $(SHARD),--shard=$(SHARD))

# Runs one scenario of dev-tools/k6 against `make up-observability`, for example `make load SCENARIO=saml DURATION=1m`. k6 trusts the
# mkcert CA, as Node does in test-e2e.
SCENARIO ?= login
load:
	cp "$${CAROOT:-$$(mkcert -CAROOT)}/rootCA.pem" dev-tools/certs/rootCA.pem
	docker compose run --rm -e DURATION -e RATE k6 run -o opentelemetry --tag testid=$(SCENARIO) $(SCENARIO).js

lint: lint-backend lint-frontend lint-infra

lint-backend:
	$(GRADLE) ktlintCheck

lint-frontend: frontend-install
	$(FRONTEND) lint
	$(FRONTEND) -r --if-present typecheck

# Offline checks only: the roots initialise without their S3 backend, so nothing here reads state or talks to AWS.
lint-infra:
	$(TERRAFORM) fmt -check -recursive
	for root in $(TERRAFORM_ROOTS); do \
	  $(TERRAFORM) -chdir=$$root init -backend=false -input=false -lockfile=readonly >/dev/null && \
	  $(TERRAFORM) -chdir=$$root validate || exit 1; \
	done
	$(TFLINT) --init
	$(TFLINT) --recursive
	docker compose run --rm actionlint
	@if git grep -n 'ubuntu-latest' -- .github; then echo 'Pin the runner image: ubuntu-latest moves to a new Ubuntu without a change here' >&2; exit 1; fi

frontend-install:
	$(FRONTEND) install --frozen-lockfile
