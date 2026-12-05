# Guía de arranque inicial de infraestructura (CI/CD + 2 VMs)

Esta guía contiene únicamente los pasos manuales que se ejecutan **una sola vez** para preparar las dos VM, los self-hosted runners, los certificados TLS/mTLS y los secretos en GitHub.

---

## 1. Pasos manuales de arranque inicial (una sola vez)

### 1.1 Levantar VM A y VM B con Vagrant

Ejecuta esto en cada máquina física (Laptop A para VM A y Laptop B para VM B) desde la raíz de `cluster-jam`:

```bash
cp infra/vagrant/Vagrantfile.example Vagrantfile
```

Edita `Vagrantfile` en cada máquina:
- Laptop A: `VM_NAME = "cluster-jam-vm-a"` (y fija IP si deseas: `config.vm.network "public_network", ip: "<IP_VM_A>"`).
- Laptop B: `VM_NAME = "cluster-jam-vm-b"` (y fija IP si deseas: `config.vm.network "public_network", ip: "<IP_VM_B>"`).

Levanta cada VM y anota su IP LAN:

```bash
vagrant up
vagrant ssh
ip -4 addr show
```

### 1.2 Registrar los self-hosted runners en `AngelPuch/cluster-jam-deploy`

En GitHub abre `AngelPuch/cluster-jam-deploy` → **Settings → Actions → Runners → New self-hosted runner** (Linux, x64) para obtener `<RUNNER_VERSION>` y `<RUNNER_TOKEN>`.

**En VM A** (dentro de `vagrant ssh`):

```bash
mkdir -p ~/actions-runner && cd ~/actions-runner
curl -o actions-runner-linux-x64.tar.gz -L "https://github.com/actions/runner/releases/download/v<RUNNER_VERSION>/actions-runner-linux-x64-<RUNNER_VERSION>.tar.gz"
tar xzf actions-runner-linux-x64.tar.gz
./config.sh \
  --url https://github.com/AngelPuch/cluster-jam-deploy \
  --token <RUNNER_TOKEN> \
  --name clusterjam-node-a \
  --labels clusterjam-node-a \
  --unattended
sudo ./svc.sh install vagrant
sudo ./svc.sh start
sudo ./svc.sh status
```

**En VM B** (dentro de `vagrant ssh`, usando un nuevo `<RUNNER_TOKEN>`):

```bash
mkdir -p ~/actions-runner && cd ~/actions-runner
curl -o actions-runner-linux-x64.tar.gz -L "https://github.com/actions/runner/releases/download/v<RUNNER_VERSION>/actions-runner-linux-x64-<RUNNER_VERSION>.tar.gz"
tar xzf actions-runner-linux-x64.tar.gz
./config.sh \
  --url https://github.com/AngelPuch/cluster-jam-deploy \
  --token <RUNNER_TOKEN> \
  --name clusterjam-node-b \
  --labels clusterjam-node-b \
  --unattended
sudo ./svc.sh install vagrant
sudo ./svc.sh start
sudo ./svc.sh status
```

### 1.3 Generar certificados TLS/mTLS y preparar los `.env`

Ejecuta esto una sola vez en tu máquina local (Git Bash / Linux / WSL) desde la raíz de `cluster-jam`, usando las IPs estables obtenidas en el paso 1.1:

```bash
bash infra/certs/generate-certs.sh <IP_VM_A> <IP_VM_B>
```

Luego:
1. Coloca la CA pública de PostgreSQL de Supabase (`prod-ca-2021.crt`) en `infra/certs/supabase-ca.crt`.
2. Respalda `infra/certs/ca.key` localmente fuera de Git (nunca la subas a GitHub ni la incluyas en `CERTS_B64`).
3. Entrega únicamente `infra/certs/ca.crt` a los clientes (Android / WPF / curl / Postman).
4. Crea y completa los archivos `.env` de cada nodo:

```bash
cp infra/node-a/.env.example infra/node-a/.env
cp infra/node-b/.env.example infra/node-b/.env
```

Asegúrate de que coincidan `VM_B_IP=<IP_VM_B>` en `node-a/.env`, `VM_A_IP=<IP_VM_A>` en `node-b/.env`, `SUPABASE_URL` y `RABBITMQ_PAYMENTS_PASSWORD` en ambos archivos.

### 1.4 Generar los bloques Base64 (`ENV_B64` y `CERTS_B64`)

Desde la raíz de `cluster-jam` (Git Bash / Linux / WSL):

