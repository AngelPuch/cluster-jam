#!/usr/bin/env bash
set -euo pipefail

# Genera una sola CA local y todos los certificados TLS/mTLS para VM A y VM B.
# Uso: bash infra/certs/generate-certs.sh <IP_VM_A> <IP_VM_B>
# Nunca subir *.key ni ca.key a Git ni copiar ca.key dentro de contenedores Docker.

if [[ $# -ne 2 ]]; then
  echo "Uso: $0 <IP_VM_A> <IP_VM_B>" >&2
  exit 1
fi

VM_A_IP="$1"
VM_B_IP="$2"
CERTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

mkdir -p "$CERTS_DIR"
chmod 700 "$CERTS_DIR"
cd "$CERTS_DIR"

echo "=== 1. Autoridad Certificadora local (CA) ==="
if [[ ! -f ca.key || ! -f ca.crt ]]; then
  openssl genrsa -out ca.key 4096
  openssl req -x509 -new -sha256 -days 365 \
    -key ca.key -out ca.crt \
    -subj "/CN=ClusterJAM-Local-CA" \
    -addext "basicConstraints=critical,CA:TRUE" \
    -addext "keyUsage=critical,keyCertSign,cRLSign" \
    -addext "subjectKeyIdentifier=hash"
  chmod 600 ca.key
  chmod 644 ca.crt
  echo "CA creada: ca.crt y ca.key"
else
  echo "Reutilizando CA existente: ca.crt"
fi

generate_server_cert() {
  local name="$1"
  local cn="$2"
  local san="$3"

  openssl genrsa -out "${name}.key" 2048
  openssl req -new -key "${name}.key" -out "${name}.csr" -subj "/CN=${cn}"

  cat > "${name}.ext" <<EOF
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
subjectAltName = ${san}
EOF

  openssl x509 -req -in "${name}.csr" \
    -CA ca.crt -CAkey ca.key -CAcreateserial \
    -out "${name}.crt" -days 365 -sha256 \
    -extfile "${name}.ext"

  rm -f "${name}.csr" "${name}.ext"
  # La carpeta infra/certs tiene chmod 700; 644 permite lectura :ro a contenedores non-root (UID 999/1000/10001).
  chmod 644 "${name}.crt" "${name}.key"
}

generate_client_cert() {
  local name="$1"
  local cn="$2"

  openssl genrsa -out "${name}.key" 2048
  openssl req -new -key "${name}.key" -out "${name}.csr" -subj "/CN=${cn}"

  cat > "${name}.ext" <<EOF
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature
extendedKeyUsage = clientAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
EOF

  openssl x509 -req -in "${name}.csr" \
    -CA ca.crt -CAkey ca.key -CAcreateserial \
    -out "${name}.crt" -days 365 -sha256 \
    -extfile "${name}.ext"

  rm -f "${name}.csr" "${name}.ext"
  chmod 644 "${name}.crt" "${name}.key"
}

echo "=== 2. Certificados de VM A (IP: ${VM_A_IP}) ==="
generate_server_cert "nginx"    "nginx-gateway" "IP:${VM_A_IP},IP:127.0.0.1"
generate_client_cert "nginx-client" "nginx-mtls-client"
generate_server_cert "auth"     "auth"          "DNS:auth"
generate_server_cert "profile"  "profile"       "DNS:profile"
generate_server_cert "catalog"  "catalog"       "DNS:catalog,IP:${VM_A_IP}"
generate_server_cert "rabbitmq" "rabbitmq"      "DNS:rabbitmq,IP:${VM_A_IP}"
generate_server_cert "reports"  "reports"       "DNS:reports"

echo "=== 3. Certificados de VM B (IP: ${VM_B_IP}) ==="
generate_server_cert "personalization"      "personalization"      "IP:${VM_B_IP},DNS:personalization"
generate_client_cert "personalization-client" "personalization-mtls-client"
generate_server_cert "personalization-grpc" "personalization-grpc" "DNS:personalization-grpc,IP:${VM_B_IP}"
generate_server_cert "payments"             "payments"             "IP:${VM_B_IP},DNS:payments"
generate_server_cert "orders"               "orders"               "IP:${VM_B_IP},DNS:orders"
generate_client_cert "orders-client"        "orders-mtls-client"

echo "=== 4. Verificando cadena de certificados ==="
openssl verify -CAfile ca.crt \
  nginx.crt auth.crt profile.crt catalog.crt rabbitmq.crt reports.crt \
  personalization.crt personalization-grpc.crt payments.crt orders.crt
openssl verify -purpose sslclient -CAfile ca.crt nginx-client.crt personalization-client.crt orders-client.crt

cat <<EOF

Certificados listos en ${CERTS_DIR}.
Siguiente paso: copia SOLO ca.crt y los certificados de VM B hacia VM B (NUNCA ca.key ni nginx-client.key):

  scp ${CERTS_DIR}/ca.crt \\
      ${CERTS_DIR}/personalization.crt ${CERTS_DIR}/personalization.key \\
      ${CERTS_DIR}/personalization-client.crt ${CERTS_DIR}/personalization-client.key \\
      ${CERTS_DIR}/personalization-grpc.crt ${CERTS_DIR}/personalization-grpc.key \\
      ${CERTS_DIR}/payments.crt ${CERTS_DIR}/payments.key \\
      ${CERTS_DIR}/orders.crt ${CERTS_DIR}/orders.key \\
      ${CERTS_DIR}/orders-client.crt ${CERTS_DIR}/orders-client.key \\
      vagrant@${VM_B_IP}:~/cluster-jam/infra/certs/
  ssh vagrant@${VM_B_IP} "chmod 700 ~/cluster-jam/infra/certs"
EOF
