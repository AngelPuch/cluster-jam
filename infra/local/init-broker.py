"""Inicializa de forma idempotente la topologia completa de RabbitMQ local.

Equivalente en Python 3 (stdlib pura, compatible con Windows PowerShell) a
infra/rabbitmq/init-broker.sh contra http://127.0.0.1:15672/api.

Uso (desde infra/local):
    python init-broker.py
    python init-broker.py ruta/opcional/.env
"""

from __future__ import annotations

import base64
import json
import os
import sys
import time
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

API_BASE = "http://127.0.0.1:15672/api"
VHOST = "clusterjam"

TOPIC_EXCHANGES = (
    "identity.events",
    "catalog.commands",
    "catalog.events",
    "payments.commands",
    "payments.events",
    # (Futuro) "orders.events",
)

DIRECT_EXCHANGES = (
    "profile.identity.user-registered.retry",
    "profile.identity.user-registered.dead-letter",
    "clusterjam.dlx",
)

CLASSIC_QUEUES = (
    "profile.identity.user-registered.v1",
    "catalog.commands.v1",
    "catalog.commands.v1.dlq",
    "payments.commands.v1",
    "payments.commands.v1.dlq",
    "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
)

QUORUM_QUEUES: dict[str, dict[str, object]] = {
    "profile.identity.user-registered.dlq": {
        "x-queue-type": "quorum",
        "x-overflow": "reject-publish",
        "x-max-length-bytes": 268435456,
    },
    "profile.identity.user-registered.retry.1": {
        "x-queue-type": "quorum",
        "x-overflow": "reject-publish",
        "x-max-length-bytes": 67108864,
        "x-message-ttl": 5000,
        "x-dead-letter-exchange": "profile.identity.user-registered.retry",
        "x-dead-letter-routing-key": "ready",
        "x-dead-letter-strategy": "at-least-once",
    },
    "profile.identity.user-registered.retry.2": {
        "x-queue-type": "quorum",
        "x-overflow": "reject-publish",
        "x-max-length-bytes": 67108864,
        "x-message-ttl": 30000,
        "x-dead-letter-exchange": "profile.identity.user-registered.retry",
        "x-dead-letter-routing-key": "ready",
        "x-dead-letter-strategy": "at-least-once",
    },
}

DLQ_POLICIES = (
    ("reports-payments-dlq", r"^reports\.payments\.v1$", "reports.payments.v1"),
    (
        "catalog-reservations-dlq",
        r"^catalog\.commands\.v1$",
        "catalog.commands.v1",
    ),
    (
        "payments-commands-dlq",
        r"^payments\.commands\.v1$",
        "payments.commands.v1",
    ),
)

BINDINGS = (
    ("payments.events", "reports.payments.v1", "payments.payment.succeeded.v1"),
    ("payments.events", "reports.payments.v1", "payments.refund.succeeded.v1"),
    ("clusterjam.dlx", "reports.payments.v1.dlq", "reports.payments.v1"),
    # Auth -> Profile (con retries y DLQ)
    (
        "identity.events",
        "profile.identity.user-registered.v1",
        "identity.user.registered.v1",
    ),
    (
        "profile.identity.user-registered.retry",
        "profile.identity.user-registered.v1",
        "ready",
    ),
    (
        "profile.identity.user-registered.dead-letter",
        "profile.identity.user-registered.dlq",
        "failed",
    ),
    (
        "profile.identity.user-registered.retry",
        "profile.identity.user-registered.retry.1",
        "attempt.2",
    ),
    (
        "profile.identity.user-registered.retry",
        "profile.identity.user-registered.retry.2",
        "attempt.3",
    ),
    # Catalog saga
    ("catalog.commands", "catalog.commands.v1", "cmd.catalog.reserve-stock.v1"),
    (
        "catalog.commands",
        "catalog.commands.v1",
        "cmd.catalog.confirm-reservation.v1",
    ),
    (
        "catalog.commands",
        "catalog.commands.v1",
        "cmd.catalog.release-reservation.v1",
    ),
    ("catalog.commands", "catalog.commands.v1", "cmd.catalog.consume-stock.v1"),
    (
        "catalog.events",
        "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
        "catalog.inventory.reservation-created.v1",
    ),
    (
        "catalog.events",
        "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
        "catalog.inventory.reservation-rejected.v1",
    ),
    (
        "catalog.events",
        "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
        "catalog.inventory.reservation-confirmed.v1",
    ),
    (
        "catalog.events",
        "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
        "catalog.inventory.reservation-released.v1",
    ),
    (
        "catalog.events",
        "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
        "catalog.inventory.reservation-expired.v1",
    ),
    (
        "catalog.events",
        "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
        "catalog.inventory.stock-consumed.v1",
    ),
    ("clusterjam.dlx", "catalog.commands.v1.dlq", "catalog.commands.v1"),
    # Payments saga
    (
        "payments.commands",
        "payments.commands.v1",
        "cmd.payments.enable-payment.v1",
    ),
    (
        "payments.commands",
        "payments.commands.v1",
        "cmd.payments.cancel-payment.v1",
    ),
    (
        "payments.commands",
        "payments.commands.v1",
        "cmd.payments.refund-full.v1",
    ),
    ("payments.events", "orders.checkout.v1", "payments.payment.enabled.v1"),
    ("payments.events", "orders.checkout.v1", "payments.payment.succeeded.v1"),
    (
        "payments.events",
        "orders.checkout.v1",
    "reports.payments.v1",
    "reports.payments.v1.dlq",
        "payments.payment.not-completed.v1",
    ),
    ("payments.events", "orders.checkout.v1", "payments.refund.succeeded.v1"),
    ("clusterjam.dlx", "payments.commands.v1.dlq", "payments.commands.v1"),
)

