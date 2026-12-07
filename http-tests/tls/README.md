# Test key material

`cert.pem` and `key.pem` are a self-signed certificate for `localhost` and `127.0.0.1` (EC P-256, ten years) and its
private key, made for the TLS check of S6 (`tlsCheck`) and nothing else. They protect nothing: never use them for a
server that anyone else reaches. Made with:

```
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 3650 -subj "/CN=localhost" \
  -addext "subjectAltName=DNS:localhost,IP:127.0.0.1" -keyout key.pem -out cert.pem
```
