// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.encryption.smime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CachedTrustStoreTest {

    private static final Duration TTL = Duration.ofMinutes(10);

    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicLong now = new AtomicLong(1_000L);

    @Test
    void get_withinTtl_loadsOnce() throws Exception {
        CachedTrustStore trustStore = new CachedTrustStore(this::newKeyStore, TTL, now::get);

        KeyStore first = trustStore.get();
        now.addAndGet(TTL.toMillis() - 1);
        KeyStore second = trustStore.get();

        assertSame(first, second);
        assertEquals(1, loads.get());
    }

    @Test
    void get_afterTtl_reloads() throws Exception {
        CachedTrustStore trustStore = new CachedTrustStore(this::newKeyStore, TTL, now::get);

        KeyStore first = trustStore.get();
        now.addAndGet(TTL.toMillis());
        KeyStore second = trustStore.get();

        assertNotSame(first, second);
        assertEquals(2, loads.get());
    }

    @Test
    void get_whenLoadFails_doesNotCacheTheFailure() throws Exception {
        CachedTrustStore trustStore = new CachedTrustStore(this::failFirstThenLoad, TTL, now::get);

        assertThrows(IOException.class, trustStore::get);
        trustStore.get();

        assertEquals(2, loads.get());
    }

    private KeyStore newKeyStore() throws GeneralSecurityException, IOException {
        loads.incrementAndGet();
        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(null, null);
        return keyStore;
    }

    private KeyStore failFirstThenLoad() throws GeneralSecurityException, IOException {
        if (loads.get() == 0) {
            loads.incrementAndGet();
            throw new IOException("truststore not readable");
        }
        return newKeyStore();
    }
}
