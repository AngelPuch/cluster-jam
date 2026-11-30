# Entorno local Full Stack de Cluster JAM (Docker Desktop, sin TLS/mTLS)

Despliegue completo del backend en una sola máquina Windows con **Docker Desktop**, en **HTTP plano (`http://127.0.0.1:8000`)** y **AMQP plano (`127.0.0.1:5672`)**, sin Vagrant, sin CA local y sin certificados mTLS.

Pensado para probar flujos end-to-end reales (`auth` → RabbitMQ → `profile`, `catalog`, `personalization` + `worker` Pillow y `payments`) desde **Postman**, **Windows WPF** y **Android Kotlin**.

> Este entorno vive aislado en `infra/local/` con su propio proyecto Compose (`cluster-jam-local`) y volúmenes `local-*`; no afecta los despliegues TLS/mTLS de `infra/node-a/` ni `infra/node-b/`.

## Servicios y puertos locales (todo ligado a `127.0.0.1`)

| Servicio | Puerto host (`127.0.0.1`) | Uso |
| --- | --- | --- |
| `nginx` | `http://127.0.0.1:8000` | Gateway HTTP único con las mismas rutas `/api/v1/...` y `/health/<servicio>/{live,ready}` que VM A |
| `rabbitmq` | `127.0.0.1:5672` / `http://127.0.0.1:15672` | Broker AMQP plano y Management UI (vhost `clusterjam`) |
| `db-profile` (PostgreSQL 17) | `127.0.0.1:5434` | BD `profile_db` (`app_profile` / `migrator_profile`) |
| `db-personalizacion` (PostgreSQL 17) | `127.0.0.1:5435` | BD `personalizacion_db` (`app_personalizacion`) |
| `db-catalogo` (PostgreSQL 18) | `127.0.0.1:5436` | BD `catalogo_db` (`app_catalogo` / `migrator_catalogo`) |
| `db-pagos` (PostgreSQL 17) | `127.0.0.1:5437` | BD `payments_db` (`app_pagos` / `migrator_pagos`) |
| *(Reservados comentados)* | `127.0.0.1:5438` (`db-orders`), `5439` (`db-reports`) | Listos para activar al incorporar `orders` y `reports` |

Los 5 microservicios (`auth`, `profile`, `catalog`, `personalization` + `personalization-worker`, `payments`) escuchan en su puerto interno estándar `:8080` detrás de `nginx` y ejecutan automáticamente sus migradores one-shot (`*-migrate`) al arrancar.

> **Rutas internas de catálogo (`/api/v1/internal/**`):** no se exponen a través de `nginx` (`http://127.0.0.1:8000` devuelve `404`). Se consumen únicamente dentro de la red interna Docker (`http://catalog:8080/api/v1/internal/...`) enviando la cabecera `X-Api-Key` con el valor de `CATALOG_INTERNAL_API_KEY`.

> **Nota sobre `personalization-grpc`:** el servidor gRPC exige certificados TLS en `grpc_tls.py` y hoy no tiene consumidor activo hasta integrar `orders`, por lo que se mantiene comentado en `compose.yaml`.

---

## 1. Levantar el stack completo (PowerShell)

Desde la raíz del repositorio en **PowerShell**:

```powershell
cd infra\local
Copy-Item .env.example .env
```

Edita `infra\local\.env` y configura al menos:

- `SUPABASE_URL` (sin `/` al final) y `SUPABASE_PUBLISHABLE_KEY` de tu proyecto de Supabase Cloud.
- `AUTH_OUTBOX_DATABASE_URL` si probarás el flujo completo `registro auth → RabbitMQ → profile` (`AUTH_OUTBOX_ENABLED=true`). Si solo probarás login/sesiones sin outbox, cambia `AUTH_OUTBOX_ENABLED=false`.
- Contraseñas locales (puedes conservar o cambiar los valores de desarrollo de `.env.example`).

Luego descarga las imágenes preconstruidas, inicializa RabbitMQ y levanta el stack:

```powershell
docker compose pull
docker compose up -d --wait rabbitmq
python init-broker.py
docker compose up -d --wait
docker compose ps
```

En arranques posteriores (los datos de PostgreSQL y RabbitMQ persisten en volúmenes locales), basta con:

```powershell
docker compose up -d --wait
```

Para detener conservando los datos o reiniciar todo desde cero:

```powershell
# Detener conservando volúmenes (BD y RabbitMQ intactos)
docker compose stop

# Eliminar contenedores y volúmenes para empezar desde cero (requiere volver a correr init-broker.py)
docker compose down -v
```

> **Nota sobre `AUTH_OUTBOX_DATABASE_URL` y Supabase Cloud:** si conectas el outbox de `auth` contra el endpoint directo de PostgreSQL en Supabase Cloud (`db.<ref>.supabase.co:5432`) con `AUTH_OUTBOX_DATABASE_SSL=true` y Node rechaza la CA de Supabase, guarda la CA pública `prod-ca-2021.crt` en `infra/certs/supabase-ca.crt` y descomenta `OUTBOX_DATABASE_CA_PATH` + su volumen en `compose.yaml` (o usa la URL del pooler si confía en CA pública). Contra Supabase CLI local (`host.docker.internal:54322`), usa `AUTH_OUTBOX_DATABASE_SSL=false`.

