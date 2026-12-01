// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.service.mail;

import java.util.Map;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxImap;
import com.zimbra.soap.ZimbraSoapContext;
import com.zimbra.soap.mail.message.BeginTrackingIMAPResponse;

public class BeginTrackingImap extends MailDocumentHandler {

    @Override
    public Element handle(Element request, Map<String, Object> context)
            throws ServiceException {
        ZimbraSoapContext zsc = getZimbraSoapContext(context);
        Mailbox mbox = getRequestedMailbox(zsc);
        new MailboxImap(mbox).beginTrackingImap();
        return zsc.jaxbToElement(new BeginTrackingIMAPResponse());
    }

}
