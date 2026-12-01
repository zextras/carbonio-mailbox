// SPDX-FileCopyrightText: 2022 Synacor, Inc.
//
// SPDX-License-Identifier: Zimbra-1.3
package com.zimbra.cs.smime;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import javax.mail.internet.MimeMessage;

import com.zextras.mailbox.encryption.smime.SmimeHandlerImpl;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.SoapProtocol;
import com.zimbra.cs.account.Account;
import com.zextras.mailbox.encryption.EncryptionHandler;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.signature.SignatureHandler;

public abstract class SmimeHandler implements SignatureHandler, EncryptionHandler {

    private static final AtomicReference<SmimeHandler> INSTANCE = new AtomicReference<>();

    public static void registerHandler(SmimeHandler handler) {
        INSTANCE.set(handler);
    }

    public static SmimeHandler getHandler() {
        SmimeHandler handler = INSTANCE.get();
        if (handler != null) {
            return handler;
        }
        return INSTANCE.updateAndGet(current -> current != null ? current : new SmimeHandlerImpl());
    }

    public abstract void updateCryptoFlags(Message msg, Element m,
        MimeMessage originalMimeMessage, MimeMessage decryptedMimeMessage);

    public abstract MimeMessage decodePKCS7Message(Account account, MimeMessage pkcs7MimeMessage);


    public abstract void encodeCertificate(Account account, Element elem, String certData,
            SoapProtocol mResponseProtocol, List<String> emailAddresses);
}