---

## 2. Verificar salud del gateway y los 5 microservicios

```powershell
docker exec cluster-jam-local-nginx nginx -t

foreach ($path in @('gateway', 'auth/ready', 'profile/ready', 'catalog/ready', 'personalization/ready', 'payments/ready')) {
    Write-Host "=== GET /health/$path ==="
    Invoke-RestMethod "http://127.0.0.1:8000/health/$path"
}
```

También puedes inspeccionar colas, exchanges y mensajes en tiempo real en RabbitMQ Management UI: `http://127.0.0.1:15672` (usuario `clusterjam` y la contraseña `RABBITMQ_DEFAULT_PASS` de tu `.env`).

---

## 3. Reconstruir un solo servicio tras editar código

Cada microservicio incluye bloque `build:` apuntando a su Dockerfile real, así que puedes probar cambios locales sin reconstruir todo el stack ni subir a Docker Hub:

```powershell
# Ejemplo: reconstruir y reiniciar solo catalog (o auth, profile, personalization, personalization-worker, payments)
docker compose up -d --build catalog
```

Si modificaste migraciones de un servicio, reconstruye y vuelve a correr su migrador one-shot antes del servicio:

```powershell
# Ejemplo para profile (equivalente para personalization-migrate o payments-migrate)
docker compose up -d --build profile-migrate profile

# Para catalog (Flyway lee los SQL directamente desde services/catalogService/.../migrations)
docker compose run --rm catalog-migrate
docker compose up -d --build catalog
```

---

## 4. Modo híbrido: depurar un servicio nativamente desde el IDE

Como cada PostgreSQL está publicado en `127.0.0.1` y RabbitMQ está en `127.0.0.1:5672`, puedes levantar únicamente la infraestructura que necesites y correr tu microservicio con breakpoints en IntelliJ / VS Code / Visual Studio:

```powershell
# Ejemplo: depurar catalogService nativamente (BD en 127.0.0.1:5436 + RabbitMQ en 127.0.0.1:5672)
docker compose up -d --wait db-catalogo rabbitmq
python init-broker.py
```

Si ya tenías todo el stack arriba y quieres reemplazar solo un contenedor por tu proceso local:

```powershell
docker compose stop catalog
```

*(Si luego corres las pruebas de integración de broker de `catalog` con `CATALOG_VERIFY_RABBITMQ=true`, aprovisiona las cuentas de prueba adicionales con `python ..\ci\provision-catalog-broker.py`.)*

---

## 5. Consumo desde Postman, Windows WPF y Android Kotlin

Todos los clientes usan el mismo gateway en HTTP plano (puerto `8000`) con las rutas `/api/v1/...`:

- **Postman / `curl.exe`:**
  - Base URL: `http://127.0.0.1:8000`
  - Ejemplo público: `http://127.0.0.1:8000/api/v1/catalog/references`

- **Windows WPF (`cluster-jam-desktop`):**
  - Base URL: `http://127.0.0.1:8000/` (vía variable `$env:CLUSTERJAM_API_BASE_URL = 'http://127.0.0.1:8000/'` o `appsettings.local.json`).
  - **Importante:** actualmente `ClusterJAM.Desktop.Data/Configuration/ApiSettings.cs` valida `uri.Scheme == Uri.UriSchemeHttps` y rechaza `http://127.0.0.1:8000/`. Para consumir este gateway local sin TLS desde WPF habrá que permitir `http` únicamente para loopback en modo desarrollo. El script de humo `tools/Test-LocalAuth.ps1` del repositorio desktop sí permite `http` en loopback y se puede ejecutar directo contra `http://127.0.0.1:8000/`.

- **Emulador Android (AVD):**
  - Base URL: `http://10.0.2.2:8000` (Android Emulator enruta `10.0.2.2` automáticamente al `127.0.0.1` del host Windows).
  - **Importante:** Android bloquea HTTP sin cifrar por defecto desde API 28+. Habilita cleartext **únicamente en la variante `debug`** (por ejemplo mediante `src/debug/res/xml/network_security_config.xml` permitiendo `10.0.2.2` y `127.0.0.1`).

- **Teléfono Android físico conectado por USB (`adb reverse`):**
  ```powershell
  adb devices
  adb reverse tcp:8000 tcp:8000
  ```
  Configura la base URL de la app Android en `http://127.0.0.1:8000`. Al terminar, puedes quitar el reenvío con:
  ```powershell
  adb reverse --remove tcp:8000
  ```

---

## 6. Claves opcionales para flujos completos

El stack levanta y responde `200 OK` en todos los `/health/*/ready` sin claves de Storage ni Stripe. Para habilitar funcionalidades adicionales en `infra\local\.env`:

- **Fotos de catálogo:** define `CATALOG_STORAGE_KEY` (llave backend de Supabase Storage) y recrea `catalog` (`docker compose up -d catalog`).
- **Archivos e imágenes de personalización:** pon `PERSONALIZATION_STORAGE_ENABLED=true` y `PERSONALIZATION_STORAGE_KEY=sb_secret_...` y recrea `personalization` y `personalization-worker`.
- **Cobros y webhooks de prueba en pagos:** define `STRIPE_SECRET_KEY=sk_test_...` y `STRIPE_WEBHOOK_SECRET=whsec_...` y recrea `payments`.
