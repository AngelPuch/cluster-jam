#!/usr/bin/env bash
set -euo pipefail

export DEBIAN_FRONTEND=noninteractive

echo "=== Actualizando paquetes e instalando dependencias base ==="
apt-get update -y
apt-get install -y --no-install-recommends \
  ca-certificates curl git openssl

echo "=== Configurando repositorio oficial de Docker ==="
install -d -m 0755 /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
chmod 644 /etc/apt/keyrings/docker.asc

# shellcheck source=/dev/null
source /etc/os-release
cat > /etc/apt/sources.list.d/docker.sources <<EOF
Types: deb
URIs: https://download.docker.com/linux/ubuntu
Suites: ${VERSION_CODENAME}
Components: stable
Architectures: $(dpkg --print-architecture)
Signed-By: /etc/apt/keyrings/docker.asc
EOF

echo "=== Instalando Docker Engine y Docker Compose ==="
apt-get update -y
apt-get install -y --no-install-recommends \
  docker-ce docker-ce-cli containerd.io docker-compose-plugin

systemctl enable --now docker
usermod -aG docker vagrant

echo "=== Verificando instalacion ==="
docker --version
docker compose version
openssl version
echo "=== Listo. Ingresa con 'vagrant ssh' para usar Docker sin sudo ==="
