// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.encryption.smime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zimbra.common.soap.Element;
import java.io.FileNotFoundException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import javax.activation.DataHandler;
import javax.mail.Message.RecipientType;
import javax.mail.Session;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeBodyPart;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import javax.mail.util.ByteArrayDataSource;
import javax.security.auth.x500.X500Principal;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoGeneratorBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.mail.smime.SMIMESigned;
import org.bouncycastle.mail.smime.SMIMESignedGenerator;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class SmimeHandlerImplTest {

    private static final String SENDER = "user@demo.zextras.io";
    private static final AtomicLong SERIAL = new AtomicLong(System.currentTimeMillis());

    private static KeyPair issuerKeyPair;
    private static KeyPair signerKeyPair;
    private static X509Certificate issuerCertificate;
    private static X509Certificate otherIssuerCertificate;
    private static X509Certificate validSignerCertificate;
    private static X509Certificate expiredSignerCertificate;

    @BeforeAll
    static void setUpAll() throws Exception {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        issuerKeyPair = newKeyPair();
        signerKeyPair = newKeyPair();
        issuerCertificate = selfSignedCa("CN=MyCA, O=MyOrganization, C=US", issuerKeyPair);
        otherIssuerCertificate = selfSignedCa("CN=OtherCA, O=OtherOrganization, C=US", newKeyPair());
        validSignerCertificate = signerCertificate(daysFromNow(-30), daysFromNow(365));
        expiredSignerCertificate = signerCertificate(daysFromNow(-30), daysFromNow(-2));
    }

    @ParameterizedTest
    @MethodSource("namesAndCommonNames")
    void extractCN_returnsFirstCommonName(String name, String expected) {
        assertEquals(expected, handler(trustStoreWith(issuerCertificate)).extractCN(name));
    }

    static Stream<Arguments> namesAndCommonNames() {
        return Stream.of(
                Arguments.of("1", ""),
                Arguments.of("CN", ""),
                Arguments.of("CN=", ""),
                Arguments.of("cn=", ""),
                Arguments.of("Cn=test", "test"),
                Arguments.of("CN=test2", "test2"),
                Arguments.of("cn=test3", "test3"),
                Arguments.of("cn=test3,cn=test4", "test3"),
                Arguments.of("abc=xyz,cn=test3,cn=test4", "test3"));
    }

    @Test
    void getX509Certificates_whenMessageHasNoCertificates_returnsEmptyList() throws Exception {
        MimeMessage message = signedMessage(validSignerCertificate, List.of(), textBody());

        assertTrue(SmimeHandlerImpl.getX509Certificates(smimeSigned(message)).isEmpty());
    }

    @Test
    void getX509Certificates_returnsSignerAndIssuerCertificates() throws Exception {
        MimeMessage message = signedMessage(validSignerCertificate,
                List.of(validSignerCertificate, issuerCertificate), textBody());

        assertEquals(List.of(validSignerCertificate, issuerCertificate),
                SmimeHandlerImpl.getX509Certificates(smimeSigned(message)));
    }

    @Test
    void verifyMessageSignature_whenVerificationIsDisabled_returnsFalse() throws Exception {
        SmimeHandlerImpl handler = new SmimeHandlerImpl(() -> false, trustStoreWith(issuerCertificate));
        Element element = new Element.JSONElement("test");

        assertFalse(handler.verifyMessageSignature(null, element, validSignedMessage(textBody()), null));
        assertTrue(element.listElements("signature").isEmpty());
    }

    @Test
    void verifyMessageSignature_whenTrustStoreCannotBeLoaded_returnsError() throws Exception {
        SmimeHandlerImpl handler = handler(() -> {
            throw new FileNotFoundException("cacerts_not_found");
        });
        Element element = new Element.JSONElement("test");

        assertFalse(handler.verifyMessageSignature(null, element, validSignedMessage(textBody()), null));
        assertEquals("ERROR", messageCode(element));
    }

    @Test
    void verifyMessageSignature_whenIssuerIsNotTrusted_returnsUntrusted() throws Exception {
        Element element = new Element.JSONElement("test");

        boolean valid = handler(trustStoreWith(otherIssuerCertificate))
                .verifyMessageSignature(null, element, validSignedMessage(textBody()), null);

        assertFalse(valid);
        assertEquals("UNTRUSTED", messageCode(element));
    }

    @Test
    void verifyMessageSignature_whenIssuerIsTrusted_returnsValid() throws Exception {
        Element element = new Element.JSONElement("test");

        boolean valid = handler(trustStoreWith(issuerCertificate))
                .verifyMessageSignature(null, element, validSignedMessage(textBody()), null);

        assertTrue(valid);
        assertEquals("VALID", messageCode(element));
    }

    @Test
    void verifyMessageSignature_whenIssuerIsTrustedAndBodyIsMultipart_returnsValid() throws Exception {
        Element element = new Element.JSONElement("test");

        boolean valid = handler(trustStoreWith(issuerCertificate))
                .verifyMessageSignature(null, element, validSignedMessage(multipartBody()), null);

        assertTrue(valid);
        assertEquals("VALID", messageCode(element));
    }

    @Test
    void verifyMessageSignature_whenSignerCertificateIsExpired_returnsExpired() throws Exception {
        Element element = new Element.JSONElement("test");
        MimeMessage message = signedMessage(expiredSignerCertificate,
                List.of(expiredSignerCertificate, issuerCertificate), textBody());

        boolean valid = handler(trustStoreWith(issuerCertificate))
                .verifyMessageSignature(null, element, message, null);

        assertFalse(valid);
        assertEquals("SIGNER_CERT_EXPIRED", messageCode(element));
    }

    private static SmimeHandlerImpl handler(TrustStore trustStore) {
        return new SmimeHandlerImpl(() -> true, trustStore);
    }

    private static TrustStore trustStoreWith(X509Certificate trustedCertificate) {
        return () -> {
            KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            keyStore.load(null, null);
            keyStore.setCertificateEntry("trusted-ca", trustedCertificate);
            return keyStore;
        };
    }

    private static String messageCode(Element element) throws Exception {
        return element.getElement("signature").getAttribute("messageCode");
    }

    private static SMIMESigned smimeSigned(MimeMessage message) throws Exception {
        return new SMIMESigned((MimeMultipart) message.getContent());
    }

    private static MimeMessage validSignedMessage(MimeBodyPart body) throws Exception {
        return signedMessage(validSignerCertificate, List.of(validSignerCertificate, issuerCertificate), body);
    }

    private static MimeMessage signedMessage(X509Certificate signerCertificate,
            List<X509Certificate> attachedCertificates, MimeBodyPart body) throws Exception {
        SMIMESignedGenerator generator = new SMIMESignedGenerator();
        generator.addSignerInfoGenerator(new JcaSimpleSignerInfoGeneratorBuilder()
                .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .build("SHA256withRSA", signerKeyPair.getPrivate(), signerCertificate));
        generator.addCertificates(new JcaCertStore(attachedCertificates));
        MimeMultipart signed = generator.generate(body);

        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress(SENDER));
        message.setRecipient(RecipientType.TO, new InternetAddress(SENDER));
        message.setSubject("example signed message");
        message.setContent(signed, signed.getContentType());
        message.saveChanges();
        return message;
    }

    private static MimeBodyPart textBody() throws Exception {
        MimeBodyPart body = new MimeBodyPart();
        body.setText("Hello world!");
        return body;
    }

    private static MimeBodyPart multipartBody() throws Exception {
        MimeBodyPart text = new MimeBodyPart();
        text.setText("Hello part 1!");
        MimeBodyPart attachment = new MimeBodyPart();
        attachment.setDataHandler(new DataHandler(new ByteArrayDataSource(
                "attachment content".getBytes(StandardCharsets.UTF_8), "application/octet-stream")));
        attachment.setHeader("Content-Transfer-Encoding", "base64");
        MimeMultipart multipart = new MimeMultipart();
        multipart.addBodyPart(text);
        multipart.addBodyPart(attachment);
        MimeBodyPart body = new MimeBodyPart();
        body.setContent(multipart);
        return body;
    }

    private static KeyPair newKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", BouncyCastleProvider.PROVIDER_NAME);
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static X509Certificate selfSignedCa(String distinguishedName, KeyPair keyPair) throws Exception {
        X500Name name = new X500Name(distinguishedName);
        X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(name, nextSerial(),
                daysFromNow(-30), daysFromNow(765), name, keyPair.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        return sign(builder, keyPair);
    }

    private static X509Certificate signerCertificate(Date notBefore, Date notAfter) throws Exception {
        X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                issuerCertificate.getSubjectX500Principal(), nextSerial(),
                notBefore, notAfter, new X500Principal("CN=" + SENDER), signerKeyPair.getPublic());
        builder.addExtension(Extension.subjectAlternativeName, false,
                new GeneralNames(new GeneralName(GeneralName.rfc822Name, SENDER)));
        return sign(builder, issuerKeyPair);
    }

    private static X509Certificate sign(X509v3CertificateBuilder builder, KeyPair signingKeyPair) throws Exception {
        return new JcaX509CertificateConverter().setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .getCertificate(builder.build(
                        new JcaContentSignerBuilder("SHA256WithRSAEncryption").build(signingKeyPair.getPrivate())));
    }

    private static BigInteger nextSerial() {
        return BigInteger.valueOf(SERIAL.incrementAndGet());
    }

    private static Date daysFromNow(int days) {
        return Date.from(Instant.now().plus(Duration.ofDays(days)));
    }
}
