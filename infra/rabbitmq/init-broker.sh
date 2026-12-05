#!/usr/bin/env bash
set -euo pipefail

# Inicializa de forma idempotente usuarios, permisos, exchanges, colas, bindings y DLQ
# en RabbitMQ (VM A) usando las credenciales de infra/node-a/.env.
# Uso (desde VM A): bash infra/rabbitmq/init-broker.sh

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="${1:-${SCRIPT_DIR}/../node-a/.env}"

if [[ ! -f "${ENV_FILE}" ]]; then
  echo "No se encontro ${ENV_FILE}. Copia infra/node-a/.env.example a infra/node-a/.env primero." >&2
  exit 1
fi

set -a
# shellcheck source=/dev/null
source "${ENV_FILE}"
set +a

API="http://127.0.0.1:15672/api"
AUTH="${RABBITMQ_DEFAULT_USER:?Set RABBITMQ_DEFAULT_USER}:${RABBITMQ_DEFAULT_PASS:?Set RABBITMQ_DEFAULT_PASS}"
VHOST="clusterjam"

echo "=== Esperando RabbitMQ Management API en 127.0.0.1:15672 ==="
for _ in $(seq 1 30); do
  if curl -fsS -u "${AUTH}" "${API}/overview" >/dev/null 2>&1; then
    break
  fi
  sleep 2
done

api_put() {
  curl -fsS -u "${AUTH}" -X PUT -H "Content-Type: application/json" \
    -d "$2" "${API}$1" >/dev/null
}

api_post() {
  curl -fsS -u "${AUTH}" -X POST -H "Content-Type: application/json" \
    -d "$2" "${API}$1" >/dev/null
}

echo "=== 1. Vhost ${VHOST} ==="
api_put "/vhosts/${VHOST}" '{"default_queue_type":"classic"}'
api_put "/permissions/${VHOST}/${RABBITMQ_DEFAULT_USER}" \
  '{"configure":".*","write":".*","read":".*"}'

echo "=== 2. Exchanges ==="
for ex in identity.events catalog.commands catalog.events payments.commands payments.events; do
  api_put "/exchanges/${VHOST}/${ex}" \
    '{"type":"topic","durable":true,"auto_delete":false,"internal":false,"arguments":{}}'
done
for ex in profile.identity.user-registered.retry profile.identity.user-registered.dead-letter clusterjam.dlx; do
  api_put "/exchanges/${VHOST}/${ex}" \
    '{"type":"direct","durable":true,"auto_delete":false,"internal":false,"arguments":{}}'
done

echo "=== 3. Colas y politicas DLQ ==="
for q in profile.identity.user-registered.v1 catalog.commands.v1 catalog.commands.v1.dlq \
         payments.commands.v1 payments.commands.v1.dlq orders.checkout.v1 reports.payments.v1 reports.payments.v1.dlq; do
  api_put "/queues/${VHOST}/${q}" '{"durable":true,"auto_delete":false,"arguments":{}}'
done

api_put "/queues/${VHOST}/profile.identity.user-registered.dlq" \
  '{"durable":true,"auto_delete":false,"arguments":{"x-queue-type":"quorum","x-overflow":"reject-publish","x-max-length-bytes":268435456}}'
api_put "/queues/${VHOST}/profile.identity.user-registered.retry.1" \
  '{"durable":true,"auto_delete":false,"arguments":{"x-queue-type":"quorum","x-overflow":"reject-publish","x-max-length-bytes":67108864,"x-message-ttl":5000,"x-dead-letter-exchange":"profile.identity.user-registered.retry","x-dead-letter-routing-key":"ready","x-dead-letter-strategy":"at-least-once"}}'
api_put "/queues/${VHOST}/profile.identity.user-registered.retry.2" \
  '{"durable":true,"auto_delete":false,"arguments":{"x-queue-type":"quorum","x-overflow":"reject-publish","x-max-length-bytes":67108864,"x-message-ttl":30000,"x-dead-letter-exchange":"profile.identity.user-registered.retry","x-dead-letter-routing-key":"ready","x-dead-letter-strategy":"at-least-once"}}'

api_put "/policies/${VHOST}/catalog-reservations-dlq" \
  '{"pattern":"^catalog\\.commands\\.v1$","apply-to":"queues","priority":1,"definition":{"dead-letter-exchange":"clusterjam.dlx","dead-letter-routing-key":"catalog.commands.v1"}}'
api_put "/policies/${VHOST}/payments-commands-dlq" \
  '{"pattern":"^payments\\.commands\\.v1$","apply-to":"queues","priority":1,"definition":{"dead-letter-exchange":"clusterjam.dlx","dead-letter-routing-key":"payments.commands.v1"}}'

echo "=== 4. Bindings ==="
# Auth -> Profile
api_post "/bindings/${VHOST}/e/identity.events/q/profile.identity.user-registered.v1" \
  '{"routing_key":"identity.user.registered.v1","arguments":{}}'
api_post "/bindings/${VHOST}/e/profile.identity.user-registered.retry/q/profile.identity.user-registered.v1" \
  '{"routing_key":"ready","arguments":{}}'
api_post "/bindings/${VHOST}/e/profile.identity.user-registered.dead-letter/q/profile.identity.user-registered.dlq" \
  '{"routing_key":"failed","arguments":{}}'
