// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zextras.mailbox.encryption.smime;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

public class CachedTrustStore implements TrustStore {

    private record Entry(KeyStore keyStore, long loadedAtMillis) {}

    private final TrustStore loader;
    private final long ttlMillis;
    private final LongSupplier currentTimeMillis;
    private final AtomicReference<Entry> cached = new AtomicReference<>();

    public CachedTrustStore(TrustStore loader, Duration ttl, LongSupplier currentTimeMillis) {
        this.loader = loader;
        this.ttlMillis = ttl.toMillis();
        this.currentTimeMillis = currentTimeMillis;
    }

    @Override
    public KeyStore get() throws GeneralSecurityException, IOException {
        long now = currentTimeMillis.getAsLong();
        Entry entry = cached.get();
        if (entry != null && now - entry.loadedAtMillis() < ttlMillis) {
            return entry.keyStore();
        }
        KeyStore loaded = loader.get();
        cached.set(new Entry(loaded, now));
        return loaded;
    }
}
