// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.client;

import org.junit.jupiter.api.Test;

import com.zimbra.common.soap.Element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit test for {@link ZFolder}.
 *
 * @author ysasaki
 */
class ZFolderTest {

    @Test
    void defaultView() throws Exception {
        String xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='appointment'/>";
        ZFolder folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.appointment, folder.getDefaultView());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='contact'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.contact, folder.getDefaultView());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='conversation'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.conversation, folder.getDefaultView());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='message'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.message, folder.getDefaultView());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='remote'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.remote, folder.getDefaultView());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='search'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.search, folder.getDefaultView());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='voice'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.voice, folder.getDefaultView());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.unknown, folder.getDefaultView());
        assertEquals(1, folder.getImapMODSEQ());

        xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='2' name='X' ms='1' n='0' l='11' view='XXX'/>";
        folder = new ZFolder(Element.parseXML(xml), null, null);
        assertEquals(ZFolder.View.unknown, folder.getDefaultView());
        assertEquals(2, folder.getImapMODSEQ());
    }

    @Test
    void onlyMailFoldersAreVisibleInImap() throws Exception {
        assertFalse(folderWithView("appointment").isVisibleInImap());
        assertFalse(folderWithView("contact").isVisibleInImap());
        assertTrue(folderWithView("message").isVisibleInImap());
    }

    private static ZFolder folderWithView(String view) throws Exception {
        String xml = "<folder id='1' rev='1' s='0' i4next='2' i4ms='1' name='X' ms='1' n='0' l='11' view='" + view + "'/>";
        return new ZFolder(Element.parseXML(xml), null, null);
    }

}
