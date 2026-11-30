// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.encryption.smime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileTrustStoreTest {

    private static final String PASSWORD = "changeit";

    @TempDir
    Path directory;

    @Test
    void get_whenFileIsMissing_throwsNoSuchFileException() {
        FileTrustStore trustStore = new FileTrustStore(
                () -> directory.resolve("missing").toString(), () -> PASSWORD);

        assertThrows(NoSuchFileException.class, trustStore::get);
    }

    @Test
    void get_loadsCertificatesFromFile() throws Exception {
        Path file = directory.resolve("cacerts");
        writeKeyStore(file, javaDefaultCertificate());

        KeyStore loaded = new FileTrustStore(file::toString, () -> PASSWORD).get();

        assertTrue(loaded.containsAlias("trusted-ca"));
    }

    private static Certificate javaDefaultCertificate() throws Exception {
        KeyStore javaTrustStore = new FileTrustStore(
                () -> Path.of(System.getProperty("java.home"), "lib", "security", "cacerts").toString(),
                () -> PASSWORD).get();
        return javaTrustStore.getCertificate(javaTrustStore.aliases().nextElement());
    }

    private static void writeKeyStore(Path file, Certificate certificate) throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(null, null);
        keyStore.setCertificateEntry("trusted-ca", certificate);
        try (OutputStream outputStream = Files.newOutputStream(file)) {
            keyStore.store(outputStream, PASSWORD.toCharArray());
        }
    }
}
