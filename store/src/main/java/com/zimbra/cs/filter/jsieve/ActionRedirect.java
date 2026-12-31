// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.filter.jsieve;

public class ActionRedirect extends org.apache.jsieve.mail.ActionRedirect {

    private boolean copy;
    private final boolean userDefined;

    public ActionRedirect(String address) {
        this(address, false);
    }

    public ActionRedirect(String address, boolean copy) {
        this(address, copy, false);
    }

    public ActionRedirect(String address, boolean copy, boolean userDefined) {
        super(address);
        this.setCopy(copy);
        this.userDefined = userDefined;
    }

    /**
     * @return true if the redirect comes from the user's own filter rules, false if it comes
     *     from an admin-defined script
     */
    public boolean isUserDefined() {
        return userDefined;
    }

    public boolean isCopy() {
        return copy;
    }

    public void setCopy(boolean copy) {
        this.copy = copy;
    }

}