SERVICE_ACCOUNTS = (
    ("reports-consumer", "RABBITMQ_REPORTS_PASSWORD", "^$", "^$", r"^reports\.payments\.v1$"),
    (
        "auth-publisher",
        "RABBITMQ_AUTH_PASSWORD",
        r"^identity\.events$",
        r"^identity\.events$",
        "^$",
    ),
    (
        "profile-consumer",
        "RABBITMQ_PROFILE_PASSWORD",
        r"^profile\.identity\.user-registered\.(v1|retry(?:\.[12])?|dead-letter|dlq)$",
        r"^profile\.identity\.user-registered\.(v1|retry(?:\.[12])?|dead-letter|dlq)$",
        r"^(identity\.events|profile\.identity\.user-registered\.(v1|retry(?:\.[12])?|dead-letter|dlq))$",
    ),
    (
        "catalog-consumer",
        "RABBITMQ_CATALOG_PASSWORD",
        "^$",
        r"^catalog\.events$",
        r"^catalog\.commands\.v1$",
    ),
    (
        "payments-consumer",
        "RABBITMQ_PAYMENTS_PASSWORD",
        "^$",
        r"^payments\.events$",
        r"^payments\.commands\.v1$",
    ),
    # (Futuro) Cuenta de Orders (orquestador de la saga):
    # (
    #     "orders-orchestrator",
    #     "RABBITMQ_ORDERS_PASSWORD",
    #     "^$",
    #     r"^(catalog\.commands|payments\.commands|orders\.events)$",
    #     r"^orders\.checkout\.v1$",
    # ),
    # (Futuro) Cuenta de Reports (consumidor de lectura):
    # (
    #     "reports-consumer",
    #     "RABBITMQ_REPORTS_PASSWORD",
    #     "^$",
    #     "^$",
    #     r"^reports\..+$",
    # ),
)


def load_env_file(path: Path) -> dict[str, str]:
    if not path.is_file():
        raise SystemExit(
            f"No se encontro {path}. Copia infra/local/.env.example a infra/local/.env primero."
        )
    values: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
            value = value[1:-1]
        values[key] = value
    return values


def require_var(env: dict[str, str], name: str, default: str | None = None) -> str:
    value = os.environ.get(name) or env.get(name) or default
    if not value:
        raise SystemExit(f"Falta la variable requerida {name} en infra/local/.env.")
    return value


def build_auth_header(user: str, password: str) -> str:
    token = base64.b64encode(f"{user}:{password}".encode("utf-8")).decode("ascii")
    return f"Basic {token}"


