// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

/*
 * Created on Sep 23, 2004
 *
 * Window - Preferences - Java - Code Style - Code Templates
 */
package com.zimbra.cs.account;

import com.zimbra.common.service.ServiceException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * @author schemers
 *
 * Window - Preferences - Java - Code Style - Code Templates
 */
public class Cos extends ZAttrCos {
 
    private final ConcurrentMap<String, Object> mAccountDefaults = new ConcurrentHashMap<>();

    public Cos(String name, String id, Map<String,Object> attrs, Provisioning prov) {
        super(name, id, attrs, prov);
        resetData();
    }
    
    @Override
    public EntryType getEntryType() {
        return EntryType.COS;
    }

	@Override
    protected void resetData() {
        super.resetData();
        try {
            refreshDefaults(AttributeFlag.accountInherited, mAccountDefaults);
        } catch (ServiceException e) {
            // TODO log
        }
    }

    public Map<String, Object> getAccountDefaults() {
        return mAccountDefaults;
    }
    
    public boolean isDefaultCos() {
        return getName().equals(Provisioning.DEFAULT_COS_NAME) ||
                getName().equals(Provisioning.DEFAULT_EXTERNAL_COS_NAME);
    }
}