```bash
# Nodo A (incluye ca.crt + supabase-ca.crt + certificados de VM A; NUNCA ca.key)
base64 -w 0 infra/node-a/.env > node-a.env.b64
tar -czf - -C infra/certs \
  ca.crt supabase-ca.crt \
  nginx.crt nginx.key nginx-client.crt nginx-client.key \
  rabbitmq.crt rabbitmq.key \
  auth.crt auth.key \
  profile.crt profile.key \
  catalog.crt catalog.key \
  reports.crt reports.key \
  | base64 -w 0 > node-a.certs.b64

# Nodo B (incluye ca.crt + certificados de VM B; NUNCA ca.key ni nginx-client.key)
base64 -w 0 infra/node-b/.env > node-b.env.b64
tar -czf - -C infra/certs \
  ca.crt \
  personalization.crt personalization.key \
  personalization-client.crt personalization-client.key \
  personalization-grpc.crt personalization-grpc.key \
  payments.crt payments.key \
  orders.crt orders.key orders-client.crt orders-client.key \
  | base64 -w 0 > node-b.certs.b64

# Verificar que cada bloque esté debajo del límite de 48 KB (49152 bytes) de GitHub Secrets
wc -c node-a.env.b64 node-a.certs.b64 node-b.env.b64 node-b.certs.b64
```

Copia el contenido exacto de cada archivo `.b64` en el Environment Secret correspondiente (tabla de la sección 2) y elimina los archivos temporales:

```bash
rm -f node-a.env.b64 node-a.certs.b64 node-b.env.b64 node-b.certs.b64
```

### 1.5 Crear los 7 proyectos monorepo en SonarQube Cloud

En SonarQube Cloud vincula `AngelPuch/cluster-jam` en modo **monorepo** y crea los 7 proyectos usando exactamente estas claves (sustituyendo `<SONAR_ORGANIZATION>` por tu clave de organización):

- `<SONAR_ORGANIZATION>_cluster-jam-auth`
- `<SONAR_ORGANIZATION>_cluster-jam-profile`
- `<SONAR_ORGANIZATION>_cluster-jam-catalog`
- `<SONAR_ORGANIZATION>_cluster-jam-personalization`
- `<SONAR_ORGANIZATION>_cluster-jam-payments`
- `<SONAR_ORGANIZATION>_cluster-jam-orders`
- `<SONAR_ORGANIZATION>_cluster-jam-reports`

---

## 2. Secrets, Environment Secrets y Variables en GitHub

### Repositorio `AngelPuch/cluster-jam` (público)

Configurar en **Settings → Secrets and variables → Actions**:

| Tipo | Alcance | Nombre | Valor / Propósito |
| - | - | - | - |
| Secret | Repository | `DOCKERHUB_USERNAME` | Usuario de Docker Hub (ej. `angelph`). |
| Secret | Repository | `DOCKERHUB_TOKEN` | Access Token de Docker Hub con permiso de lectura y escritura. |
| Secret | Repository | `SONAR_TOKEN` | Token generado en SonarQube Cloud para analizar los 7 proyectos. |
| Secret | Repository | `DEPLOY_DISPATCH_TOKEN` | Fine-Grained PAT limitado únicamente al repo `AngelPuch/cluster-jam-deploy` con permiso **Actions: Read and write**. |
| Variable | Repository | `SONAR_ORGANIZATION` | Clave de tu organización en SonarQube Cloud (usada para construir `<SONAR_ORGANIZATION>_cluster-jam-<servicio>`). |

### Repositorio `AngelPuch/cluster-jam-deploy` (privado)

Crear primero los Environments `node-a` y `node-b` en **Settings → Environments**, y configurar:

| Tipo | Alcance | Nombre | Valor / Propósito |
| - | - | - | - |
| Variable | Repository | `AUTO_DEPLOY` | `false` durante desarrollo (solo registra el digest en `versions.env`); `true` durante la ventana con ambas VM encendidas. |
| Variable | Repository | `DOCKERHUB_USERNAME` | Opcional (por defecto `angelph`). Valida el prefijo de imagen aceptado en `versions.env`. |
| Environment Secret | Environment `node-a` | `ENV_B64` | Contenido de `node-a.env.b64` (Base64 de `infra/node-a/.env`). |
| Environment Secret | Environment `node-a` | `CERTS_B64` | Contenido de `node-a.certs.b64` (Base64 del `.tar.gz` con `ca.crt`, `supabase-ca.crt` y certs/keys de VM A). |
| Environment Secret | Environment `node-b` | `ENV_B64` | Contenido de `node-b.env.b64` (Base64 de `infra/node-b/.env`). |
| Environment Secret | Environment `node-b` | `CERTS_B64` | Contenido de `node-b.certs.b64` (Base64 del `.tar.gz` con `ca.crt` y certs/keys de VM B). |
