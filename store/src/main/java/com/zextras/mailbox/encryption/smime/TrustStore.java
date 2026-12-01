// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.encryption.smime;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

@FunctionalInterface
public interface TrustStore {

    KeyStore get() throws GeneralSecurityException, IOException;
}
