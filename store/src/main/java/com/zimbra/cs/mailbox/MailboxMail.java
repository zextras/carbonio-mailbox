// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.mailbox;

import com.google.common.base.Strings;
import com.google.common.io.Closeables;
import com.google.common.primitives.Ints;
import com.zimbra.common.calendar.ZCalendar.ICalTok;
import com.zimbra.common.calendar.ZCalendar.ZVCalendar;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.mime.MimeConstants;
import com.zimbra.common.mime.Rfc822ValidationInputStream;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.BufferStream;
import com.zimbra.common.util.ByteUtil;
import com.zimbra.common.util.CopyInputStream;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.DataSource;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.db.DbDataSource;
import com.zimbra.cs.html.BrowserDefang;
import com.zimbra.cs.html.DefangFactory;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.mailbox.MailItem.CustomMetadata;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.MailServiceException.NoSuchItemException;
import com.zimbra.cs.mailbox.Tag.NormalizedTags;
import com.zimbra.cs.mime.MPartInfo;
import com.zimbra.cs.mime.Mime;
import com.zimbra.cs.mime.ParsedMessage.CalendarPartInfo;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.mime.ParsedMessageDataSource;
import com.zimbra.cs.mime.ParsedMessageOptions;
import com.zimbra.cs.redolog.op.CreateMessage;
import com.zimbra.cs.redolog.op.SaveDraft;
import com.zimbra.cs.redolog.op.StoreIncomingBlob;
import com.zimbra.cs.service.mail.SendDeliveryReport;
import com.zimbra.cs.service.util.ItemData;
import com.zimbra.cs.service.util.ItemId;
import com.zimbra.cs.stats.ZimbraPerf;
import com.zimbra.cs.store.Blob;
import com.zimbra.cs.store.MailboxBlob;
import com.zimbra.cs.store.StagedBlob;
import com.zimbra.cs.store.StoreManager;
import com.zimbra.cs.util.AccountUtil;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.mail.MessagingException;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimePart;

public class MailboxMail {

  private final Mailbox mbox;

  public MailboxMail(Mailbox mbox) {
    this.mbox = mbox;
  }

  /**
   * Returns the <tt>Message</tt> with the specified id.
   *
   * @throws NoSuchItemException if the item does not exist
   */
  public Message getMessageById(OperationContext octxt, int id) throws ServiceException {
    return (Message) mbox.getItemById(octxt, id, MailItem.Type.MESSAGE);
  }

  public List<Message> getMessagesByConversation(OperationContext octxt, int convId)
      throws ServiceException {
    return getMessagesByConversation(octxt, convId, SortBy.DATE_ASC, -1);
  }

  public List<Message> getMessagesByConversation(
      OperationContext octxt, int convId, SortBy sort, int limit) throws ServiceException {
    return getMessagesByConversation(octxt, convId, sort, limit, false);
  }

  public List<Message> getMessagesByConversation(
      OperationContext octxt, int convId, SortBy sort, int limit, boolean excludeSpamAndTrash)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("getMessagesByConversation", octxt);
      List<Message> msgs = getConversationById(convId).getMessages(sort, limit);

      boolean hasMailboxAccess = mbox.hasFullAccess();
      List<Message> filteredMsgs = new ArrayList<>(msgs.size());
      for (Message msg : msgs) {
        if (!hasMailboxAccess && !msg.canAccess(ACL.RIGHT_READ)) {
          continue;
        }
        if (excludeSpamAndTrash && (msg.inTrash() || msg.inSpam())) {
          continue;
        }
        filteredMsgs.add(msg);
      }
      msgs = filteredMsgs;
      success = true;
      return msgs;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Conversation getConversationById(OperationContext octxt, int id) throws ServiceException {
    return (Conversation) mbox.getItemById(octxt, id, MailItem.Type.CONVERSATION);
  }