api_post "/bindings/${VHOST}/e/profile.identity.user-registered.retry/q/profile.identity.user-registered.retry.1" \
  '{"routing_key":"attempt.2","arguments":{}}'
api_post "/bindings/${VHOST}/e/profile.identity.user-registered.retry/q/profile.identity.user-registered.retry.2" \
  '{"routing_key":"attempt.3","arguments":{}}'

# Catalog saga
for key in cmd.catalog.reserve-stock.v1 cmd.catalog.confirm-reservation.v1 \
           cmd.catalog.release-reservation.v1 cmd.catalog.consume-stock.v1; do
  api_post "/bindings/${VHOST}/e/catalog.commands/q/catalog.commands.v1" \
    "{\"routing_key\":\"${key}\",\"arguments\":{}}"
done
for key in catalog.inventory.reservation-created.v1 catalog.inventory.reservation-rejected.v1 \
           catalog.inventory.reservation-confirmed.v1 catalog.inventory.reservation-released.v1 \
           catalog.inventory.reservation-expired.v1 catalog.inventory.stock-consumed.v1; do
  api_post "/bindings/${VHOST}/e/catalog.events/q/orders.checkout.v1" \
    "{\"routing_key\":\"${key}\",\"arguments\":{}}"
done
api_post "/bindings/${VHOST}/e/clusterjam.dlx/q/catalog.commands.v1.dlq" \
  '{"routing_key":"catalog.commands.v1","arguments":{}}'

# Payments saga
for key in cmd.payments.enable-payment.v1 cmd.payments.cancel-payment.v1 cmd.payments.refund-full.v1; do
  api_post "/bindings/${VHOST}/e/payments.commands/q/payments.commands.v1" \
    "{\"routing_key\":\"${key}\",\"arguments\":{}}"
done
for key in payments.payment.enabled.v1 payments.payment.succeeded.v1 \
           payments.payment.not-completed.v1 payments.refund.succeeded.v1; do
  api_post "/bindings/${VHOST}/e/payments.events/q/orders.checkout.v1" \
    "{\"routing_key\":\"${key}\",\"arguments\":{}}"
done
api_post "/bindings/${VHOST}/e/clusterjam.dlx/q/payments.commands.v1.dlq" \
  '{"routing_key":"payments.commands.v1","arguments":{}}'

echo "=== 5. Usuarios y permisos minimos por servicio ==="
api_put "/users/auth-publisher" \
  "{\"password\":\"${RABBITMQ_AUTH_PASSWORD:?Set RABBITMQ_AUTH_PASSWORD}\",\"tags\":\"\"}"
api_put "/permissions/${VHOST}/auth-publisher" \
  '{"configure":"^identity\\.events$","write":"^identity\\.events$","read":"^$"}'

api_put "/users/profile-consumer" \
  "{\"password\":\"${RABBITMQ_PROFILE_PASSWORD:?Set RABBITMQ_PROFILE_PASSWORD}\",\"tags\":\"\"}"
api_put "/permissions/${VHOST}/profile-consumer" \
  '{"configure":"^profile\\.identity\\.user-registered\\.(v1|retry(?:\\.[12])?|dead-letter|dlq)$","write":"^profile\\.identity\\.user-registered\\.(v1|retry(?:\\.[12])?|dead-letter|dlq)$","read":"^(identity\\.events|profile\\.identity\\.user-registered\\.(v1|retry(?:\\.[12])?|dead-letter|dlq))$"}'

api_put "/users/catalog-consumer" \
  "{\"password\":\"${RABBITMQ_CATALOG_PASSWORD:?Set RABBITMQ_CATALOG_PASSWORD}\",\"tags\":\"\"}"
api_put "/permissions/${VHOST}/catalog-consumer" \
  '{"configure":"^$","write":"^catalog\\.events$","read":"^catalog\\.commands\\.v1$"}'

api_put "/users/payments-consumer" \
  "{\"password\":\"${RABBITMQ_PAYMENTS_PASSWORD:?Set RABBITMQ_PAYMENTS_PASSWORD}\",\"tags\":\"\"}"
api_put "/permissions/${VHOST}/payments-consumer" \
  '{"configure":"^$","write":"^payments\\.events$","read":"^payments\\.commands\\.v1$"}'

echo "=== Topologia de RabbitMQ lista en vhost ${VHOST} ==="

# Payments -> Reports: independent read-only consumer.
api_put "/policies/${VHOST}/reports-payments-dlq" \
  '{"pattern":"^reports\\.payments\\.v1$","apply-to":"queues","priority":1,"definition":{"dead-letter-exchange":"clusterjam.dlx","dead-letter-routing-key":"reports.payments.v1"}}'
for key in payments.payment.succeeded.v1 payments.refund.succeeded.v1; do
  api_post "/bindings/${VHOST}/e/payments.events/q/reports.payments.v1" \
    "{\"routing_key\":\"${key}\",\"arguments\":{}}"
done
api_post "/bindings/${VHOST}/e/clusterjam.dlx/q/reports.payments.v1.dlq" \
  '{"routing_key":"reports.payments.v1","arguments":{}}'
api_put "/users/reports-consumer" \
  "{\"password\":\"${RABBITMQ_REPORTS_PASSWORD:?Set RABBITMQ_REPORTS_PASSWORD}\",\"tags\":\"\"}"
api_put "/permissions/${VHOST}/reports-consumer" \
  '{"configure":"^$","write":"^$","read":"^reports\\.payments\\.v1$"}'
