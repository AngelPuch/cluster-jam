# Certificados TLS y mTLS (OpenSSL)

Esta carpeta contiene únicamente el script `generate-certs.sh`. Todos los certificados (`*.crt`) y llaves privadas (`*.key`) generados están ignorados por Git y **nunca** deben versionarse ni copiarse dentro de imágenes Docker (siempre se montan en solo lectura `:ro`).

## Uso rápido (ejecutar solo en VM A)

```bash
bash infra/certs/generate-certs.sh <IP_VM_A> <IP_VM_B>
```

## Distribución entre máquinas

- **Se quedan únicamente en VM A:**
  - `ca.key` (**jamás se monta en contenedores ni sale de VM A**)
  - `nginx-client.crt` / `nginx-client.key` (identidad cliente mTLS exclusiva de NGINX)
  - `nginx.{crt,key}`, `auth.{crt,key}`, `profile.{crt,key}`, `catalog.{crt,key}`, `rabbitmq.{crt,key}`, `reports.{crt,key}`
  - `supabase-ca.crt`: descargar la CA pública de PostgreSQL desde *Supabase Dashboard → Database Settings → SSL Configuration* y guardarla manualmente en `infra/certs/supabase-ca.crt` para que `auth` valide la conexión a la outbox administrada.
- **Se copian a VM B mediante `scp`** (y proteger la carpeta en VM B con `chmod 700 ~/cluster-jam/infra/certs`):
  - `ca.crt` (certificado público de la CA)
  - `personalization.{crt,key}`, `personalization-client.{crt,key}`, `personalization-grpc.{crt,key}`, `payments.{crt,key}` y futuros `orders.{crt,key}`, `orders-client.{crt,key}`.
- **Se entrega a clientes (`Android Kotlin`, `Windows WPF`, `curl`, Postman):**
  - Únicamente `ca.crt` (nunca llaves privadas ni certificados de cliente).
