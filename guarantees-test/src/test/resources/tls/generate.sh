#!/bin/sh
# Test-only certificates for TlsTest. Nothing here protects anything: the private keys are public.
#   ca.crt                    the CA that signed the brokers' certificate (its key is deleted)
#   server.crt / server.key   the brokers' certificate, valid for DNS:localhost only (not 127.0.0.1)
#   truststore.p12            ca.crt in a PKCS12 truststore, password "changeit"
#   rogue-ca.crt              another CA, which signed nothing the brokers use
#   self-signed.crt / .key    a certificate for localhost that nobody trusts
# Run from this directory to regenerate.
set -e
days=36500
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days $days \
    -subj "/CN=Conduit test CA" -keyout ca.key -out ca.crt
openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes \
    -subj "/CN=localhost" -keyout server.key -out server.csr
printf "subjectAltName=DNS:localhost\nextendedKeyUsage=serverAuth\n" > server.ext
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial -days $days \
    -extfile server.ext -out server.crt
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days $days \
    -subj "/CN=Rogue CA" -keyout rogue-ca.key -out rogue-ca.crt
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days $days \
    -subj "/CN=localhost" -addext "subjectAltName=DNS:localhost" -keyout self-signed.key -out self-signed.crt
rm -f server.csr server.ext ca.srl ca.key rogue-ca.key truststore.p12
keytool -importcert -noprompt -storetype PKCS12 -keystore truststore.p12 -storepass changeit \
    -alias conduit-test-ca -file ca.crt
