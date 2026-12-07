package com.anjunar.scalaee.http

/** The key material of an HTTPS listener (docs/ARCHITECTURE.md 5.5), platform-neutral: PEM text, which both engines
  * read, the JVM's into an `SSLContext` and Node's into `https.createServer`. The protocol versions and ciphers are the
  * platform's defaults (14); ALPN offers `http/1.1`.
  *
  * `certificateChain` holds one or more `CERTIFICATE` blocks, the server's first; `privateKey` one `PRIVATE KEY` block
  * (PKCS #8, unencrypted), RSA or EC. On the JVM, `JvmTls.configuration(sslContext)` wraps an `SSLContext` instead.
  */
final class TlsConfiguration private[http] (val certificateChain: String, val privateKey: String, private[http] val platform: Option[Any]):
  override def toString: String = if platform.isDefined then "TlsConfiguration(platform context)" else "TlsConfiguration(PEM)"

object TlsConfiguration:
  /** From PEM text. */
  def pem(certificateChain: String, privateKey: String): TlsConfiguration =
    if !certificateChain.contains("-----BEGIN CERTIFICATE-----") then
      throw new IllegalArgumentException("the certificate chain holds no PEM CERTIFICATE block")
    if !privateKey.contains("-----BEGIN PRIVATE KEY-----") then
      throw new IllegalArgumentException(
        "the private key is no unencrypted PKCS #8 PEM block (BEGIN PRIVATE KEY); convert it with `openssl pkcs8 -topk8 -nocrypt`")
    new TlsConfiguration(certificateChain, privateKey, None)