def api_request(
    auth_header: str,
    method: str,
    path: str,
    body: dict[str, object] | None = None,
) -> None:
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Authorization": auth_header}
    if data is not None:
        headers["Content-Type"] = "application/json"
    request = Request(f"{API_BASE}{path}", data=data, method=method, headers=headers)
    try:
        with urlopen(request, timeout=10) as response:
            response.read()
    except HTTPError as error:
        detail = error.read().decode("utf-8", errors="replace")
        raise SystemExit(
            f"Error HTTP {error.code} en {method} {path}: {detail}"
        ) from None


def wait_for_management_api(auth_header: str, attempts: int = 30, delay: float = 2.0) -> None:
    print("=== Esperando RabbitMQ Management API en 127.0.0.1:15672 ===")
    for attempt in range(1, attempts + 1):
        try:
            api_request(auth_header, "GET", "/overview")
            return
        except (URLError, TimeoutError, OSError, SystemExit) as error:
            if attempt == attempts:
                raise SystemExit(
                    f"RabbitMQ Management API no respondio tras {int(attempts * delay)} s: {error}"
                ) from None
            time.sleep(delay)


def main() -> None:
    env_path = (
        Path(sys.argv[1])
        if len(sys.argv) > 1
        else Path(__file__).resolve().parent / ".env"
    )
    env = load_env_file(env_path)

    admin_user = require_var(env, "RABBITMQ_DEFAULT_USER", "clusterjam")
    admin_pass = require_var(env, "RABBITMQ_DEFAULT_PASS")
    auth_header = build_auth_header(admin_user, admin_pass)

    wait_for_management_api(auth_header)

    print(f"=== 1. Vhost {VHOST} ===")
    api_request(
        auth_header,
        "PUT",
        f"/vhosts/{VHOST}",
        {"default_queue_type": "classic"},
    )
    api_request(
        auth_header,
        "PUT",
        f"/permissions/{VHOST}/{admin_user}",
        {"configure": ".*", "write": ".*", "read": ".*"},
    )

    print("=== 2. Exchanges ===")
    for exchange in TOPIC_EXCHANGES:
        api_request(
            auth_header,
            "PUT",
            f"/exchanges/{VHOST}/{exchange}",
            {
                "type": "topic",
                "durable": True,
                "auto_delete": False,
                "internal": False,
                "arguments": {},
            },
        )
    for exchange in DIRECT_EXCHANGES:
        api_request(
            auth_header,
            "PUT",
            f"/exchanges/{VHOST}/{exchange}",
            {
                "type": "direct",
                "durable": True,
                "auto_delete": False,
                "internal": False,
                "arguments": {},
            },
        )

    print("=== 3. Colas y politicas DLQ ===")
    for queue in CLASSIC_QUEUES:
        api_request(
            auth_header,
            "PUT",
            f"/queues/{VHOST}/{queue}",
            {"durable": True, "auto_delete": False, "arguments": {}},
        )
    for queue, arguments in QUORUM_QUEUES.items():
        api_request(
            auth_header,
            "PUT",
            f"/queues/{VHOST}/{queue}",
            {"durable": True, "auto_delete": False, "arguments": arguments},
        )
    for name, pattern, dlq_routing_key in DLQ_POLICIES:
        api_request(
            auth_header,
            "PUT",
            f"/policies/{VHOST}/{name}",
            {
                "pattern": pattern,
                "apply-to": "queues",
                "priority": 1,
                "definition": {
                    "dead-letter-exchange": "clusterjam.dlx",
                    "dead-letter-routing-key": dlq_routing_key,
                },
            },
        )

    print("=== 4. Bindings ===")
    for exchange, queue, routing_key in BINDINGS:
        api_request(
            auth_header,
            "POST",
            f"/bindings/{VHOST}/e/{exchange}/q/{queue}",
            {"routing_key": routing_key, "arguments": {}},
        )

    print("=== 5. Usuarios y permisos minimos por servicio ===")
    for user, password_var, configure, write, read in SERVICE_ACCOUNTS:
        password = require_var(env, password_var)
        api_request(
            auth_header,
            "PUT",
            f"/users/{user}",
            {"password": password, "tags": ""},
        )
        api_request(
            auth_header,
            "PUT",
            f"/permissions/{VHOST}/{user}",
            {"configure": configure, "write": write, "read": read},
        )

    print(f"=== Topologia local de RabbitMQ lista en vhost {VHOST} ===")


if __name__ == "__main__":
    main()
