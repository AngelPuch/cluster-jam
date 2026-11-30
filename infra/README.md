# Despliegue distribuido de Cluster JAM en 2 VMs

Despliegue sencillo basado en **Vagrant + Ubuntu 24.04 + Docker Compose + NGINX + OpenSSL** repartido en **2 computadoras físicas** dentro de la misma LAN, descargando imágenes preconstruidas desde Docker Hub (`angelph/cluster-jam-<servicio>:${IMAGE_TAG:-latest}`) sin compilar código en las VMs.

## Estructura de `infra/`

- `vagrant/`: plantilla `Vagrantfile.example` y `script-provision.sh` (Docker + Compose + OpenSSL).
- `certs/`: generador OpenSSL `generate-certs.sh` (CA única + TLS Tramo 1 + mTLS Tramo 2).
- `nginx/`: proxy inverso único (`default.conf.template` y `mtls-proxy.conf`).
- `rabbitmq/`: configuración AMQPS (`rabbitmq.conf`) e inicializador de topología (`init-broker.sh`).
- `postgres/`: scripts `001-bootstrap-*.sql` que crean roles con privilegios mínimos al inicializar cada BD.
- `node-a/` y `node-b/`: archivos `compose.yaml` y `.env.example` para VM A y VM B.
- `local/`: despliegue local Full Stack en Docker Desktop (Windows) en HTTP y AMQP planos, sin TLS ni mTLS (ver [local/README.md](local/README.md)).
- `ci/`: scripts de aprovisionamiento del broker desechable usados **únicamente** por GitHub Actions (`catalog-ci.yml` y `payments-ci.yml`).

## Arquitectura (3 + 2 activos → 4 + 3 al agregar `orders` y `reports`)

```text
Clientes (Android Kotlin / Windows WPF / curl / Postman)
        |  Tramo 1: HTTPS / TLS convencional (:443, cliente confia en ca.crt)
        v
+-------------------------------------------------------------------+
| VM A (IP_VM_A) - Gateway, Identidad y Catalogo                    |
|  - nginx    (:443)  -> presenta nginx.crt y cliente mTLS          |
|  - rabbitmq (:5671) -> AMQPS (TLS) para VM A y VM B               |
|  - auth     (:8080) -> sin BD local (Supabase Auth/Outbox Cloud)  |
|  - profile  (:8080) -> db-profile (:5432, red privada)            |
|  - catalog  (8444 -> :8080, HTTPS + mTLS para /api/v1/internal)   |
|             -> db-catalogo (:5432, red privada, -Xmx512m)         |
|  - [futuro] reports (:8080) -> db-reports (:5432, red privada)    |
+-------------------------------------------------------------------+
        |  Tramo 2 LAN: HTTPS + mTLS (:8441, :8442, futuro :8443; VM B -> VM A :8444)
        |  Broker LAN:  AMQPS + TLS  (:5671 via extra_hosts rabbitmq)
        v
+-------------------------------------------------------------------+
| VM B (IP_VM_B) - Comercio, Pagos y Personalizacion                |
|  - personalization       (8441 -> :8080, HTTPS + mTLS)            |
|  - personalization-worker (Pillow, imagenes hasta 10 MB)          |
|  - personalization-grpc  (:50051, gRPC + mTLS interno)            |
|  - db-personalizacion    (:5432, red privada)                     |
|  - payments              (8442 -> :8080, HTTPS + mTLS)            |
|  - db-pagos              (:5432, red privada)                     |
|  - [futuro] orders       (8443 -> :8080, -Xmx512m) + db-orders    |
+-------------------------------------------------------------------+
```

## 1. Crear cada VM con Vagrant (en Laptop A y Laptop B)

`Vagrantfile` está en `.gitignore` para no subir IPs ni recursos locales a GitHub. En cada máquina física:

```bash
cp infra/vagrant/Vagrantfile.example Vagrantfile
# Editar VM_NAME ("cluster-jam-vm-a" o "cluster-jam-vm-b") y el perfil de RAM/vCPUs si aplica
vagrant up
vagrant ssh
```

Dentro de cada VM, anotar su IP LAN (`ip -4 addr show`) y clonar el repositorio:

```bash
git clone https://github.com/AngelPuch/cluster-jam.git ~/cluster-jam
cd ~/cluster-jam
```

## 2. Generar certificados TLS/mTLS (solo en VM A)

```bash
bash infra/certs/generate-certs.sh <IP_VM_A> <IP_VM_B>
```

