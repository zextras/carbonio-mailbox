// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.client;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Joiner;
import com.google.common.collect.Lists;
import com.google.common.primitives.Ints;
import com.zimbra.client.ZMailbox.OpenIMAPFolderParams;
import com.zimbra.client.ZSearchParams.Cursor;
import com.zimbra.common.mailbox.ItemIdentifier;
import com.zimbra.common.mailbox.MailItemType;
import com.zimbra.common.mailbox.MailboxImapStore;
import com.zimbra.common.mailbox.OpContext;
import com.zimbra.common.mailbox.ZimbraMailItem;
import com.zimbra.common.mailbox.ZimbraQueryHitResults;
import com.zimbra.common.mailbox.ZimbraSearchParams;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.MailConstants;
import com.zimbra.soap.mail.message.BeginTrackingIMAPRequest;
import com.zimbra.soap.mail.message.GetIMAPRecentCutoffRequest;
import com.zimbra.soap.mail.message.GetIMAPRecentCutoffResponse;
import com.zimbra.soap.mail.message.GetIMAPRecentRequest;
import com.zimbra.soap.mail.message.GetIMAPRecentResponse;
import com.zimbra.soap.mail.message.GetModifiedItemsIDsRequest;
import com.zimbra.soap.mail.message.GetModifiedItemsIDsResponse;
import com.zimbra.soap.mail.message.IMAPCopyRequest;
import com.zimbra.soap.mail.message.IMAPCopyResponse;
import com.zimbra.soap.mail.message.ItemActionRequest;
import com.zimbra.soap.mail.message.ItemActionResponse;
import com.zimbra.soap.mail.message.ListIMAPSubscriptionsRequest;
import com.zimbra.soap.mail.message.ListIMAPSubscriptionsResponse;
import com.zimbra.soap.mail.message.OpenIMAPFolderRequest;
import com.zimbra.soap.mail.message.OpenIMAPFolderResponse;
import com.zimbra.soap.mail.message.RecordIMAPSessionRequest;
import com.zimbra.soap.mail.message.RecordIMAPSessionResponse;
import com.zimbra.soap.mail.message.ResetRecentMessageCountRequest;
import com.zimbra.soap.mail.message.SaveIMAPSubscriptionsRequest;
import com.zimbra.soap.mail.type.ActionSelector;
import com.zimbra.soap.mail.type.IMAPItemInfo;
import com.zimbra.soap.mail.type.ImapCursorInfo;
import com.zimbra.soap.mail.type.ImapMessageInfo;
import com.zimbra.soap.type.SearchSortBy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class ZMailboxImap implements MailboxImapStore {

  private final ZMailbox zmbox;

  public ZMailboxImap(ZMailbox zmbox) {
    this.zmbox = zmbox;
  }

  public void recordImapSession(ItemIdentifier folderId) throws ServiceException {
    RecordIMAPSessionRequest req = new RecordIMAPSessionRequest(folderId.toString());
    RecordIMAPSessionResponse resp = zmbox.invokeJaxb(req);
    String folderUuid = resp.getFolderUuid();
    int lastItemId = resp.getLastItemId();
    ZFolder folder = new ZMailboxFolders(zmbox).getFolderByUuid(folderUuid);
    if (folder != null) {
      folder.updateImapRECENTCutoff(lastItemId);
    }
  }

  public ItemActionResponse resetImapUid(List<Integer> idList) throws ServiceException {
    String ids = Joiner.on(",").join(idList);
    ActionSelector action =
        ActionSelector.createForIdsAndOperation(ids, MailConstants.OP_RESET_IMAP_UID);
    ItemActionRequest req = new ItemActionRequest(action);
    return zmbox.invokeJaxb(req);
  }

  /**
   * @return the list of new IMAP UIDs corresponding to the specified items
   */
  @Override
  public List<Integer> resetImapUid(OpContext octxt, List<Integer> itemIds)
      throws ServiceException {
    if ((null == itemIds) || itemIds.isEmpty()) {
      return Collections.emptyList();
    }
    resetImapUid(itemIds);
    // TODO:  ItemAction returns the original IDs.  However, the underlying mailbox
    //        operation on the server returns the new UIDs - i.e. ItemAction throws away that
    // information.
    //        If performance is a problem probably worth creating a dedicated SOAP request.
    List<ZimbraMailItem> zmis =
        new ZMailboxItems(zmbox).getItemsById(octxt, ItemIdentifier.fromAccountIdAndItemIds(zmbox.getAccountId(), itemIds));
    if ((null == zmis) || zmis.isEmpty()) {
      return Collections.emptyList();
    }
    List<Integer> newImapUIDs = Lists.newArrayListWithExpectedSize(zmis.size());
    for (ZimbraMailItem zmi : zmis) {
      newImapUIDs.add(zmi.getImapUid());
    }
    return newImapUIDs;
  }

  /**
   * Resets the mailbox's "recent message count" to 0. A message is considered "recent" if: (a) it's
   * not a draft or a sent message, and (b) it was added since the last write operation associated
   * with any SOAP session.
   */
  @Override
  public void resetRecentMessageCount(OpContext octxt) throws ServiceException {
    ResetRecentMessageCountRequest req = new ResetRecentMessageCountRequest();
    zmbox.invokeJaxb(req);
  }

  /**
   * Will not return modified folders or tags
   *
   * @return a List of IDs of all caller-visible MailItems modified since the checkpoint
   */
  @Override
  public List<Integer> getIdsOfModifiedItemsInFolder(OpContext octxt, int lastSync, int folderId)
      throws ServiceException {
    GetModifiedItemsIDsRequest req = new GetModifiedItemsIDsRequest(folderId, lastSync);
    GetModifiedItemsIDsResponse resp = zmbox.invokeJaxb(req);
    return resp.getIds();
  }

  public Set<String> listIMAPSubscriptions() throws ServiceException {
    ListIMAPSubscriptionsRequest req = new ListIMAPSubscriptionsRequest();
    ListIMAPSubscriptionsResponse resp = zmbox.invokeJaxb(req);
    return resp.getSubscriptions();
  }

  public void saveIMAPsubscriptions(Set<String> subscriptions) throws ServiceException {
    SaveIMAPSubscriptionsRequest req = new SaveIMAPSubscriptionsRequest(subscriptions);
    zmbox.invokeJaxb(req);
  }

  @Override
  public ZimbraQueryHitResults searchImap(OpContext octx, ZimbraSearchParams params)
      throws ServiceException {
    ZSearchParams zparams = new ZSearchParams((ZSearchParams) params);
    SearchSortBy origSortBy = zparams.getSortBy();
    if (origSortBy == null || SearchSortBy.none == origSortBy) {
      zparams.setSortBy(SearchSortBy.idAsc); /* need something for cursor to work */
    }
    ZSearchResult result = zmbox.search(zparams);
    List<ZImapSearchHit> imapSearchHits = result.getImapHits();
    List<ZImapSearchHit> imapHits = new ArrayList<>(imapSearchHits);
    while (result.hasMore() && imapSearchHits.size() > 0) {
      ZImapSearchHit last = imapSearchHits.get(imapSearchHits.size() - 1);
      last.getSortField();
      Cursor cursor = new Cursor(last.getId(), last.getSortField());
      zparams.setCursor(cursor);
      result = zmbox.search(zparams);
      imapSearchHits = result.getImapHits();
      imapHits.addAll(imapSearchHits);
    }
    return new ZRemoteQueryHitResults(imapHits);
  }

  @Override
  public ZimbraSearchParams createSearchParams(String queryString) {
    return new ZSearchParams(queryString);
  }

  @VisibleForTesting
  public OpenIMAPFolderResponse fetchImapFolderChunk(OpenIMAPFolderParams params)
      throws ServiceException {
    OpenIMAPFolderRequest req = new OpenIMAPFolderRequest();
    req.setFolderId(params.getFolderId().toString());
    req.setLimit(params.getLimit());
    if (params.getCursorId() != null) {
      req.setCursor(new ImapCursorInfo(params.getCursorId()));
    }
    return zmbox.invokeJaxb(req);
  }

  public void beginTrackingImap() throws ServiceException {
    if (!zmbox.getAccountInfo(false).getIsImapTracked()) {
      zmbox.invokeJaxb(new BeginTrackingIMAPRequest());
    }
  }

  /**
   * Iterate OpenImapFolderRequests until all results have been returned
   *
   * @return
   * @throws ServiceException
   */
  public List<ImapMessageInfo> openImapFolder(ItemIdentifier folderId, int chunkSize)
      throws ServiceException {
    List<ImapMessageInfo> msgs = new ArrayList<>();
    String cursorId = null;
    OpenIMAPFolderResponse folderInfo = null;
    do {
      OpenIMAPFolderParams params = new OpenIMAPFolderParams(folderId);
      params.setLimit(chunkSize);
      if (cursorId != null) {
        params.setCursorId(cursorId);
      }
      folderInfo = fetchImapFolderChunk(params);
      List<ImapMessageInfo> results = folderInfo.getImapMessageInfo();
      if (results.isEmpty()) {
        break;
      } else {
        ImapCursorInfo cursor = folderInfo.getCursor();
        if (cursor == null) {
          // fall back to last message of this results page
          cursorId = String.valueOf(results.get(results.size() - 1).getId());
        } else {
          cursorId = cursor.getId();
        }
        msgs.addAll(results);
      }
    } while (folderInfo.getHasMore());
    return msgs;
  }

  public int getImapRECENT(String folderId) throws ServiceException {
    GetIMAPRecentResponse resp = zmbox.invokeJaxb(new GetIMAPRecentRequest(folderId));
    return resp.getNum();
  }

  public int getImapRECENTCutoff(String folderId) throws ServiceException {
    GetIMAPRecentCutoffResponse resp = zmbox.invokeJaxb(new GetIMAPRecentCutoffRequest(folderId));
    return resp.getCutoff();
  }

  /**
   * @return List of IMAP UIDs
   */
  public List<Integer> imapCopy(int[] itemIds, MailItemType type, int folderId)
      throws ServiceException {
    List<Integer> result = Lists.newArrayList();
    IMAPCopyResponse resp =
        zmbox.invokeJaxb(new IMAPCopyRequest(Ints.join(",", itemIds), type.toString(), folderId));
    List<IMAPItemInfo> items = resp.getItems();
    for (IMAPItemInfo item : items) {
      result.add(item.getImapUid());
    }
    return result;
  }
}