  public Conversation getConversationByHash(OperationContext octxt, String hash)
      throws ServiceException {
    boolean success = false;
    try {
      mbox.beginReadTransaction("getConversationByHash", octxt);
      Conversation conv = mbox.checkAccess(getConversationByHash(hash));
      success = true;
      return conv;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public SenderList getConversationSenderList(int convId) throws ServiceException {
    boolean success = false;
    try {
      mbox.beginTransaction("getSenderList", null);
      Conversation conv = getConversationById(convId);
      SenderList sl = conv.getSenderList();
      success = true;
      return sl;
    } finally {
      mbox.endTransaction(success);
    }
  }

  /**
   * Returns the html message. Message parts are checked for text/html, once the part is found its
   * read and returned as the html description. If not found the null value is returned.
   *
   * @return null if text/html is not found
   * @throws ServiceException
   */
  public String getMsgHtmlDesc(ParsedMessage pm) throws ServiceException {
    String htmlDesc = null;
    if (pm == null) {
      return htmlDesc;
    }

    Account acct = mbox.getAccount();
    MimeMessage mm = pm.getMimeMessage();
    List<MPartInfo> parts = null;
    InputStream stream = null;
    Reader reader = null;
    try {
      parts =
          Mime.getParts(
              mm,
              acct == null
                  ? null
                  : acct.getAttr(Provisioning.A_zimbraPrefMailDefaultCharset, null));
      if (!parts.isEmpty()) {
        String defaultCharset = null;
        MPartInfo mpi = null;
        for (MPartInfo part : parts) {
          if (part != null && part.getContentType().equals(MimeConstants.CT_TEXT_HTML)) {
            mpi = part;
            break;
          }
        }
        if (mpi == null) {
          ZimbraLog.mailbox.debug(
              "Mime part for text/html not found of message '%s' for mailbox '%d'",
              pm.getMessageID(), mbox.getId());
          return htmlDesc;
        }
        MimePart mp = mpi.getMimePart();
        StringWriter sw = new StringWriter();
        Writer out = sw;
        stream = mp.getInputStream();
        reader = Mime.getTextReader(stream, mp.getContentType(), defaultCharset);
        BrowserDefang defanger = DefangFactory.getDefanger(mp.getContentType());
        defanger.defang(reader, false, out);
        htmlDesc = sw.toString();
      }
    } catch (IOException | MessagingException e) {
      ZimbraLog.mailbox.error(
          String.format(
              "Exception while reading text/html from MIME of message '%s' for mailbox '%d'",
              pm.getMessageID(), mbox.getId()),
          e);
    } finally {
      ByteUtil.closeStream(stream);
      Closeables.closeQuietly(reader);
    }
    return htmlDesc;
  }

  public boolean dedupeForSelfMsg(ParsedMessage pm) throws ServiceException {
    if (pm == null) {
      return false;
    }
    CalendarPartInfo cpi = pm.getCalendarPartInfo();
    String msgidHeader = pm.getMessageID();
    boolean dedupe = false;

    if (msgidHeader == null) {
      return false;
    }

    // if the deduping rules say to drop this duplicated incoming message,
    // .... but only dedupe messages not carrying a calendar part
    if (mbox.mSentMessageIDs.containsKey(msgidHeader)
        && (cpi == null || !Appointment.isAcceptableInvite(mbox.getAccount(), cpi))) {
      Account acct = mbox.getAccount();
      switch (acct.getPrefDedupeMessagesSentToSelf()) {
        case dedupeAll:
          {
            dedupe = true;
            break;
          }
        case secondCopyifOnToOrCC:
          try {
            dedupe = !AccountUtil.isDirectRecipient(acct, pm.getMimeMessage());
          } catch (Exception e) {
            ZimbraLog.mailbox.info(e.getMessage());
          }
          break;
        case dedupeNone:
        default:
      }
    }
    return dedupe;
  }

  public int getConversationIdFromReferent(MimeMessage newMsg, int parentID) {
    try {
      // file into same conversation as parent message as long as subject hasn't really changed
      Message parentMsg = getMessageById(null, parentID);
      if (parentMsg
          .getNormalizedSubject()
          .equals(ParsedMessage.normalize(Mime.getSubject(newMsg)))) {
        return parentMsg.getConversationId();
      }
    } catch (Exception e) {
      if (!(e instanceof MailServiceException.NoSuchItemException)) {
        ZimbraLog.mailbox.warn("ignoring error while checking conversation: %d", parentID, e);
      }
    }
    return Mailbox.ID_AUTO_INCREMENT;
  }

  public Message addMessage(
      OperationContext octxt,
      InputStream in,
      long sizeHint,
      Long receivedDate,
      DeliveryOptions dopt,
      DeliveryContext dctxt,
      ItemData id)
      throws IOException, ServiceException {
    int bufLen = Provisioning.getInstance().getLocalServer().getMailDiskStreamingThreshold();
    CopyInputStream cs = new CopyInputStream(in, sizeHint, bufLen, bufLen);
    in = cs;
    Blob blob = null;

    try {
      BufferStream bs = cs.getBufferStream();
      ParsedMessage pm = null;

      Rfc822ValidationInputStream validator = null;
      if (LC.zimbra_lmtp_validate_messages.booleanValue()) {
        validator = new Rfc822ValidationInputStream(cs, LC.zimbra_lmtp_max_line_length.longValue());
        in = validator;
      }

      blob = StoreManager.getInstance().storeIncoming(in);

      if (id != null
          && id.ud != null
          && id.ud.getBlobDigest() != null
          && !id.ud.getBlobDigest().isEmpty()) {
        blob.setDigest(id.ud.getBlobDigest());
      }

      if (validator != null && !validator.isValid()) {
        StoreManager.getInstance().delete(blob);
        throw ServiceException.INVALID_REQUEST("Message content is invalid.", null);
      }

      pm =
          new ParsedMessage(
              new ParsedMessageOptions(
                  blob,
                  bs.isPartial() ? null : bs.getBuffer(),
                  receivedDate,
                  mbox.attachmentsIndexingEnabled()));
      cs.release();
      if (dctxt == null) {
        dctxt = new DeliveryContext();
      }
      dctxt.setIncomingBlob(blob);
      return addMessage(octxt, pm, dopt, dctxt);
    } finally {
      cs.release();
      StoreManager.getInstance().quietDelete(blob);
    }
  }

  public Message addMessage(
      OperationContext octxt,
      InputStream in,
      long sizeHint,
      Long receivedDate,
      DeliveryOptions dopt,
      DeliveryContext dctxt)
      throws IOException, ServiceException {
    return addMessage(octxt, in, sizeHint, receivedDate, dopt, dctxt, null);
  }

  public Message addMessage(
      OperationContext octxt, ParsedMessage pm, DeliveryOptions dopt, DeliveryContext dctxt)
      throws IOException, ServiceException {
    return addMessage(octxt, pm, dopt, dctxt, null);
  }

  public Message addMessage(
      OperationContext octxt,
      ParsedMessage pm,
      DeliveryOptions dopt,
      DeliveryContext dctxt,
      Message.DraftInfo dinfo)
      throws IOException, ServiceException {
    return addMessage(
        octxt,
        pm,
        dopt.getFolderId(),
        dopt.getNoICal(),
        dopt.getFlags(),
        dopt.getTags(),
        dopt.getConversationId(),
        dopt.getRecipientEmail(),
        dinfo,
        dopt.getCustomMetadata(),
        dctxt);
  }

  Message addMessage(
      OperationContext octxt,
      ParsedMessage pm,
      int folderId,
      boolean noICal,
      int flags,
      String[] tags,
      int conversationId,
      String rcptEmail,
      Message.DraftInfo dinfo,
      CustomMetadata customData,
      DeliveryContext dctxt)
      throws IOException, ServiceException {
    // and then actually add the message
    long start = ZimbraPerf.STOPWATCH_MBOX_ADD_MSG.start();

    // We process calendar replies here, where no transaction has yet
    // been started on the current mailbox.  This is because some replies
    // may require starting a transaction on another mailbox.  We thus avoid
    // starting a nested transaction, which doesn't work.
    //
    // In addition, the current mailbox is not locked/synchronized at this
    // point.  If we were synchronized and a reply processing enters a
    // synchronized method on another mailbox, we're locking two mailboxes
    // and that can easily lead to deadlocks.
    //
    // TODO: Generalize this technique for all calendar operations, not
    // just REPLY's.
    //
    if (!noICal) {
      try {
        CalendarPartInfo cpi = pm.getCalendarPartInfo();
        if (cpi != null && Appointment.isAcceptableInvite(mbox.getAccount(), cpi)) {
          if (ICalTok.REPLY.equals(cpi.method)) {
            new MailboxCalendar(mbox).processICalReplies(octxt, cpi.cal, null);
          } else if (ICalTok.COUNTER.equals(cpi.method)) {
            new MailboxCalendar(mbox).processICalReplies(octxt, cpi.cal, pm.getSender());
          }
        }
      } catch (Exception e) {
        ZimbraLog.calendar.warn(
            "Error during calendar processing.  Continuing with message add", e);
      }
    }

    // Store the incoming blob if necessary.
    if (dctxt == null) {
      dctxt = new DeliveryContext();
    }

    boolean deleteMailboxSpecificBlob = false;
    StoreManager sm = StoreManager.getInstance();
    Blob blob = dctxt.getMailBoxSpecificBlob(mbox.getId());
    if (blob == null) {
      blob = dctxt.getIncomingBlob();
      ZimbraLog.filter.debug("MailBoxSpecificBlob is null for mailbox %d", mbox.getId());
    } else {
      deleteMailboxSpecificBlob = true;
      ZimbraLog.filter.debug("got MailBoxSpecificBlob for mailbox %d", mbox.getId());
    }
    boolean deleteIncoming = false;

    if (blob == null) {
      InputStream in = null;
      try {
        in = pm.getRawInputStream();
        blob = sm.storeIncoming(in);
      } finally {
        ByteUtil.closeStream(in);
      }
      dctxt.setIncomingBlob(blob);
      deleteIncoming = true;
    }

    StagedBlob staged = sm.stage(blob, mbox);

    Account account = mbox.getAccount();
    boolean localMsgMarkedRead = false;
    if (account.getPrefMailForwardingAddress() != null
        && account.isFeatureMailForwardingEnabled()
        && account.isFeatureMarkMailForwardedAsRead()) {
      ZimbraLog.mailbox.debug("Marking forwarded message as read.");
      flags = flags & ~Flag.BITMASK_UNREAD;
      localMsgMarkedRead = true;
    }

    mbox.lock.lock();
    try {
      try {
        Message message =
            addMessageInternal(
                octxt,
                pm,
                folderId,
                noICal,
                flags,
                tags,
                conversationId,
                rcptEmail,
                dinfo,
                customData,
                dctxt,
                staged);
        if (localMsgMarkedRead && account.getPrefMailSendReadReceipts().isAlways()) {
          SendDeliveryReport.sendReport(account, message, true, null, null);
        }
        return message;
      } finally {
        if (deleteIncoming) {
          sm.quietDelete(dctxt.getIncomingBlob());
        }
        if (deleteMailboxSpecificBlob) {
          sm.quietDelete(dctxt.getMailBoxSpecificBlob(mbox.getId()));
          dctxt.clearMailBoxSpecificBlob(mbox.getId());
        }
        sm.quietDelete(staged);
      }
    } finally {
      mbox.lock.release();
      ZimbraPerf.STOPWATCH_MBOX_ADD_MSG.stop(start);
    }
  }

  Message addMessageInternal(
      OperationContext octxt,
      ParsedMessage pm,
      int folderId,
      boolean noICal,
      int flags,
      String[] tags,
      int conversationId,
      String rcptEmail,
      Message.DraftInfo dinfo,
      CustomMetadata customData,
      DeliveryContext dctxt,
      StagedBlob staged)
      throws IOException, ServiceException {
    assert mbox.lock.isWriteLockedByCurrentThread();
    if (pm == null) {
      throw ServiceException.INVALID_REQUEST(
          "null ParsedMessage when adding message to mailbox " + mbox.getId(), null);
    }

    if (Math.abs(conversationId) <= Mailbox.HIGHEST_SYSTEM_ID) {
      conversationId = Mailbox.ID_AUTO_INCREMENT;
    }

    CreateMessage redoPlayer = (octxt == null ? null : (CreateMessage) octxt.getPlayer());
    boolean needRedo = mbox.needRedo(octxt, redoPlayer);
    boolean isRedo = redoPlayer != null;

    Blob blob = dctxt.getIncomingBlob();
    if (blob == null) {
      throw ServiceException.FAILURE("Incoming blob not found.", null);
    }

    // make sure we're parsing headers using the target account's charset
    pm.setDefaultCharset(mbox.getAccount().getPrefMailDefaultCharset());

    // quick check to make sure we don't deliver 5 copies of the same message
    String msgidHeader = pm.getMessageID();
    boolean isSent = ((flags & Flag.BITMASK_FROM_ME) != 0);
    if (!isRedo && msgidHeader != null && !isSent && mbox.mSentMessageIDs.containsKey(msgidHeader)) {
      Integer sentMsgID = mbox.mSentMessageIDs.get(msgidHeader);
      if (conversationId == Mailbox.ID_AUTO_INCREMENT) {
        conversationId = getConversationIdFromReferent(pm.getMimeMessage(), sentMsgID);
        ZimbraLog.mailbox.debug(
            "duplicate detected but not deduped (%s); will try to slot into conversation %d",
            msgidHeader, conversationId);
      }
    }

    // caller can't set system flags other than \Draft, \Sent and \Post
    flags &= ~Flag.FLAGS_SYSTEM | Flag.BITMASK_DRAFT | Flag.BITMASK_FROM_ME | Flag.BITMASK_POST;
    // caller can't specify non-message flags
    flags &= Flag.FLAGS_GENERIC | Flag.FLAGS_MESSAGE;

    String digest;
    int msgSize;
    try {
      digest = blob.getDigest();
      msgSize = (int) blob.getRawSize();
    } catch (IOException e) {
      throw ServiceException.FAILURE("Unable to get message properties.", e);
    }

    CreateMessage redoRecorder =
        new CreateMessage(
            mbox.getId(),
            rcptEmail,
            pm.getReceivedDate(),
            dctxt.getShared(),
            digest,
            msgSize,
            folderId,
            noICal,
            flags,
            tags,
            customData);
    StoreIncomingBlob storeRedoRecorder = null;

    // strip out unread flag for internal storage (don't do this before redoRecorder initialization)
    boolean unread = (flags & Flag.BITMASK_UNREAD) > 0;
    flags &= ~Flag.BITMASK_UNREAD;

    // "having attachments" is currently tracked via flags
    if (pm.hasAttachments()) {
      flags |= Flag.BITMASK_ATTACHED;
    } else {
      flags &= ~Flag.BITMASK_ATTACHED;
    }

    // priority is calculated from headers
    flags &= ~(Flag.BITMASK_HIGH_PRIORITY | Flag.BITMASK_LOW_PRIORITY);
    flags |= pm.getPriorityBitmask();

    boolean isSpam = folderId == Mailbox.ID_FOLDER_SPAM;
    boolean isDraft = (flags & Flag.BITMASK_DRAFT) != 0;

    // draft replies get slotted in the same conversation as their parent, if possible
    if (isDraft
        && !isRedo
        && conversationId == Mailbox.ID_AUTO_INCREMENT
        && dinfo != null
        && !Strings.isNullOrEmpty(dinfo.origId)) {
      try {
        ItemId iid = new ItemId(dinfo.origId, mbox.getAccountId());
        if (iid.getId() > 0 && iid.belongsTo(mbox)) {
          conversationId = getMessageById(octxt, iid.getId()).getConversationId();
        }
      } catch (ServiceException e) {
      }
    }

    Message msg = null;
    boolean success = false;

    CustomMetadata.CustomMetadataList extended = MetadataCallback.preDelivery(pm);
    if (customData != null) {
      if (extended == null) {
        extended = customData.asList();
      } else {
        extended.addSection(customData);
      }
    }

    Threader threader = pm.getThreader(mbox);
    String subject = pm.getNormalizedSubject();

    try {
      mbox.beginTransaction("addMessage", octxt, redoRecorder);
      if (isRedo) {
        rcptEmail = redoPlayer.getRcptEmail();
      }

      Tag.NormalizedTags ntags = new Tag.NormalizedTags(mbox, tags);

      Folder folder = new MailboxFolders(mbox).getFolderById(folderId);

      // step 0: preemptively check for quota issues (actual update is done in Message.create)
      if (!mbox.getAccount().isMailAllowReceiveButNotSendWhenOverQuota()) {
        mbox.checkSizeChangeOnAddOperation(mbox.getSize() + staged.getSize());
      }

      // step 1: get an ID assigned for the new message
      int messageId = mbox.getNextItemId(!isRedo ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getMessageId());

      List<Conversation> mergeConvs = null;
      if (isRedo) {
        conversationId = redoPlayer.getConvId();

        // fetch the conversations that were merged in as a result of the original delivery...
        List<Integer> mergeConvIds = redoPlayer.getMergedConvIds();
        mergeConvs = new ArrayList<>(mergeConvIds.size());
        for (int mergeId : mergeConvIds) {
          try {
            mergeConvs.add(getConversationById(mergeId));
          } catch (NoSuchItemException nsie) {
            ZimbraLog.mailbox.debug("could not find merge conversation %d", mergeId);
          }
        }
      }

      // step 2: figure out where the message belongs
      Conversation conv = null;
      if (threader.isEnabled()) {
        boolean isReply = pm.isReply();
        if (conversationId != Mailbox.ID_AUTO_INCREMENT) {
          try {
            // fetch the requested conversation
            //   (we'll ensure that it's receiving new mail after the new message is added to it)
            conv = getConversationById(conversationId);
            ZimbraLog.mailbox.debug("fetched explicitly-specified conversation %d", conv.getId());
          } catch (NoSuchItemException nsie) {
            if (!isRedo) {
              ZimbraLog.mailbox.debug(
                  "could not find explicitly-specified conversation %d", conversationId);
              conversationId = Mailbox.ID_AUTO_INCREMENT;
            }
          }
        } else if (!isRedo && !isSpam && (isReply || (!isSent && !subject.isEmpty()))) {
          List<Conversation> matches = threader.lookupConversation();
          if (matches != null && !matches.isEmpty()) {
            // file the message into the largest conversation, then later merge any other matching
            // convs
            matches.sort(new MailItem.SortSizeDescending());
            conv = matches.remove(0);
            mergeConvs = matches;
          }
        }
      }
      if (conv != null && conv.isTagged(Flag.FlagInfo.MUTED)) {
        // adding a message to a muted conversation marks it muted and read
        unread = false;
        flags |= Flag.BITMASK_MUTED;
      }

      // step 3: create the message and update the cache
      //         and if the message is also an invite, deal with the calendar item
      Conversation convTarget = conv instanceof VirtualConversation ? null : conv;
      if (convTarget != null) {
        ZimbraLog.mailbox.debug(
            "  placing message in existing conversation %d", convTarget.getId());
      }

      CalendarPartInfo cpi = pm.getCalendarPartInfo();
      ZVCalendar iCal = null;
      if (cpi != null && Appointment.isAcceptableInvite(mbox.getAccount(), cpi)) {
        iCal = cpi.cal;
      }
      msg =
          Message.create(
              messageId,
              folder,
              convTarget,
              pm,
              staged,
              unread,
              flags,
              ntags,
              dinfo,
              noICal,
              iCal,
              extended);

      redoRecorder.setMessageId(msg.getId());

      // step 4: create a conversation for the message, if necessary
      if (threader.isEnabled() && convTarget == null) {
        if (conv == null && conversationId == Mailbox.ID_AUTO_INCREMENT) {
          conv = VirtualConversation.create(mbox, msg);
          ZimbraLog.mailbox.debug("placed message %d in vconv %d", msg.getId(), conv.getId());
          redoRecorder.setConvFirstMsgId(-1);
        } else {
          Message[] contents = null;
          VirtualConversation vconv = null;
          if (!isRedo) {
            vconv = (VirtualConversation) conv;
            contents =
                (vconv == null ? new Message[] {msg} : new Message[] {vconv.getMessage(), msg});
          } else {
            // Executing redo.
            int convFirstMsgId = redoPlayer.getConvFirstMsgId();
            Message convFirstMsg = null;
            // If there was a virtual conversation, then...
            if (convFirstMsgId > 0) {
              try {
                convFirstMsg = getMessageById(octxt, redoPlayer.getConvFirstMsgId());
              } catch (MailServiceException e) {
                if (!MailServiceException.NO_SUCH_MSG.equals(e.getCode())) {
                  throw e;
                }
                // The first message of conversation may have been deleted
                // by user between the time of original operation and redo.
                // Handle the case by skipping the updating of its
                // conversation ID.
              }
              // The message may have become part of a real conversation
              // between the original operation and redo.  Leave it alone
              // in that case, and only join it to this message's conversation
              // if it is still a standalone message.
              if (convFirstMsg != null && convFirstMsg.getConversationId() < 0) {
                contents = new Message[] {convFirstMsg, msg};
                vconv = new VirtualConversation(mbox, convFirstMsg);
              }
            }
            if (contents == null) {
              contents = new Message[] {msg};
            }
          }
          redoRecorder.setConvFirstMsgId(vconv != null ? vconv.getMessageId() : -1);
          conv = createConversation(conversationId, contents);
          if (vconv != null) {
            ZimbraLog.mailbox.debug("removed vconv %d", vconv.getId());
            vconv.removeChild(vconv.getMessage());
          }
          // if we're threading by references and promoting a virtual conversation to a real one,
          //   associate the first message's reference hashes with the new conversation
          if (contents.length == 2) {
            threader.changeThreadingTargets(contents[0], conv);
          }
        }
      } else {
        // conversation feature turned off
        redoRecorder.setConvFirstMsgId(-1);
      }
      redoRecorder.setConvId(
          conv != null && !(conv instanceof VirtualConversation) ? conv.getId() : -1);
      // if we're threading by references, associate the new message's reference hashes with its
      // conversation
      if (!isSpam && !isDraft) {
        threader.recordAddedMessage(conv);
      }

      if (conv != null && mergeConvs != null) {
        redoRecorder.setMergedConversations(mergeConvs);
        for (Conversation smaller : mergeConvs) {
          ZimbraLog.mailbox.info(
              "merging conversation %d for references threading", smaller.getId());
          //                    try {
          conv.merge(smaller);
          //                    } catch (ServiceException e) {
          //                        if (!e.getCode().equals(MailServiceException.NO_SUCH_MSG)) {
          //                            throw e;
          //                        }
          //                    }
        }
      }

      // conversations may have shifted, so the threader's cached state is now questionable
      threader.reset();

      // step 5: write the redolog entries
      if (dctxt.getShared()) {
        if (dctxt.isFirst() && needRedo) {
          // Log entry in redolog for blob save.  Blob bytes are logged in the StoreIncoming entry.
          // Subsequent CreateMessage ops will reference this blob.
          storeRedoRecorder = new StoreIncomingBlob(digest, msgSize, dctxt.getMailboxIdList());
          storeRedoRecorder.start(mbox.getOperationTimestampMillis());
          storeRedoRecorder.setBlobBodyInfo(blob.getFile());
          storeRedoRecorder.log();
        }
        // Link to the file created by StoreIncomingBlob.
        redoRecorder.setMessageLinkInfo(blob.getPath());
      } else {
        // Store the blob data inside the CreateMessage op.
        redoRecorder.setMessageBodyInfo(blob.getFile());
      }

      // step 6: link to existing blob
      MailboxBlob mblob =
          StoreManager.getInstance().link(staged, mbox, messageId, mbox.getOperationChangeID());
      mbox.markOtherItemDirty(mblob);
      // when we created the Message, we used the staged locator/size/digest;
      //   make sure that data actually matches the final blob in the store
      msg.updateBlobData(mblob);

      if (dctxt.getMailboxBlob() == null) {
        // Set mailbox blob for in case we want to add the message to the
        // message cache after delivery.
        dctxt.setMailboxBlob(mblob);
      }

      // step 7: queue new message for indexing
      mbox.index.add(msg);
      success = true;

      // step 8: send lawful intercept message
      try {
        Notification.getInstance()
            .interceptIfNecessary(mbox, pm.getMimeMessage(), "add message", folder);
      } catch (ServiceException e) {
        ZimbraLog.mailbox.error("unable to send legal intercept message", e);
      }
    } finally {
      if (storeRedoRecorder != null) {
        if (success) {
          storeRedoRecorder.commit();
        } else {
          storeRedoRecorder.abort();
        }
      }

      mbox.endTransaction(success);

      if (success) {
        // Everything worked.  Update the blob field in ParsedMessage
        // so the next recipient in the multi-recipient case will link
        // to this blob as opposed to saving its own copy.
        dctxt.setFirst(false);
      }
    }

    // step 8: remember the Message-ID header so that we can avoid receiving duplicates
    if (isSent && !isRedo && msgidHeader != null) {
      mbox.mSentMessageIDs.put(msgidHeader, msg.getId());
    }

    return msg;
  }

  public List<Conversation> lookupConversation(ParsedMessage pm) throws ServiceException {
    boolean success = false;
    mbox.beginTransaction("lookupConversation", null);
    try {
      List<Conversation> result = pm.getThreader(mbox).lookupConversation();
      success = true;
      return result;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public Message saveDraft(OperationContext octxt, ParsedMessage pm, int id)
      throws IOException, ServiceException {
    return saveDraft(octxt, pm, id, null, null, null, null, 0);
  }

  /**
   * Saves draft.
   *
   * @param autoSendTime time at which the draft needs to be auto-sent. Note that this method does
   *     not schedule the task for auto-sending the draft. It just persists this time for tracking
   *     purposes.
   * @see com.zimbra.cs.service.mail.SaveDraft#handle(com.zimbra.common.soap.Element, java.util.Map)
   */
  public Message saveDraft(
      OperationContext octxt,
      ParsedMessage pm,
      int id,
      String origId,
      String replyType,
      String identityId,
      String accountId,
      long autoSendTime)
      throws IOException, ServiceException {
    Message.DraftInfo dinfo = null;
    if ((replyType != null && origId != null)
        || identityId != null
        || accountId != null
        || autoSendTime != 0) {
      dinfo = new Message.DraftInfo(replyType, origId, identityId, accountId, autoSendTime);
    }

    if (id == Mailbox.ID_AUTO_INCREMENT) {
      // special-case saving a new draft
      return addMessage(
          octxt,
          pm,
          Mailbox.ID_FOLDER_DRAFTS,
          true,
          Flag.BITMASK_DRAFT | Flag.BITMASK_FROM_ME,
          null,
          Mailbox.ID_AUTO_INCREMENT,
          ":API:",
          dinfo,
          null,
          null);
    }

    // write the draft content directly to the mailbox's blob staging area
    StoreManager sm = StoreManager.getInstance();
    StagedBlob staged;
    InputStream is = pm.getRawInputStream();
    try {
      staged = sm.stage(is, mbox);
    } finally {
      ByteUtil.closeStream(is);
    }

    String digest = staged.getDigest();
    int size = (int) staged.getSize();

    SaveDraft redoRecorder = new SaveDraft(mbox.getId(), id, digest, size);
    InputStream redoStream = null;

    boolean success = false;
    try {
      mbox.beginTransaction("saveDraft", octxt, redoRecorder);
      SaveDraft redoPlayer = (SaveDraft) mbox.currentChange().getRedoPlayer();

      Message msg = getMessageById(id);
      if (!msg.isTagged(Flag.FlagInfo.DRAFT)) {
        throw MailServiceException.IMMUTABLE_OBJECT(id);
      }
      if (!mbox.checkItemChangeID(msg)) {
        throw MailServiceException.MODIFY_CONFLICT();
      }

      // content changed, so we're obliged to change the IMAP uid
      int imapID = mbox.getNextItemId(redoPlayer == null ? Mailbox.ID_AUTO_INCREMENT : redoPlayer.getImapId());
      redoRecorder.setImapId(imapID);
      redoRecorder.setMessageBodyInfo(new ParsedMessageDataSource(pm), size);

      msg.setDraftAutoSendTime(autoSendTime);

      if (dinfo != null) {
        if (replyType != null) {
          msg.setDraftReplyType(replyType);
        }
        if (origId != null) {
          msg.setDraftOrigId(origId);
        }
        if (identityId != null) {
          msg.setDraftIdentityId(identityId);
        }
        if (accountId != null) {
          msg.setDraftAccountId(accountId);
        }
        if (autoSendTime != 0) {
          msg.setDraftAutoSendTime(autoSendTime);
        }
      }

      // update the content and increment the revision number
      msg.setContent(staged, pm);

      mbox.index.add(msg);

      success = true;

      try {
        Notification.getInstance()
            .interceptIfNecessary(mbox, pm.getMimeMessage(), "save draft", msg.getFolder());
      } catch (ServiceException e) {
        ZimbraLog.mailbox.error("Unable to send lawful intercept message.", e);
      }

      return msg;
    } finally {
      mbox.endTransaction(success);

      ByteUtil.closeStream(redoStream);
      sm.quietDelete(staged);
    }
  }

  public long getTotalDataSourceUsage() throws ServiceException {
    long usage = 0L;
    for (DataSource ds : mbox.getAccount().getAllDataSources()) {
      usage += getDataSourceUsage(ds);
    }
    return usage;
  }

  public void purgeDataSourceMessage(OperationContext octxt, Message msg, String dataSourceId)
      throws ServiceException {
    mbox.beginTransaction("purgeMessage", octxt);
    boolean success = false;
    try {
      DbDataSource.purgeMessage(mbox, msg, dataSourceId);
      success = true;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public boolean dataSourceMessageIsPurged(DataSource ds, String remoteId) throws ServiceException {
    mbox.beginReadTransaction("checkUidPurged", null);
    boolean success = false;
    try {
      boolean isPurged = DbDataSource.uidIsPurged(ds, remoteId);
      success = true;
      return isPurged;
    } finally {
      mbox.endTransaction(success);
    }
  }

  public long getDataSourceUsage(DataSource dataSource) throws ServiceException {
    mbox.beginReadTransaction("dataSourceUsage", null);
    boolean success = false;
    try {
      long usage = DbDataSource.getDataSourceUsage(dataSource);
      success = true;
      return usage;
    } finally {
      mbox.endTransaction(success);
    }
  }

  Conversation getConversationByHash(String hash) throws ServiceException {
    Conversation conv = null;

    Integer convId = mbox.mConvHashes.get(hash);
    if (convId != null) {
      conv = getCachedConversation(convId);
    }
    if (conv != null) {
      return conv;
    }

    // XXX: why not just do a "getConversationById()" if convId != null?
    MailItem.UnderlyingData data = Mailbox.CONVERSATION_REPOSITORY.getByHash(mbox, hash);
    if (data == null || data.type == MailItem.Type.CONVERSATION.toByte()) {
      return getConversation(data);
    }
    return (Conversation) getMessage(data).getParent();
  }

  void openConversation(Conversation conv, String subjectHash) throws ServiceException {
    String hash = subjectHash != null ? subjectHash : Mailbox.getHash(conv.getNormalizedSubject());
    conv.open(hash);
    mbox.markOtherItemDirty(hash);
    mbox.mConvHashes.put(hash, conv.getId());
  }

  void closeConversation(Conversation conv) throws ServiceException {
    String hash = Mailbox.getHash(conv.getNormalizedSubject());
    conv.close(hash);
    mbox.mConvHashes.remove(hash);
  }

  Conversation createConversation(int convId, Message... contents) throws ServiceException {
    int id = Math.max(convId, Mailbox.ID_AUTO_INCREMENT);
    Conversation conv = Conversation.create(mbox, mbox.getNextItemId(id), contents);
    if (ZimbraLog.mailbox.isDebugEnabled()) {
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < contents.length; i++) {
        sb.append(i == 0 ? "" : ",").append(contents[i].getId());
      }
      ZimbraLog.mailbox.debug("  created conv " + conv.getId() + " holding msg(s): " + sb);
    }
    return conv;
  }

  Message getMessageById(int id) throws ServiceException {
    return (Message) mbox.getItemById(id, MailItem.Type.MESSAGE);
  }

  Message getMessage(MailItem.UnderlyingData data) throws ServiceException {
    return (Message) mbox.getItem(data);
  }

  Message getCachedMessage(Integer id) throws ServiceException {
    return (Message) mbox.getCachedItem(id, MailItem.Type.MESSAGE);
  }

  Conversation getConversationById(int id) throws ServiceException {
    return (Conversation) mbox.getItemById(id, MailItem.Type.CONVERSATION);
  }

  Conversation getConversation(MailItem.UnderlyingData data) throws ServiceException {
    return (Conversation) mbox.getItem(data);
  }

  Conversation getCachedConversation(Integer id) throws ServiceException {
    return (Conversation) mbox.getCachedItem(id, MailItem.Type.CONVERSATION);
  }

  MailItem[] getConversationsById(Collection<Integer> ids) throws ServiceException {
      return mbox.getItemById(Ints.toArray(ids), MailItem.Type.CONVERSATION);
  }
}
