package com.anjunar.scalaee.http

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.US_ASCII
import java.security.{KeyFactory, KeyStore, PrivateKey}
import java.security.cert.{Certificate, CertificateFactory}
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.{KeyManagerFactory, SSLContext}

import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** TLS on the JVM (docs/ARCHITECTURE.md 6.2): an `SSLContext` from PEM text, or the application's own. */
object JvmTls:
  /** A configuration that uses `context` as it is, for key material the application loads itself (a key store, a
    * hardware module). Only the JVM's engine accepts it.
    */
  def configuration(context: SSLContext): TlsConfiguration = new TlsConfiguration("", "", Some(context))

  /** The context of a configuration: the application's, or one built from the PEM text. */
  def context(tls: TlsConfiguration): SSLContext = tls.platform match
    case Some(c: SSLContext) => c
    case Some(other)         => throw new IllegalArgumentException(s"no TLS configuration of the JVM: $other")
    case None                => fromPem(tls.certificateChain, tls.privateKey)

  def fromPem(certificateChain: String, privateKey: String): SSLContext =
    val chain: Array[Certificate] =
      CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(certificateChain.getBytes(US_ASCII)))
        .asScala.toArray
    if chain.isEmpty then throw new IllegalArgumentException("the certificate chain is empty")
    val key       = this.privateKey(privateKey)
    val password  = Array.emptyCharArray
    val store     = KeyStore.getInstance("PKCS12")
    store.load(null, null)
    store.setKeyEntry("server", key, password, chain)
    val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    keys.init(store, password)
    val context = SSLContext.getInstance("TLS")
    context.init(keys.getKeyManagers, null, null)
    context

  private def privateKey(pem: String): PrivateKey =
    val begin = "-----BEGIN PRIVATE KEY-----"
    val end   = "-----END PRIVATE KEY-----"
    val from  = pem.indexOf(begin)
    val to    = pem.indexOf(end)
    if from < 0 || to < from then throw new IllegalArgumentException("no PEM PRIVATE KEY block (PKCS #8)")
    val der  = Base64.getMimeDecoder.decode(pem.substring(from + begin.length, to))
    val spec = new PKCS8EncodedKeySpec(der)
    Seq("RSA", "EC", "Ed25519", "Ed448").iterator
      .flatMap(a => try Some(KeyFactory.getInstance(a).generatePrivate(spec)) catch case NonFatal(_) => None)
      .nextOption()
      .getOrElse(throw new IllegalArgumentException("the private key is neither RSA, EC nor EdDSA"))