1. Coloca la CA pública de PostgreSQL de Supabase (`prod-ca-2021.crt`) en `infra/certs/supabase-ca.crt` (VM A).
2. Copia **únicamente** `ca.crt` y los certificados de VM B hacia VM B usando el comando `scp` que imprime el script (nunca `ca.key` ni `nginx-client.key`), y protege la carpeta en VM B con `chmod 700 ~/cluster-jam/infra/certs`.
3. Entrega solo `ca.crt` a los clientes (`Android Kotlin`, `Windows WPF`, `curl` o Postman).

## 3. Levantar VM A y VM B (sin compilar)

### En VM A
```bash
cp infra/node-a/.env.example infra/node-a/.env
# Completar VM_B_IP, SUPABASE_*, contraseñas, CATALOG_CURSOR_KEY y CATALOG_INTERNAL_API_KEY
cd ~/cluster-jam/infra/node-a
docker compose pull
docker compose up -d rabbitmq
bash ../rabbitmq/init-broker.sh
docker compose up -d
docker compose ps
docker exec cluster-jam-nginx nginx -t
```

### En VM B
```bash
chmod 700 ~/cluster-jam/infra/certs
cp infra/node-b/.env.example infra/node-b/.env
# Completar VM_A_IP, SUPABASE_URL, contraseñas y RABBITMQ_PAYMENTS_PASSWORD (igual que en VM A)
cd ~/cluster-jam/infra/node-b
docker compose pull
docker compose up -d
docker compose ps
```

> **Claves opcionales para funcionalidad completa:** los archivos `.env.example` permiten levantar y verificar salud/TLS/mTLS de inmediato sin secretos externos. Para habilitar subidas de fotos/archivos y cobros de prueba, llena además `CATALOG_STORAGE_KEY` en VM A, `PERSONALIZATION_STORAGE_ENABLED=true` + `PERSONALIZATION_STORAGE_KEY` (`sb_secret_...`) en VM B y `STRIPE_SECRET_KEY` (`sk_test_...`) + `STRIPE_WEBHOOK_SECRET` (`whsec_...`) en VM B.

## 4. Comandos de verificación (TLS + mTLS)

```bash
# 1) Validar cadena de certificados y usos extendidos (EKU)
openssl verify -CAfile infra/certs/ca.crt infra/certs/nginx.crt infra/certs/auth.crt infra/certs/profile.crt infra/certs/catalog.crt
openssl verify -purpose sslclient -CAfile infra/certs/ca.crt infra/certs/nginx-client.crt
openssl x509 -in infra/certs/nginx.crt -noout -ext subjectAltName,extendedKeyUsage
openssl x509 -in infra/certs/nginx-client.crt -noout -ext extendedKeyUsage

# 2) Inspeccionar handshake TLS en Tramo 1 (esperado: Verify return code: 0 (ok))
openssl s_client -connect <IP_VM_A>:443 -CAfile infra/certs/ca.crt \
  -verify_ip <IP_VM_A> -verify_return_error </dev/null

# 3) Probar todos los microservicios a traves de NGINX (cliente SIN cert de cliente)
curl --cacert infra/certs/ca.crt https://<IP_VM_A>/health/auth/ready
curl --cacert infra/certs/ca.crt https://<IP_VM_A>/health/profile/ready
curl --cacert infra/certs/ca.crt https://<IP_VM_A>/health/catalog/ready
curl --cacert infra/certs/ca.crt https://<IP_VM_A>/health/personalization/ready
curl --cacert infra/certs/ca.crt https://<IP_VM_A>/health/payments/ready

# 4) Prueba negativa mTLS: conectar directo a VM B SIN certificado de cliente (DEBE fallar en TLS)
curl -v --cacert infra/certs/ca.crt https://<IP_VM_B>:8441/health/live
curl -v --cacert infra/certs/ca.crt https://<IP_VM_B>:8442/health/live

# 5) Prueba positiva mTLS directa a VM B presentando nginx-client.crt (desde VM A -> 200 OK)
curl --cacert infra/certs/ca.crt \
  --cert infra/certs/nginx-client.crt --key infra/certs/nginx-client.key \
  https://<IP_VM_B>:8441/health/live

# 6) Rutas internas de catalogo: bloqueadas en NGINX publico (:443 -> 404) y protegidas con mTLS + X-Api-Key en :8444
curl -i --cacert infra/certs/ca.crt https://<IP_VM_A>/api/v1/internal/variants/00000000-0000-0000-0000-000000000001
curl -v --cacert infra/certs/ca.crt https://<IP_VM_A>:8444/health/live
curl -i --cacert infra/certs/ca.crt \
  --cert infra/certs/personalization-client.crt --key infra/certs/personalization-client.key \
  -H "X-Api-Key: <CATALOG_INTERNAL_API_KEY>" \
  https://<IP_VM_A>:8444/api/v1/internal/variants/<VARIANT_ID>
```
