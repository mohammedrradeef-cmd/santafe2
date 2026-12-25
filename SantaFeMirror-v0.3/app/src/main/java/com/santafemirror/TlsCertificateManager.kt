package com.santafemirror

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

data class TlsMaterial(
    val sslContext: SSLContext,
    val caCertificate: X509Certificate,
    val fingerprint: String,
    val certificateFileName: String
)

object TlsCertificateManager {
    private const val CA_KEY_FILE = "santafe-root-ca.pk8"
    private const val CA_CERT_FILE = "santafe-root-ca.der"
    private const val ROOT_CERT_PREFIX = "SantaFeMirror-RootCA-"

    fun createServerTls(context: Context, ipAddress: String): TlsMaterial {
        val provider = BouncyCastleProvider()
        val (caKeyPair, caCertificate) = loadOrCreateRootCa(context, provider)
        val serverPair = generateRsaKeyPair()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + 30L * 24L * 60L * 60L * 1000L)
        val issuer = X500Name.getInstance(caCertificate.subjectX500Principal.encoded)
        val subject = X500Name("CN=SantaFe Mirror Local Server")
        val random = SecureRandom()

        val builder = JcaX509v3CertificateBuilder(
            issuer,
            BigInteger(159, random).add(BigInteger.ONE),
            notBefore,
            notAfter,
            subject,
            serverPair.public
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment)
        )
        builder.addExtension(
            Extension.extendedKeyUsage,
            true,
            ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth)
        )
        builder.addExtension(
            Extension.subjectAlternativeName,
            false,
            GeneralNames(GeneralName(GeneralName.iPAddress, ipAddress))
        )

        val holder = builder.build(
            JcaContentSignerBuilder("SHA256withRSA").setProvider(provider).build(caKeyPair.private)
        )
        val serverCertificate = JcaX509CertificateConverter()
            .setProvider(provider)
            .getCertificate(holder)
        serverCertificate.checkValidity(Date())
        serverCertificate.verify(caCertificate.publicKey)

        val keyPassword = "SantaFeMirrorEphemeralKey".toCharArray()
        val keyStore = KeyStore.getInstance("PKCS12")
        keyStore.load(null, null)
        keyStore.setKeyEntry(
            "santafe-server",
            serverPair.private,
            keyPassword,
            arrayOf(serverCertificate, caCertificate)
        )

        val keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keyManagerFactory.init(keyStore, keyPassword)

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(keyManagerFactory.keyManagers, null, SecureRandom())

        val fingerprint = sha256Fingerprint(caCertificate.encoded)
        val certificateFileName = "$ROOT_CERT_PREFIX${fingerprint.take(12).replace(":", "")}.cer"
        saveRootCertificateToDownloads(context, caCertificate.encoded, certificateFileName)

        return TlsMaterial(sslContext, caCertificate, fingerprint, certificateFileName)
    }

    private fun loadOrCreateRootCa(
        context: Context,
        provider: BouncyCastleProvider
    ): Pair<KeyPair, X509Certificate> {
        val keyFile = File(context.filesDir, CA_KEY_FILE)
        val certFile = File(context.filesDir, CA_CERT_FILE)

        if (keyFile.exists() && certFile.exists()) {
            val privateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(certFile.inputStream()) as X509Certificate
            return Pair(KeyPair(certificate.publicKey, privateKey), certificate)
        }

        val keyPair = generateRsaKeyPair()
        val now = System.currentTimeMillis()
        val name = X500Name("CN=SantaFe Mirror Local Root CA")
        val holder = JcaX509v3CertificateBuilder(
            name,
            BigInteger(159, SecureRandom()).add(BigInteger.ONE),
            Date(now - 60_000L),
            Date(now + 5L * 365L * 24L * 60L * 60L * 1000L),
            name,
            keyPair.public
        )
            .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            .addExtension(
                Extension.keyUsage,
                true,
                KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign)
            )
            .build(JcaContentSignerBuilder("SHA256withRSA").setProvider(provider).build(keyPair.private))

        val certificate = JcaX509CertificateConverter()
            .setProvider(provider)
            .getCertificate(holder)
        certificate.verify(keyPair.public)

        keyFile.writeBytes(keyPair.private.encoded)
        certFile.writeBytes(certificate.encoded)
        return Pair(keyPair, certificate)
    }

    private fun generateRsaKeyPair(): KeyPair {
        return KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom())
        }.generateKeyPair()
    }

    private fun sha256Fingerprint(encodedCertificate: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(encodedCertificate)
        return digest.joinToString(":") { byte -> "%02X".format(byte) }
    }

    private fun saveRootCertificateToDownloads(
        context: Context,
        encodedCertificate: ByteArray,
        fileName: String
    ) {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val idColumn = MediaStore.MediaColumns._ID
        val displayNameColumn = MediaStore.MediaColumns.DISPLAY_NAME

        val existingUri = resolver.query(
            collection,
            arrayOf(idColumn),
            "$displayNameColumn = ?",
            arrayOf(fileName),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(idColumn))
                android.content.ContentUris.withAppendedId(collection, id)
            } else {
                null
            }
        }

        val uri = existingUri ?: resolver.insert(
            collection,
            ContentValues().apply {
                put(displayNameColumn, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pkix-cert")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        ) ?: throw IllegalStateException("Unable to create the certificate file in Downloads")

        resolver.openOutputStream(uri, "wt")?.use { output ->
            output.write(encodedCertificate)
        } ?: throw IllegalStateException("Unable to write the certificate file")

        resolver.update(
            uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null
        )
    }
}
