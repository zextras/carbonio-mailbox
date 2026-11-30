// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.encryption.smime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.function.Supplier;

public class FileTrustStore implements TrustStore {

    private final Supplier<String> path;
    private final Supplier<String> password;

    public FileTrustStore(Supplier<String> path, Supplier<String> password) {
        this.path = path;
        this.password = password;
    }

    @Override
    public KeyStore get() throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        try (InputStream inputStream = Files.newInputStream(Path.of(path.get()))) {
            keyStore.load(inputStream, password.get().toCharArray());
        }
        return keyStore;
    }
}
