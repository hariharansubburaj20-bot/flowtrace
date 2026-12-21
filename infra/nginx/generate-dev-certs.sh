#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CERT_DIR="${1:-$SCRIPT_DIR/certs}"
mkdir -p "$CERT_DIR"

OPENSSL_CFG="$(mktemp)"
trap 'rm -f "$OPENSSL_CFG"' EXIT

cat > "$OPENSSL_CFG" <<'EOF'
[req]
default_bits       = 2048
prompt             = no
default_md         = sha256
req_extensions     = req_ext
distinguished_name = dn

[dn]
C  = US
ST = California
L  = San Francisco
O  = FlowTrace Dev
CN = localhost

[req_ext]
subjectAltName = @alt_names

[alt_names]
DNS.1 = localhost
DNS.2 = flowtrace-nginx
IP.1  = 127.0.0.1
EOF

openssl req -x509 -nodes -days 365 \
  -newkey rsa:2048 \
  -keyout "$CERT_DIR/flowtrace.key" \
  -out "$CERT_DIR/flowtrace.crt" \
  -config "$OPENSSL_CFG" \
  -extensions req_ext

chmod 600 "$CERT_DIR/flowtrace.key"
chmod 644 "$CERT_DIR/flowtrace.crt"
echo "Generated dev TLS certificate in $CERT_DIR (flowtrace.crt, flowtrace.key)"
